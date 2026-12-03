// Diagnostic sidecar: calls the unchanged r4 extractor/resolver, never adopts data.
import { readFile, writeFile, mkdir, unlink } from 'node:fs/promises';
import { join } from 'node:path';
import { parse } from 'parse5';
import { ParserAdapter, fingerprint, sha256, parserVersion } from './parser-adapter.mjs';
import { extract, rulesVersion } from './extract.mjs';
import { nodes, has, attr, text, compact, range, blocked } from './evidence.mjs';
import { lexicalUnits, segment } from './segment.mjs';
import { literalKey, resolveReference } from './references.mjs';
import { optionalReference } from './diagnose.mjs';
import { normalize } from './normalize.mjs';
import { rows } from './bundle.mjs';
import { SharedIndex,edgeDecisions } from './shared-index.mjs';
import { experimentRules,hasExperiment } from './experiment.mjs';

export function readWords(bytes) {
  if (bytes.length > 128 * 1024) throw new Error('WORDS_BYTES_BUDGET');
  const value = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  if (bytes[0] === 239) throw new Error('WORDS_BOM');
  const words = value.split(/\r?\n/u).filter(w => w.trim());
  if (!words.length || words.length > 1000 || words.some(w => w.length > 128 || w !== w.trim() || /[\p{Cc}\p{Cf}]/u.test(w))) throw new Error('WORDS_INVALID');
  return words;
}
const key = s => { try { return normalize(s); } catch { return null; } };
const inc = (o, k, n = 1) => { o[k] = (o[k] ?? 0) + n; };
export function structure(raw) {
  const doc = parse(raw.replace(/\0+$/u, ''), { sourceCodeLocationInfo: true });
  const roots = nodes(doc, n => has(n, 'wt-container'));
  const majors = nodes(doc, n => has(n, 'collinsMajorTrans'));
  const paragraphs = majors.flatMap((m, majorOrder) => (m.childNodes ?? []).filter(n => n.tagName === 'p').map((p, paragraphOrder) => {
    const value = compact(text(p)); const links = nodes(p, n => n.tagName === 'a').map(n => ({ href: attr(n, 'href'), display: compact(text(n)), sourceRange: range(n) }));
    const pos = nodes(p, n => n.tagName === 'span' && attr(n, 'title')).map(n => ({ value: compact(text(n)), title: attr(n, 'title'), sourceRange: range(n) }));
    const posNode=nodes(p,n=>n.tagName==='span'&&attr(n,'title'))[0]; let prefix='',stopped=false;
    const walk=n=>{if(stopped||blocked(n))return;if(n===posNode){stopped=true;return;}if(n.nodeName==='#text')prefix+=n.value;else for(const c of n.childNodes??[])walk(c);};if(posNode)walk(p);
    const arrow=value.search(/→\s*see\b/iu), phrasePrefix=arrow<0?'':value.slice(0,arrow).trim();
    const signature = [pos.length ? 'POS' : 'NO_POS', /→/u.test(value) ? 'ARROW' : 'NO_ARROW', links.length ? 'LINK' : 'NO_LINK', /\p{Script=Han}/u.test(value) ? 'HAN' : 'NO_HAN', /\([A-Za-z .’'\-]+\)\s*\p{Script=Han}/u.test(value) ? 'EN_PAREN_HAN' : 'OTHER'].join('|');
    return { majorOrder, paragraphOrder, sourceRange: range(p), value, textHash: sha256(value), pos, links, signature, headPrefix:compact(prefix),
      segment: segment(value), units: lexicalUnits(value),
      phraseReferenceCandidate: /[A-Za-z]/u.test(phrasePrefix) && /\S\s+\S/u.test(phrasePrefix) && !/\p{Script=Han}/u.test(value) && links.length>0,
      seeAlso: /→\s*see also\b/iu.test(value) };
  }));
  return { roots: roots.length, majors: majors.length, paragraphs, patterns: nodes(doc, n => has(n, 'pattern')).map(n => ({ value: compact(text(n)), sourceRange: range(n) })) };
}
export function failureStages(local, final, bundle, present) {
  const stages = new Set(); const codes = [...(local?.issues ?? []).map(i => i.issueCode), ...(final?.issueCodes ?? [])];
  if (!present) stages.add('RAW_ABSENT');
  for (const c of codes) {
    if (c === 'HEADWORD_UNSUPPORTED') stages.add('HEAD_UNSUPPORTED');
    if (c === 'MEANING_BOUNDARY_UNKNOWN') stages.add('BOUNDARY_REJECTED');
    if (/^(REFERENCE|INFLECTION)_/u.test(c)) stages.add('REFERENCE_BLOCKED');
    if (['SUBENTRY_STRUCTURE_UNKNOWN','SUBENTRY_OWNER_UNRESOLVED'].includes(c)) stages.add('SUBENTRY_REJECTED');
  }
  if (bundle && !bundle.entryIds.length) stages.add('BUNDLE_ABSENT');
  return [...stages];
}
export async function trace({ mdx, 'words-file': wordsFile, diagnostic, bundle, out, experiment }) {
  const rulesVersion = experimentRules(experiment);
  const started = performance.now(); const words = readWords(await readFile(wordsFile)); const wanted = new Set(words.map(key).filter(Boolean));
  const before = await fingerprint(mdx); await mkdir(out); await writeFile(join(out, '.partial'), 'trace incomplete\n', { flag: 'wx' }); await mkdir(join(out, 'sources'));
  const dispositions = new Map();
  if (diagnostic) {
    const report = JSON.parse(await readFile(join(diagnostic, 'quality-report.json'), 'utf8'));
    if (report.source.sha256 !== before.sha256 || report.rulesVersion !== rulesVersion) throw new Error('DIAGNOSTIC_SOURCE_VERSION_MISMATCH');
    for await (const row of rows(join(diagnostic, 'dispositions.jsonl'))) dispositions.set(row.sourceOrdinal, row);
  }
  const e03=hasExperiment(experiment,'e03'),shared=e03?new SharedIndex():null;
  const index = new Map(), all = [], matched = new Map(), groups = new Map();
  const counts = { sourceTotal: 0, roots: 0, directParagraphs: 0, arrowLinkParagraphs: 0, phraseReferenceParagraphs: 0, phraseReferenceRecords: 0, seeAlsoParagraphs: 0, seeAlsoRecords: 0, englishParenHanParagraphs: 0, englishParenHanRecords: 0, patterns: 0, nonSimplePatterns: 0, nonSimplePatternRecords: 0, noRegionRecords: 0, failRecords: 0, localOutcomes: {} };
  let peakRssBytes = 0;
  const watch = () => { peakRssBytes = Math.max(peakRssBytes, process.memoryUsage().rss); if (peakRssBytes > 1024 ** 3) throw new Error('RSS_BUDGET_EXCEEDED'); };
  let parser = new ParserAdapter(mdx);
  try { for await (const source of parser.enumerate()) {
    const result = extract(source,{experiment}), dom = structure(source.rawDecodedText); inc(counts.localOutcomes, result.outcome); counts.sourceTotal++;
    const heads = [...result.regions, ...result.quarantinedRegions].map(e => e.headword);
    const evidenceHeads = result.evidence.filter(e => e.kind === 'HEADWORD').map(e => e.value);
    const searchable = [source.indexKey, ...heads, ...evidenceHeads, ...dom.paragraphs.map(p=>p.headPrefix), ...result.notes.filter(n => n.kind === 'EXPLICIT_INFLECTION').map(n => n.target)];
    // patterns are evidence candidates, not adopted form mappings.
    for (const p of dom.patterns) for (const part of p.value.match(/[\p{L}\p{M}]+(?:['’\-][\p{L}\p{M}]+)*/gu) ?? []) searchable.push(part);
    const hits = [...new Set(searchable.map(key).filter(k => wanted.has(k)))];
    const row = { sourceOrdinal: source.sourceOrdinal, indexKey: source.indexKey, sourceRecordHash: source.sourceRecordHash, localOutcome: result.outcome,
      available: result.outcome === 'ENTRY', redirects: result.outcome === 'ALIAS' ? result.references.filter(r => r.root).flatMap(r => r.targets.map(t => t.target)) : [],
      dependencies: [...result.references.filter(r => !optionalReference(r)).flatMap(r => r.targets.map(t => t.target)), ...result.notes.filter(n => n.kind === 'EXPLICIT_INFLECTION').map(n => n.target)] };
    all.push(row);if(e03)shared.add(source,result);
    for (const k of new Set([source.indexKey, ...evidenceHeads, ...result.regions.map(r => r.headword)].map(literalKey))) { if (!index.has(k)) index.set(k, []); index.get(k).push(row); }
    for (const hit of hits) { if (!matched.has(hit)) matched.set(hit, []); matched.get(hit).push(source.sourceOrdinal); }
    counts.roots += dom.roots; counts.directParagraphs += dom.paragraphs.length; counts.patterns += dom.patterns.length;
    if (!dom.roots) counts.noRegionRecords++;
    const phrase = dom.paragraphs.filter(p => p.phraseReferenceCandidate), also = dom.paragraphs.filter(p => p.seeAlso), parens = dom.paragraphs.filter(p => p.signature.includes('EN_PAREN_HAN'));
    counts.arrowLinkParagraphs += dom.paragraphs.filter(p => p.value.includes('→') && p.links.length).length;
    counts.phraseReferenceParagraphs += phrase.length; if (phrase.length) counts.phraseReferenceRecords++;
    counts.seeAlsoParagraphs += also.length; if (also.length) counts.seeAlsoRecords++;
    counts.englishParenHanParagraphs += parens.length; if (parens.length) counts.englishParenHanRecords++;
    const badPatterns = dom.patterns.filter(p => !/^\(\s*[\p{L}\p{N}\p{M}]+(?:[-'][\p{L}\p{N}\p{M}]+)*(?:\s*,\s*[\p{L}\p{N}\p{M}]+(?:[-'][\p{L}\p{N}\p{M}]+)*)*\s*\)$/u.test(p.value));
    counts.nonSimplePatterns += badPatterns.length; if (badPatterns.length) counts.nonSimplePatternRecords++;
    const final = dispositions.get(source.sourceOrdinal);
    if (diagnostic && (!final || final.sourceRecordHash !== source.sourceRecordHash)) throw new Error('DIAGNOSTIC_RECORD_MISMATCH');
    if (final?.outcome === 'FAIL') {
      counts.failRecords++;
      for (const code of final.issueCodes) for (const signature of new Set(dom.paragraphs.map(p => p.signature).length ? dom.paragraphs.map(p => p.signature) : ['NO_DIRECT_PARAGRAPH'])) {
        const id = code + ':' + signature;
        if (!groups.has(id)) groups.set(id, { issueCode: code, signature, sourceCount: 0, paragraphCount: 0, keys: new Set(), samples: [], candidateRecords: 0 });
        const group = groups.get(id); group.sourceCount++; group.paragraphCount += dom.paragraphs.filter(p => p.signature === signature).length; group.keys.add(key(source.indexKey) ?? source.indexKey);
        const rank = sha256(before.sha256 + String(source.sourceOrdinal)); group.samples.push({ sourceOrdinal: source.sourceOrdinal, indexKey: source.indexKey, rank }); group.samples.sort((a,b) => a.rank.localeCompare(b.rank)); group.samples.length = Math.min(5, group.samples.length);
        if ([...result.regions, ...result.quarantinedRegions].some(r => r.senses?.length)) group.candidateRecords++;
      }
    }
    watch();
  }} finally { parser.close(); }
  let changed, iterations = 0;
  if(e03)iterations=shared.stabilize(watch);else do { changed = false; iterations++; for (const row of all) if (row.available && row.dependencies.some(t => resolveReference(t, index).some(r => !['TARGET_PRESENT','OUT_OF_SCOPE_PHRASE'].includes(r.status)))) { row.available = false; changed = true; } watch(); } while (changed);
  const chosen = new Set([...matched.values()].flat());
  // Include deterministic signature review samples and the full bounded dependency closure.
  for (const g of groups.values()) for (const s of g.samples) chosen.add(s.sourceOrdinal);
  const dependencyEdges = [], expanded = new Set();
  function visit(ordinal, path = []) {
    const row = all[ordinal]; if (!row) return;
    if (path.length >= 8 || path.includes(ordinal) || expanded.has(ordinal)) return;
    expanded.add(ordinal);
    for (const target of row.dependencies) {
      const results = e03?shared.resolve(target):resolveReference(target, index);
      if (dependencyEdges.length >= 20000) throw new Error('TRACE_EDGE_BUDGET');
      dependencyEdges.push({ sourceOrdinal: ordinal, target, results });
      for (const next of (e03?[...new Set(results.map(r=>r.sourceOrdinal).filter(o=>o!==undefined))].map(o=>all[o]):index.get(literalKey(target))??[])) { chosen.add(next.sourceOrdinal); visit(next.sourceOrdinal, [...path, ordinal]); }
    }
  }
  for (const ordinal of [...new Set([...matched.values()].flat())]) visit(ordinal);
  const evidence = new Map(); parser = new ParserAdapter(mdx);
  try { for await (const source of parser.enumerate()) if (chosen.has(source.sourceOrdinal)) {
    const local = extract(source,{experiment}), dom = structure(source.rawDecodedText);
    if(e03){const d=edgeDecisions(source,local,shared,rulesVersion);local.issues.push(...d.issues);local.edgeDecisions=d.edges;local.requiredBlocked=d.blocked;}else if(experiment){
      for(const ref of local.references){ref.resolutions=ref.targets.map(t=>({target:t.target,results:resolveReference(t.target,index,ref.root?7:8)}));const failed=ref.resolutions.some(x=>x.results.some(r=>r.status!=='TARGET_PRESENT'));ref.diagnosticRole=!failed?'RESOLVED':optionalReference(ref)?ref.scope==='PHRASE_NAVIGATION'?'NAVIGATION_ONLY_WARNING':'OPTIONAL_REFERENCE_WARNING':'REQUIRED_REFERENCE_BLOCKED';}
      for(const note of local.notes.filter(n=>n.kind==='EXPLICIT_INFLECTION')){note.scope='INFLECTION';note.required=true;note.resolutions=resolveReference(note.target,index);}
    }
    const value = { ...source, local, dom, final: dispositions.get(source.sourceOrdinal) ?? null, dependencies: dependencyEdges.filter(e => e.sourceOrdinal === source.sourceOrdinal) };
    await writeFile(join(out, 'sources', `${source.sourceOrdinal}.html`), source.rawDecodedText, { flag: 'wx' });
    const { rawDecodedText, ...details } = value; await writeFile(join(out, 'sources', `${source.sourceOrdinal}.json`), JSON.stringify(details), { flag: 'wx' });
    evidence.set(source.sourceOrdinal, { local, final: value.final }); watch();
  }} finally { parser.close(); }
  const bundleMatches = new Map([...wanted].map(k => [k, { entryIds: [], formCount: 0, senseCount: 0 }]));
  if (bundle) {
    const manifest = JSON.parse(await readFile(join(bundle, 'manifest.json'), 'utf8'));
    if ((manifest.rulesVersion !== rulesVersion && !(experiment&&manifest.rulesVersion==='col-extract-r4')) || manifest.source?.mdxSha256 !== before.sha256) throw new Error('BUNDLE_SOURCE_RULES_MISMATCH');
    for await (const e of rows(join(bundle, 'entries.jsonl'))) { const b = bundleMatches.get(e.lemmaKey); if (b) b.entryIds.push(e.entryId); }
    for await (const f of rows(join(bundle, 'forms.jsonl'))) { const b = bundleMatches.get(f.surfaceKey); if (b) { b.formCount++; b.entryIds.push(f.entryId); } }
    for (const b of bundleMatches.values()) b.entryIds = [...new Set(b.entryIds)];
    const entryToMatches = new Map(); for (const [k,b] of bundleMatches) for (const id of b.entryIds) { if (!entryToMatches.has(id)) entryToMatches.set(id, []); entryToMatches.get(id).push(k); }
    for await (const s of rows(join(bundle, 'senses.jsonl'))) for (const k of entryToMatches.get(s.entryId) ?? []) bundleMatches.get(k).senseCount++;
  }
  const summaries = [];
  for (const [inputOrder, word] of words.entries()) {
    const normalizedKey = key(word), ordinals = matched.get(normalizedKey) ?? [], b = bundle ? bundleMatches.get(normalizedKey) ?? {entryIds:[],formCount:0,senseCount:0} : null;
    const stages = new Set(); for (const o of ordinals) {
      const final=evidence.get(o)?.final;
      // E01 successful dispositions can carry navigation warnings; those are
      // evidence, not a required-reference failure stage.
      const blockingFinal=experiment&&final&&final.outcome!=='FAIL'?{...final,issueCodes:[]}:final;
      for (const s of failureStages(evidence.get(o)?.local, blockingFinal, experiment?null:b, true)) stages.add(s);
    }
    if (!ordinals.length) stages.add('RAW_ABSENT'); if (!experiment && b && !b.entryIds.length) stages.add('BUNDLE_ABSENT');
    if (!experiment && b && !b.entryIds.length && ordinals.some(o=>key(all[o].indexKey)===normalizedKey && dispositions.get(o)?.outcome==='ALIAS')) stages.add('MAPPING_LOST');
    const summary = { inputOrder, word, normalizedKey, sourceOrdinals: ordinals, stages: [...stages], bundle: b ? {...b,...(experiment?{comparisonOnly:true,rulesVersion:'col-extract-r4'}:{})} : { status:'NOT_CHECKED' }, database: 'NOT_CHECKED', selection: 'NOT_CHECKED',
      sources: ordinals.map(o => ({ sourceOrdinal: o, indexKey: all[o].indexKey, sourceRecordHash: all[o].sourceRecordHash, localOutcome: all[o].localOutcome, finalOutcome: dispositions.get(o)?.outcome ?? 'NOT_CHECKED', finalIssueCodes: dispositions.get(o)?.issueCodes ?? [], localComponentCount: [...(evidence.get(o)?.local.regions ?? []), ...(evidence.get(o)?.local.quarantinedRegions ?? [])].length })) };
    if (Buffer.byteLength(JSON.stringify(summary)) > 2*1024*1024) throw new Error('TRACE_WORD_BUDGET'); summaries.push(summary);
  }
  const serialized = JSON.stringify(summaries, null, 2); if (Buffer.byteLength(serialized) > 64*1024*1024) throw new Error('TRACE_REPORT_BUDGET');
  if (JSON.stringify(before) !== JSON.stringify(await fingerprint(mdx))) throw new Error('SOURCE_CHANGED');
  await writeFile(join(out, 'trace-summary.json'), serialized);
  await writeFile(join(out, 'structure-signatures.json'), JSON.stringify({ counts, association:'SOURCE_ISSUE_X_PRESENT_DOM_SIGNATURE_NOT_PARAGRAPH_CAUSALITY', signatures: [...groups.values()].map(({keys,...g}) => ({...g,distinctKeys:keys.size,reviewStatus:'MACHINE_SELECTED_NOT_REVIEWED'})) }, null, 2));
  const dependencyJson=JSON.stringify(dependencyEdges,null,2);if(Buffer.byteLength(dependencyJson)>64*1024*1024)throw new Error('TRACE_REPORT_BUDGET');
  await writeFile(join(out, 'dependency-paths.json'), dependencyJson);
  const result = { schema:'readict-col-trace-1', diagnosticOnly:true, ...(experiment ? { releaseEligible:false } : {}), source:before, rulesVersion, parserVersion, sourceTotal:all.length, iterations, evidenceSources:chosen.size, words:words.length, durationMs:Math.round(performance.now()-started), peakRssBytes, nodeVersion:process.version };
  await writeFile(join(out, 'complete.json'), JSON.stringify(result, null, 2)); await unlink(join(out,'.partial')); return result;
}
