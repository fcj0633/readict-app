import {normalize} from './normalize.mjs';
import {literalKey} from './references.mjs';
import {SharedIndex,stableId} from './shared-index.mjs';
import {classifyIdentity} from './lexical-identity.mjs';
import {explicitForms,compareEvidence} from './forms.mjs';
export function calculateFormsE03({entries,disposition,refs,resolutionIndex}){
  const index=resolutionIndex??new SharedIndex(),bySource=new Map(),byRef=new Map(),byKey=new Map(entries.map(e=>[e.entryId,e]));
  for(const e of entries){if(!bySource.has(e.sourceOrdinal))bySource.set(e.sourceOrdinal,[]);bySource.get(e.sourceOrdinal).push(e);}
  for(const r of refs){if(!byRef.has(r.sourceOrdinal))byRef.set(r.sourceOrdinal,[]);byRef.get(r.sourceOrdinal).push(r);}
  if(!resolutionIndex)for(const d of disposition)index.add(d,{outcome:d.outcome,regions:(bySource.get(d.sourceOrdinal)??[]).map(e=>({...e,entryKey:e.entryId})),quarantinedRegions:[],references:byRef.get(d.sourceOrdinal)??[],notes:[]});
  const ledger=[],warnings=[],formMap=new Map(),aliases=[],rejected=[];
  const posOf=e=>[...new Set(e.senses.map(s=>s.pos).filter(p=>p!=='unknown'))];
  function attempt(surface,target,relation,proof,evidence,alias=false,exactComponent=null){
    let surfaceKey=null;try{surfaceKey=normalize(surface);}catch{/* recorded below */}
    const results=exactComponent?index.resolveComponent(exactComponent):index.resolve(target,{pos:proof.pos??null});
    const targets=[...new Set(results.filter(r=>r.status==='TARGET_PRESENT').map(r=>r.targetComponentKey))];
    const selected=exactComponent?targets.filter(k=>k===exactComponent):targets;
    const unprovenPath=[];
    for(const branch of results)for(const node of branch.path??[])if(node.startsWith('source:')){
      const row=index.sources.get(Number(node.slice(7)));
      if(row?.outcome==='ALIAS')for(const ref of row.roots)for(const t of ref.targets){
        const step=classifyIdentity({surface:row.indexKey,target:t.target,...ref});
        if(ref.conflict||!step.identityProven)unprovenPath.push({sourceOrdinal:row.sourceOrdinal,targetLiteral:t.target,classification:step});
      }
    }
    const decision={decisionId:stableId(['decision-e03',surface,target,relation,evidence,exactComponent]),surface,surfaceKey,targetLiteral:target,relation,classification:proof,sourceOrdinal:evidence.sourceOrdinal,sourceRecordHash:evidence.sourceRecordHash,sourceRange:evidence.sourceRange,evidence,resolutions:results,targetComponentKeys:selected,alias,accepted:[],rejected:[]};
    if(!surfaceKey)decision.reason='UNSUPPORTED_SURFACE';
    else if(!proof.identityProven)decision.reason=proof.category==='UNKNOWN'?'IDENTITY_UNPROVEN':['SPELLING_VARIANT','CONTRACTION'].includes(proof.category)?'RELATION_CONTRACT_PENDING':'NON_IDENTITY_RELATION';
    else if(unprovenPath.length){decision.reason='UNPROVEN_REDIRECT_IDENTITY_PATH';decision.unprovenPath=unprovenPath;}
    else if(results.some(r=>r.status!=='TARGET_PRESENT'))decision.reason='UNRESOLVED_TARGET_BRANCH';
    else if(!selected.length)decision.reason='NO_PROVEN_COMPONENT';
    else for(const k of selected){
      const e=byKey.get(k),ps=posOf(e),allPos=[...new Set(e.senses.map(s=>s.pos))];
      if(ps.length!==1||allPos.includes('unknown')||proof.pos&&ps[0]!==proof.pos){decision.rejected.push({targetComponentKey:k,reason:'POS_SCOPE_CONTRACT_PENDING',pos:allPos});continue;}
      if(literalKey(surface)===literalKey(e.headword)){decision.rejected.push({targetComponentKey:k,reason:'SAME_FORM_EVIDENCE_ONLY'});continue;}
      decision.accepted.push(k);const key=JSON.stringify([surfaceKey,k,relation]),f=formMap.get(key);
      if(f)f.evidence.push(evidence);else formMap.set(key,{surfaceKey,entryId:k,relation,evidence:[evidence],priority:relation==='INFLECTION'?10:20});
    }
    decision.reason??=decision.accepted.length?'ACCEPTED_COMPONENT_IDENTITY':decision.rejected[0]?.reason??'NO_PROVEN_COMPONENT';
    decision.outcome=decision.accepted.length?'ACCEPTED':decision.reason==='SAME_FORM_EVIDENCE_ONLY'?'EVIDENCE_ONLY':decision.reason.includes('PENDING')?'PENDING':'REJECTED';
    ledger.push(decision);if(!decision.accepted.length)rejected.push(decision);
    if(!proof.identityProven)warnings.push({sourceOrdinal:evidence.sourceOrdinal,surface,target,reason:decision.reason,category:proof.category,decisionId:decision.decisionId});
    return decision;
  }
  const ev=(d,n,ruleId)=>({sourceOrdinal:d.sourceOrdinal,region:n.region??d.sectionOrder??null,componentOrder:n.componentOrder??d.componentOrder??0,sourceRecordHash:d.sourceRecordHash,sourceRange:n.sourceRange??null,sourceLabel:n.relation??null,ruleId,edgeId:n.edgeId??null});
  for(const d of disposition.filter(d=>d.outcome==='ALIAS')){
    const decisions=[];
    for(const ref of (byRef.get(d.sourceOrdinal)??[]).filter(r=>r.root))for(const t of ref.targets){
      let proof=classifyIdentity({surface:d.indexKey,target:t.target,...ref});
      if(ref.conflict)proof={category:'UNKNOWN',identityProven:false,ruleId:'E03_DISPLAY_CONFLICT'};
      decisions.push(attempt(d.indexKey,t.target,proof.category.includes('INFLECTION')?'INFLECTION':'REDIRECT',proof,ev(d,{...ref,edgeId:t.edgeId},proof.ruleId),true));
    }
    aliases.push({sourceOrdinal:d.sourceOrdinal,indexKey:d.indexKey,resolved:decisions.length>0&&decisions.every(d=>d.resolutions.length&&d.resolutions.every(r=>r.status==='TARGET_PRESENT')),mapped:decisions.some(d=>d.accepted.length),partial:decisions.some(d=>d.accepted.length)&&decisions.some(d=>d.reason!=='ACCEPTED_COMPONENT_IDENTITY'||d.rejected.length>0),decisionIds:decisions.map(d=>d.decisionId)});
  }
  for(const e of entries){
    const dedup=new Set();
    for(const n of e.notes.filter(n=>n.kind==='EXPLICIT_INFLECTION'&&(n.componentOrder??0)===e.componentOrder)){
      const text=n.relation+' of '+n.target;let proof=classifyIdentity({surface:e.headword,target:n.target,relationText:text});
      if(n.identityEvidence?.sourceConflict)proof=n.identityEvidence;
      attempt(e.headword,n.target,'INFLECTION',proof,ev(e,n,proof.ruleId));dedup.add(JSON.stringify(n.sourceRange));
    }
    // E02 explicit bilingual relation assertions are evaluated from the original paragraph,
    // independently of whether the legacy English-only detector emitted a note.
    for(const r of e.references??[])if(!r.root&&!dedup.has(JSON.stringify(r.sourceRange)))for(const t of r.targets){
      const proof=classifyIdentity({surface:e.headword,target:t.target,...r});
      if(proof.category.includes('INFLECTION')||proof.category==='CONTRACTION'||proof.category==='SPELLING_VARIANT')attempt(e.headword,t.target,proof.category.includes('INFLECTION')?'INFLECTION':proof.category,proof,ev(e,{...r,edgeId:t.edgeId},proof.ruleId));
    }
    if(e.componentOrder===0)for(const n of e.notes.filter(n=>n.kind==='EXPLICIT_FORM_TABLE'&&n.region===e.sectionOrder)){
      const forms=explicitForms(n.raw);
      if(!forms.length){ledger.push({decisionId:stableId(['table',e.entryId,n.sourceRange]),sourceOrdinal:e.sourceOrdinal,sourceRange:n.sourceRange,sourceRecordHash:e.sourceRecordHash,targetComponentKeys:[e.entryId],outcome:'REJECTED',reason:'UNSUPPORTED_FORM_TABLE_STRUCTURE',classification:{category:'UNKNOWN',ruleId:'E03_UNSUPPORTED_FORM_TABLE'}});continue;}
      const ps=posOf(e);
      for(const surface of forms)attempt(surface,e.headword,'INFLECTION',{category:literalKey(surface)===literalKey(e.headword)?'SAME_FORM_INFLECTION':'INFLECTION',identityProven:true,pos:ps.length===1?ps[0]:null,ruleId:'E03_EXPLICIT_OWNER_FORM_TABLE'},ev(e,n,'E03_EXPLICIT_OWNER_FORM_TABLE'),false,e.entryId);
    }
  }
  const forms=[...formMap.values()].sort((a,b)=>Buffer.compare(Buffer.from(a.surfaceKey),Buffer.from(b.surfaceKey))||Buffer.compare(Buffer.from(a.entryId),Buffer.from(b.entryId))||Buffer.compare(Buffer.from(a.relation),Buffer.from(b.relation)));
  for(const f of forms)f.evidence.sort(compareEvidence);
  const searchable=new Set([...entries.map(e=>normalize(e.headword)),...forms.map(f=>f.surfaceKey)]);
  const summary={aliasTotal:aliases.length,aliasResolved:aliases.filter(a=>a.resolved).length,aliasMapped:aliases.filter(a=>a.mapped).length,aliasUnmapped:aliases.filter(a=>!a.mapped).length,aliasPartial:aliases.filter(a=>a.partial).length,formCandidates:ledger.length,formAccepted:ledger.filter(d=>d.outcome==='ACCEPTED').length,formRejected:ledger.filter(d=>d.outcome==='REJECTED').length,formPending:ledger.filter(d=>d.outcome==='PENDING').length,identityRisks:warnings.length,distinctSearchableKeys:searchable.size};
  return {forms,generated:ledger.length,rejected,identityWarnings:warnings,ledger,aliases,summary,index};
}
