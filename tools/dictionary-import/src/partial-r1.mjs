import {SharedIndex} from './shared-index.mjs';

const contains=(a,b)=>a&&b&&a.startOffset<=b.startOffset&&a.endOffset>=b.endOffset;
export function issueImpact(issue){
  if(issue.region===null||issue.region===undefined)return 'SOURCE';
  if(/HEADWORD|SUBENTRY|REGION_STRUCTURE/u.test(issue.issueCode))return 'REGION';
  if(/^(?:REFERENCE|INFLECTION)_/u.test(issue.issueCode)||issue.field==='relation'&&issue.issueCode!=='SOURCE_TEXT_DEFECT')return issue.componentOrder===undefined?'REGION':'COMPONENT';
  if(['MEANING_BOUNDARY_UNKNOWN','SOURCE_TEXT_DEFECT','SENSE_MISSING','MEANING_TOO_LONG','LEXICAL_ROLE_UNRESOLVED'].includes(issue.issueCode))return issue.sourceRange?'SENSE':'REGION';
  return 'REGION';
}
export function partialCandidates(source,result){
  if(result.outcome!=='FAIL')return [];
  const errors=result.issues.filter(i=>i.severity==='ERROR');
  return result.quarantinedRegions.flatMap(e=>{
    if(errors.some(i=>issueImpact(i)==='SOURCE'||i.region===e.sectionOrder&&(['REGION'].includes(issueImpact(i))||issueImpact(i)==='COMPONENT'&&i.componentOrder===e.componentOrder)))return [];
    // ORD remains unknown here: a role alone cannot verify the source's numeric
    // correspondence. Do not retain such a definition from a failed source.
    const senses=e.senses.filter(s=>s.contentRole==='INDEPENDENT'&&(s.pos!=='unknown'||/^(?:NUM|CARD|NEG|CONVENTION|PHRASE|PHRASAL VERB)$/u.test(s.rawPos??''))&&!errors.some(i=>i.region===e.sectionOrder&&issueImpact(i)==='SENSE'&&contains(i.sourceRange,s.sourceRange)));
    return senses.length?[{sourceOrdinal:source.sourceOrdinal,sourceRecordHash:source.sourceRecordHash,indexKey:source.indexKey,notes:result.notes.filter(n=>n.region===e.sectionOrder),references:result.references.filter(r=>r.region===e.sectionOrder&&(r.componentOrder??0)===e.componentOrder),...e,senses,adoptionClass:'PARTIAL_TRUSTED_CANDIDATE',sourceDisposition:'FAIL',diagnosticOnly:true,releaseEligible:false}]:[];
  });
}
// A diagnostic overlay; source disposition is never promoted to ENTRY.
export class PartialIndex{
  constructor(base,candidates){this.base=base;this.sources=base.sources;this.candidates=new Map(candidates.map(e=>[e.entryKey,e]));this.available=new Set(this.candidates.keys());}
  resolve(target,opts){return this.base.resolve(target,opts).map(r=>this.project(r,opts?.pos));}
  resolveComponent(key){return this.base.resolveComponent(key).map(r=>this.project(r));}
  project(r,pos){if(r.status!=='TARGET_QUARANTINED'||!r.targetComponentKey||!this.available.has(r.targetComponentKey))return r;const e=this.candidates.get(r.targetComponentKey);if(pos&&!e.senses.some(s=>s.pos===pos))return r;return {...r,status:'TARGET_PRESENT',adoptionClass:'PARTIAL_TRUSTED_CANDIDATE'};}
  stabilize(watch=()=>{}){
    let changed;
    do{changed=false;for(const key of [...this.available]){
      const e=this.candidates.get(key),row=this.sources.get(e.sourceOrdinal),bad=row.edges.some(edge=>{
        if(!edge.required||edge.region!==e.sectionOrder||edge.componentOrder!==e.componentOrder)return false;
        // Existing reference edges carry no proven required target Sense set.
        // Complete-source availability cannot supply that missing permission.
        // Reject this component until a future explicit reference-scope proof
        // is implemented; do not infer it from the target's POS or richness.
        if(!edge.requiredTargetSenseKeys?.length)return true;
        // No implicit scope for a reference outside the retained definitions.
        if(!e.senses.some(s=>contains(s.sourceRange,edge.sourceRange)))return true;
        return edge.conflict||this.resolve(edge.targetLiteral).some(r=>r.status!=='TARGET_PRESENT'||r.adoptionClass==='PARTIAL_TRUSTED_CANDIDATE');
      });if(bad){this.available.delete(key);changed=true;}
    }watch();}while(changed);
  }
  *entries(){for(const key of this.available)yield this.candidates.get(key);}
  *snapshot(){yield* this.base.snapshot();}
  static restore(rows,candidates){return new PartialIndex(SharedIndex.restore(rows),candidates);}
}
