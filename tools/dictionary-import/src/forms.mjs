import { normalize } from './normalize.mjs';
import { literalKey, resolveReference } from './references.mjs';
export const compareEvidence=(a,b)=>a.sourceOrdinal-b.sourceOrdinal||(a.region??-1)-(b.region??-1)||Buffer.compare(Buffer.from(a.ruleId),Buffer.from(b.ruleId))||(a.sourceRange?.startOffset??-1)-(b.sourceRange?.startOffset??-1)||Buffer.compare(Buffer.from(JSON.stringify(a)),Buffer.from(JSON.stringify(b)));
function keyOrNull(v) { try { return normalize(v); } catch { return null; } }
export function explicitForms(raw) {
  if(typeof raw!=='string' || !/^\(\s*[\p{L}\p{N}\p{M}]+(?:[-'][\p{L}\p{N}\p{M}]+)*(?:\s*,\s*[\p{L}\p{N}\p{M}]+(?:[-'][\p{L}\p{N}\p{M}]+)*)*\s*\)$/u.test(raw)) return [];
  return raw.slice(1,-1).split(',').map(s=>s.trim()).filter(s=>keyOrNull(s));
}

// Same mapping algorithm as r4 conversion; optional audit never publishes files.
export function calculateForms({entries, disposition, refs, sourceCounts, audit=false}) {
  sourceCounts ??= new Map([...new Set(entries.map(e=>e.sourceOrdinal))].map(o=>[o,{entryCount:0,senseCount:0,formCount:0}]));
  const literalIndex=new Map(),rejected=[],identityWarnings=[];
  for(const entry of entries){const k=literalKey(entry.headword);if(!literalIndex.has(k))literalIndex.set(k,[]);literalIndex.get(k).push({entryId:entry.entryId,sourceOrdinal:entry.sourceOrdinal,available:true,redirects:[]});}
  for(const d of disposition.filter(d=>d.outcome==='ALIAS')) { const redirect=refs.filter(r=>r.sourceOrdinal===d.sourceOrdinal && r.root).flatMap(r=>r.targets.map(t=>t.target)); const k=literalKey(d.indexKey); if(!literalIndex.has(k)) literalIndex.set(k,[]); literalIndex.get(k).push({sourceOrdinal:d.sourceOrdinal,available:false,redirects:redirect}); }
  const formMap=new Map(); let generated=0;
  function add(surface,target,relation,evidence) { const surfaceKey=keyOrNull(surface); if(!surfaceKey) { if(audit)rejected.push({surface,target,relation,evidence,reason:'UNSUPPORTED_SURFACE'});return; } const results=resolveReference(target,literalIndex); if(results.some(r=>r.status!=='TARGET_PRESENT')) {if(audit)rejected.push({surface,target,relation,evidence,reason:'TARGET_NOT_FULLY_AVAILABLE',results});return;}
    for(const ordinal of [...new Set(results.map(r=>r.sourceOrdinal))]) for(const targetEntry of entriesByOrdinal.get(ordinal)??[]) { if(literalKey(targetEntry.headword)!==literalKey(target) && !results.some(r=>r.path.at(-1)===literalKey(targetEntry.headword))) continue; const key=JSON.stringify([surfaceKey,targetEntry.entryId,relation]); generated++; const existing=formMap.get(key); if(existing) existing.evidence.push(evidence); else formMap.set(key,{surfaceKey,entryId:targetEntry.entryId,relation,evidence:[evidence],priority:relation==='INFLECTION'?10:20}); const c=sourceCounts.get(evidence.sourceOrdinal)??{entryCount:0,senseCount:0,formCount:0}; c.formCount++; sourceCounts.set(evidence.sourceOrdinal,c); }
  }
  const entriesByOrdinal=new Map(); for(const e of entries) { if(!entriesByOrdinal.has(e.sourceOrdinal)) entriesByOrdinal.set(e.sourceOrdinal,[]); entriesByOrdinal.get(e.sourceOrdinal).push(e); }
  for(const d of disposition.filter(d=>d.outcome==='ALIAS')) for(const ref of refs.filter(r=>r.sourceOrdinal===d.sourceOrdinal && r.root && !r.conflict)) for(const t of ref.targets) {
    if(audit&&ref.kind==='SEE'&&literalKey(d.indexKey)!==literalKey(t.target))identityWarnings.push({sourceOrdinal:d.sourceOrdinal,surface:d.indexKey,target:t.target,reason:'ROOT_SEE_IS_NOT_LEMMA_EQUIVALENCE_PROOF',sourceRange:ref.sourceRange});
    add(d.indexKey,t.target,'REDIRECT',{sourceOrdinal:d.sourceOrdinal,region:ref.region,sourceLabel:null,ruleId:ref.ruleId});
  }
  for(const e of entries) for(const n of e.notes.filter(n=>n.kind==='EXPLICIT_INFLECTION' && (n.componentOrder??0)===e.componentOrder)) add(e.headword,n.target,'INFLECTION',{sourceOrdinal:e.sourceOrdinal,region:n.region,sourceLabel:n.relation,ruleId:n.ruleId});
  // A source pattern list explicitly names forms of this physical main entry.
  // It does not justify assigning the parent's forms to an embedded subentry.
  for(const e of entries.filter(e=>e.componentOrder===0)) for(const n of e.notes.filter(n=>n.kind==='EXPLICIT_FORM_TABLE')) for(const surface of explicitForms(n.raw)) {
    const surfaceKey=normalize(surface);if(surfaceKey===normalize(e.headword))continue;
    const key=JSON.stringify([surfaceKey,e.entryId,'INFLECTION']); const evidence={sourceOrdinal:e.sourceOrdinal,region:n.region,sourceLabel:null,ruleId:'COL_EXPLICIT_FORM_TABLE',sourceRange:n.sourceRange};generated++;
    const existing=formMap.get(key);if(existing)existing.evidence.push(evidence);else formMap.set(key,{surfaceKey,entryId:e.entryId,relation:'INFLECTION',evidence:[evidence],priority:10});
    sourceCounts.get(e.sourceOrdinal).formCount++;
  }
  const forms=[...formMap.values()].sort((a,b)=>Buffer.compare(Buffer.from(a.surfaceKey),Buffer.from(b.surfaceKey))||Buffer.compare(Buffer.from(a.entryId),Buffer.from(b.entryId))||Buffer.compare(Buffer.from(a.relation),Buffer.from(b.relation)));
  for(const f of forms)f.evidence.sort(compareEvidence);
  return {forms,generated,sourceCounts,rejected,identityWarnings};
}
