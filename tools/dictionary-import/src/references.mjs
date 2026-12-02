import { attr, compact, nodes, range, text, has } from './evidence.mjs';
export const literalKey = s => s.normalize('NFKC').toLowerCase();
export function entryTarget(href) {
  if (typeof href !== 'string' || !href.startsWith('entry://')) return null;
  try {
    const target = decodeURIComponent(href.slice(8).split('#', 1)[0]);
    return target && !/[\p{Cc}\p{Cf}]/u.test(target) ? target : null;
  } catch { return null; }
}
export function reference(node, body = compact(text(node))) {
  const links = nodes(node, n => n.tagName === 'a' && entryTarget(attr(n, 'href')) !== null);
  // An ordinary bilingual definition may begin "another name for ...".
  // Without an arrow/href it must keep its translation, not become an alias.
  if (!body.includes('→') && !links.length && /\p{Script=Han}/u.test(body)) return null;
  let marker = body.search(/(?:→\s*|^)(?:see(?: also)?\b|compare\b|same as\b|another (?:spelling of|name for)\b|a (?:less common term for|variant spelling of)\b|an obsolete word for\b)/iu);
  // A source arrow plus an entry href proves a cross-reference even if its
  // editorial wording is unfamiliar. It does NOT prove an inflection/lemma.
  if (marker < 0 && links.length) marker = body.indexOf('→');
  if (marker < 0) return null;
  const fragment = body.slice(marker).replace(/^→\s*/u, '');
  const match = fragment.match(/^(see(?: also)?|compare|same as|another spelling of|another name for|a less common term for|a variant spelling of|an obsolete word for)\s+(.+)$/iu);
  if (!match && !links.length) return null;
  const targets = links.map(n => ({ target: entryTarget(attr(n, 'href')), display: compact(text(n)), sourceRange: range(n), evidenceType: 'ENTRY_HREF' }));
  const kind = !match ? 'SOURCE_REFERENCE' : /^compare$/iu.test(match[1]) ? 'COMPARE' : /^see also$/iu.test(match[1]) ? 'SEE_ALSO' : /spelling|name for|common term|obsolete word/iu.test(match[1]) ? 'VARIANT' : /^same/iu.test(match[1]) ? 'SAME_AS' : 'SEE';
  // Text fallback deliberately retains punctuation. A target with terminal dot
  // cannot be silently rewritten to a different word.
  if (!targets.length) targets.push({ target: match[2].trim(), display: match[2].trim(), sourceRange: range(node), evidenceType: 'EXPLICIT_TEXT' });
  const conflict = targets.some(t => t.evidenceType === 'ENTRY_HREF' && literalKey(t.target) !== literalKey(t.display));
  return { kind, targets, conflict, sourceRange: range(node), ruleId: 'COL_EXPLICIT_REFERENCE', marker };
}
// E01 DOM grammar; trace's broad text candidate detector is not used here.
export function phraseNavigation(node, { major, root, headword, forms = [] }) {
  if (node.parentNode !== major || !has(major, 'collinsMajorTrans')) return null;
  let parent = node.parentNode;
  while (parent && !has(parent, 'wt-container')) parent = parent.parentNode;
  if (parent !== root) return null;
  const pieces = []; let invalid = false;
  const safeInline = n => n.nodeName === '#text' || ['b','strong','em','i','span'].includes(n.tagName)
    && !has(n,'additional') && !attr(n,'title') && (n.childNodes??[]).every(safeInline);
  const visit = n => {
    if (n.nodeName === '#text') { pieces.push({ text: n.value }); return; }
    if (n.tagName === 'a') {
      const target = entryTarget(attr(n, 'href'));
      if (!target || !(n.childNodes??[]).every(safeInline)) { invalid = true; return; }
      pieces.push({ target, display: compact(text(n)), sourceRange: range(n) }); return;
    }
    if (n !== node && (!['b','strong','em','i','span'].includes(n.tagName) || has(n,'additional') || attr(n,'title'))) { invalid = true; return; }
    for (const child of n.childNodes ?? []) visit(child);
  };
  visit(node);
  const links = pieces.filter(p => p.target);
  if (invalid || links.length !== 1 || literalKey(links[0].target) !== literalKey(links[0].display)) return null;
  const at = pieces.indexOf(links[0]);
  if (compact(pieces.slice(at + 1).map(p => p.text ?? '').join(''))) return null;
  const prefix = compact(pieces.slice(0,at).map(p => p.text ?? '').join(''));
  const marker = prefix.match(/^(.*?)\s*→\s*see\s*$/iu);
  if (!marker) return null;
  const words = marker[1].trim().split(/\s+/u);
  if (words.length < 2 || words.some(w => !/^[A-Za-z]+(?:[-'’][A-Za-z]+)*$/u.test(w))) return null;
  // Editorial relation statements can also be English-only paragraphs. Their
  // grammar is evidence of necessary semantics, not an idiom navigation label.
  if (/^(?:(?:a|an|the)\s+)?(?:another\s+(?:name|word|spelling)\s+for|(?:variant|alternative)\s+(?:name|word|spelling)\s+(?:for|of)|same\s+as|(?:plural|past\s+tense|past\s+participle|present\s+participle|comparative|superlative|abbreviation)\s+of)\b/iu.test(marker[1].trim())) return null;
  const explicit = new Set([headword, ...forms].map(w => literalKey(w).replace(/’/gu,"'")));
  const subjectAt=/^(?:a|an|the)$/iu.test(words[0])?1:0;
  if(explicit.has(literalKey(words[subjectAt]??'').replace(/’/gu,"'"))&&/^(?:is|are|was|were|means|mean|denotes|denote|refers)$/iu.test(words[subjectAt+1]??''))return null;
  const matchedForm = words.find(w=>explicit.has(literalKey(w).replace(/’/gu,"'")));
  if (!matchedForm) return null;
  return { ruleId:'E01_DOM_PHRASE_NAVIGATION', phraseRange:range(node), targetRange:links[0].sourceRange,
    ownerHeadword:headword, matchedForm, target:links[0].target,
    evidence:['DIRECT_MAJOR_PARAGRAPH','SINGLE_TERMINAL_ENTRY_LINK','MULTIWORD_ENGLISH_PREFIX','EXPLICIT_OWNER_FORM','NO_POS_OR_DEFINITION'] };
}
export function scopeReference(ref, { ownerHasSenses = false, navigation = null, root = ref.root } = {}) {
  const scope = root ? 'ROOT_REDIRECT' : navigation && ownerHasSenses ? 'PHRASE_NAVIGATION'
    : ['SEE_ALSO','COMPARE'].includes(ref.kind) && ownerHasSenses ? 'OPTIONAL_REFERENCE'
    : ['SAME_AS','VARIANT'].includes(ref.kind) ? 'SENSE_REQUIRED_REFERENCE' : 'UNKNOWN';
  return { ...ref, scope, required:!['PHRASE_NAVIGATION','OPTIONAL_REFERENCE'].includes(scope),
    scopeRuleId:scope==='PHRASE_NAVIGATION' ? navigation.ruleId : 'E01_STRICT_REFERENCE_SCOPE',
    scopeEvidence:{ ownerHasSenses, ...(navigation ? { navigation } : {}) } };
}
// Each key retains ALL physical records. Traversal is per branch, never a
// dictionary object that overwrites homographs or duplicate source keys.
export function resolveReference(target, index, maxHops = 8) {
  const results = []; let visits = 0;
  function walk(word, path, hops) {
    if (++visits > 1024) { if (!results.some(r => r.status === 'BRANCH_BUDGET')) results.push({ status: 'BRANCH_BUDGET', path }); return; }
    const key = literalKey(word);
    if (path.includes(key)) { results.push({ status: 'CYCLE', path: [...path, key] }); return; }
    if (/\s/u.test(word)) { results.push({ status: 'OUT_OF_SCOPE_PHRASE', path: [...path, key] }); return; }
    const rows = index.get(key);
    if (!rows?.length) { results.push({ status: 'DANGLING', path: [...path, key] }); return; }
    for (const row of rows) {
      if (!row.redirects?.length) results.push({ status: row.available ? 'TARGET_PRESENT' : 'TARGET_QUARANTINED', sourceOrdinal: row.sourceOrdinal, path: [...path, key] });
      else if (hops >= maxHops) results.push({ status: 'HOP_LIMIT', path: [...path, key] });
      else for (const next of row.redirects) walk(next, [...path, key], hops + 1);
    }
  }
  walk(target, [], 0); return results;
}
