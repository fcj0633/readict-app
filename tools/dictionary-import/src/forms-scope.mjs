import {explicitForms,compareEvidence} from './forms.mjs';
import {stableId} from './shared-index.mjs';
import {listedFeatures,labelFeatures,relationProof,supportsSense} from './scope-identity.mjs';
import {literalKey} from './references.mjs';
import {normalize} from './normalize.mjs';
import {grammaticalFeatures,supportsSenseR1} from './identity-r1.mjs';

export function validateScope(form,entry) {
  const keys=form.scope?.senseKeys,all=entry.senses.filter(s=>s.contentRole==='INDEPENDENT').map(s=>'p'+s.providerOrder);
  if(form.entryId!==entry.entryId||!['ENTRY_ALL','SENSE_SET'].includes(form.scope?.kind)||!Array.isArray(keys)||!keys.length||new Set(keys).size!==keys.length)throw Error('SCOPE_INVALID');
  if(keys.some((k,i)=>!all.includes(k)||i&&Number(keys[i-1].slice(1))>=Number(k.slice(1))))throw Error('SCOPE_MEMBER_INVALID');
  if(!Array.isArray(form.claims)||!form.claims.length||!Array.isArray(form.evidence)||!form.evidence.length)throw Error('SCOPE_CLAIM_INVALID');
  for(const claim of form.claims){
    if(!claim.grammaticalFeatures?.length||claim.grammaticalFeatures.some(f=>!grammaticalFeatures.includes(f)))throw Error('SCOPE_FEATURE_INVALID');
    if(!Array.isArray(claim.senseKeys)||!claim.senseKeys.length||new Set(claim.senseKeys).size!==claim.senseKeys.length||!Array.isArray(claim.evidenceIds)||!claim.evidenceIds.length)throw Error('SCOPE_CLAIM_INVALID');
    const proof=form.evidence.filter(e=>claim.evidenceIds.includes(e.evidenceId));
    if(!proof.some(e=>['SOURCE_RELATION','SOURCE_FORM_TABLE','TARGET_VARIANT_DECLARATION'].includes(e.evidenceKind)))throw Error('SCOPE_ORIGIN_MISSING');
    for(const key of claim.senseKeys){const sense=entry.senses.find(s=>'p'+s.providerOrder===key);if(!sense||!proof.some(e=>e.evidenceKind==='TARGET_SENSE_SCOPE'&&e.targetEntryKey===entry.entryId&&e.targetSenseKeys.includes(key)&&e.sourceRecordHash===entry.sourceRecordHash&&JSON.stringify(e.sourceRange)===JSON.stringify(sense.sourceRange)))throw Error('SCOPE_TARGET_PROOF_INVALID');}
  }
  const union=new Set(form.claims.flatMap(c=>c.senseKeys));
  if(union.size!==keys.length||keys.some(k=>!union.has(k))||form.claims.some(c=>!c.evidenceIds.length||c.evidenceIds.some(id=>!form.evidence.some(e=>e.evidenceId===id))))throw Error('SCOPE_CLAIM_INVALID');
  if(form.scope.kind==='ENTRY_ALL'&&JSON.stringify(keys)!==JSON.stringify(all))throw Error('ALL_SCOPE_INVALID');
}

export function calculateFormsScope(args) {
  const entries=new Map(args.entries.map(e=>[e.entryId,e])),forms=new Map(),ledger=[],warnings=[],aliases=[];
  const bySource=new Map(args.disposition.map(d=>[d.sourceOrdinal,d]));
  const byRef=new Map();for(const r of args.refs??[]){if(!byRef.has(r.sourceOrdinal))byRef.set(r.sourceOrdinal,[]);byRef.get(r.sourceOrdinal).push(r);}
  const index=args.resolutionIndex;
  // Unit fixtures can omit a snapshot; production audit always uses the shared
  // frozen resolver. Never retain a second full E03 decision/form graph.
  const resolve=(target,pos,component)=>index?(component?index.resolveComponent(component):index.resolve(target,{pos})):args.entries.filter(e=>(!component||e.entryId===component)&&literalKey(e.headword)===literalKey(target)&&(!pos||e.senses.some(s=>s.pos===pos))).map(e=>({status:'TARGET_PRESENT',targetComponentKey:e.entryId,path:[e.entryId]}));
  function attempt(surface,target,proof,source,n,alias=false,component=null){
    let surfaceKey=null;try{surfaceKey=normalize(surface);}catch{}
    const resolutions=resolve(target,proof.pos??null,component),unprovenPath=[];
    for(const branch of resolutions)for(const node of branch.path??[])if(node.startsWith('source:')){const sr=index?.sources.get(Number(node.slice(7)));if(sr?.outcome==='ALIAS')for(const ref of sr.roots)for(const t of ref.targets){const p=relationProof(sr.indexKey,t.target,ref);if(ref.conflict||!p.identityProven)unprovenPath.push({sourceOrdinal:sr.sourceOrdinal});}}
    const evidence={sourceOrdinal:source.sourceOrdinal,region:n.region??source.sectionOrder??null,componentOrder:source.componentOrder??0,sourceRecordHash:source.sourceRecordHash,sourceRange:n.sourceRange??null,ruleId:proof.ruleId,edgeId:n.edgeId??null};
    return {decisionId:stableId(['scope-decision-v1',surface,target,evidence,component]),surface,surfaceKey,targetLiteral:target,relation:proof.category?.includes('INFLECTION')?'INFLECTION':'REDIRECT',classification:proof,sourceOrdinal:source.sourceOrdinal,sourceRecordHash:source.sourceRecordHash,sourceRange:evidence.sourceRange,evidence,resolutions,targetComponentKeys:[...new Set(resolutions.filter(r=>r.status==='TARGET_PRESENT').map(r=>r.targetComponentKey))],unprovenPath,alias};
  }
  function* attempts(){
    for(const source of args.disposition)if(source.outcome==='ALIAS')for(const r of (byRef.get(source.sourceOrdinal)??[]).filter(r=>r.root))for(const t of r.targets)yield attempt(source.indexKey,t.target,relationProof(source.indexKey,t.target,r),source,{...r,edgeId:t.edgeId},true);
    for(const e of args.entries){
      const seen=new Set();
      for(const n of e.notes.filter(n=>n.kind==='EXPLICIT_INFLECTION'&&(n.componentOrder??0)===e.componentOrder)){const proof=args.r1&&n.features?{category:'INFLECTION',identityProven:true,pos:n.features.includes('PLURAL')?'noun':['COMPARATIVE','SUPERLATIVE'].some(f=>n.features.includes(f))?null:'verb',features:n.features,ruleId:n.ruleId}:relationProof(e.headword,n.target,{relationText:n.relation+' of '+n.target});yield attempt(e.headword,n.target,n.identityEvidence?.sourceConflict?n.identityEvidence:proof,e,n);seen.add(JSON.stringify(n.sourceRange));}
      for(const r of e.references??[])if(!r.root&&!seen.has(JSON.stringify(r.sourceRange)))for(const t of r.targets){const proof=relationProof(e.headword,t.target,r);if(proof.category.includes('INFLECTION')||['SPELLING_VARIANT','CONTRACTION'].includes(proof.category))yield attempt(e.headword,t.target,proof,e,{...r,edgeId:t.edgeId});}
      if(e.componentOrder===0)for(const n of e.notes.filter(n=>n.kind==='EXPLICIT_FORM_TABLE'&&n.region===e.sectionOrder))for(const surface of explicitForms(n.raw))yield attempt(surface,e.headword,{category:'INFLECTION',identityProven:true,ruleId:'E03_EXPLICIT_OWNER_FORM_TABLE'},e,n,false,e.entryId);
    }
  }
  const reverse=new Map();
  for(const e of args.entries)for(const n of e.notes.filter(n=>n.kind==='EXPLICIT_INFLECTION'&&!n.identityEvidence?.sourceConflict)){let key;try{key=normalize(e.headword);}catch{continue;}const k=JSON.stringify([key,literalKey(n.target)]);reverse.set(k,[...new Set([...(reverse.get(k)??[]),...(args.r1&&n.features?n.features:labelFeatures(n.relation))])]);}
  let generated=0,acceptedCount=0,pendingCount=0;const aliasState=new Map(),attemptStates={},identityStates={},scopeStates={},contributions={};
  function evidence(kind,source,range,ruleId,entry=null,keys=[],edgeId=null) {
    const e={evidenceKind:kind,sourceOrdinal:source.sourceOrdinal,region:source.sectionOrder??source.region??null,componentOrder:source.componentOrder??0,sourceRecordHash:source.sourceRecordHash,sourceRange:range??null,ruleId,edgeId,targetEntryKey:entry?.entryId??null,targetSenseKeys:keys};
    e.evidenceId=stableId(['scope-evidence-v1',...['evidenceKind','sourceOrdinal','region','componentOrder','sourceRecordHash','sourceRange','ruleId','edgeId','targetEntryKey','targetSenseKeys'].map(k=>e[k])]);return e;
  }
  for(const d of attempts()){
    const row=d;row.accepted=[];row.rejected=[];row.scopeDecisions=[];if(args.r1){row.newClaimCount=0;row.validProofCount=0;}
    if(!d.surfaceKey){row.reason='UNSUPPORTED_SOURCE_STRUCTURE';row.outcome='PENDING';}
    for(const k of d.surfaceKey?d.targetComponentKeys??[]:[]){
      const e=entries.get(k);if(!e)continue;
      const roots=(byRef.get(d.sourceOrdinal)??[]).filter(r=>r.root);
      const root=roots.find(r=>r.targets.some(t=>literalKey(t.target)===literalKey(d.targetLiteral)));
      let proof=d.classification,features=[],relation=d.relation,basis='EXPLICIT_RELATION_TARGET_BLOCK',cross=null;
      if(d.alias&&root)proof=relationProof(d.surface,d.targetLiteral,root);
      const intro=e.notes.find(n=>n.kind==='VARIANT_INTRO'&&n.region===e.sectionOrder&&(!args.r1||(n.componentOrder??0)===e.componentOrder)&&n.candidates?.some(c=>literalKey(c.surface)===literalKey(d.surface)));
      if(d.alias&&intro&&['UNKNOWN','SPELLING_VARIANT'].includes(proof.category)){relation='SPELLING_VARIANT';features=['SPELLING_VARIANT'];cross=intro;basis='TARGET_VARIANT_DECLARATION';}
      else if(proof.identityProven)features=args.r1&&proof.features?proof.features:labelFeatures(proof.relationLabel);
      else if(proof.category==='CONTRACTION'){
        // A source assertion alone proves a relation, but not its sense scope.
        row.rejected.push({targetComponentKey:k,reason:'CONTRACTION_TARGET_SCOPE_UNPROVEN'});continue;
      }
      const table=proof.ruleId==='E03_EXPLICIT_OWNER_FORM_TABLE';
      if(table){
        basis='OWNER_TYPED_BLOCK';const n=e.notes.find(n=>n.kind==='EXPLICIT_FORM_TABLE'&&n.region===e.sectionOrder&&JSON.stringify(n.sourceRange)===JSON.stringify(d.sourceRange));
        const named=explicitForms(n?.raw),ps=new Set(e.senses.filter(s=>s.contentRole==='INDEPENDENT').map(s=>s.pos));
        features=[...listedFeatures(d.surface,e.headword),...(reverse.get(JSON.stringify([d.surfaceKey,literalKey(e.headword)]))??[])];
        if(args.r1&&ps.has('noun')&&ps.has('verb')&&features.includes('PLURAL')&&!(reverse.get(JSON.stringify([d.surfaceKey,literalKey(e.headword)]))??[]).includes('PLURAL')){
          const alternate=named.filter(v=>literalKey(v)!==literalKey(d.surface)&&!listedFeatures(v,e.headword).includes('PLURAL')&&(reverse.get(JSON.stringify([literalKey(v),literalKey(e.headword)]))??[]).includes('PLURAL'));
          if(alternate.length){features=features.filter(f=>f!=='PLURAL');(row.featureRejections??=[]).push({targetComponentKey:k,feature:'PLURAL',reason:'R1_MIXED_TABLE_IRREGULAR_PLURAL_REQUIRES_DIRECT_PROOF',alternateListedForms:alternate});}
        }
        // A recognised table family provides positional evidence for irregulars;
        // the family is anchored by independently recognised listed slots.
        if(named.length>=3&&named.length<=4&&listedFeatures(named[0],e.headword).includes('PRESENT_PARTICIPLE')&&listedFeatures(named.at(-1),e.headword).includes('THIRD_PERSON')){
          if(literalKey(d.surface)===literalKey(named[1]))features.push('PAST_TENSE');
          if(named.length===4&&literalKey(d.surface)===literalKey(named[2]))features.push('PAST_PARTICIPLE');
        }
        if(named.length===1&&ps.has('noun')&&!ps.has('verb'))features.push('PLURAL');
      }
      const pathUnproven=(d.unprovenPath??[]).some(step=>{
        const sr=bySource.get(step.sourceOrdinal);return !intro||!sr||literalKey(sr.indexKey)!==literalKey(d.surface);
      });
      if(pathUnproven||d.resolutions.some(r=>r.status!=='TARGET_PRESENT')||!features.length||root?.conflict){row.rejected.push({targetComponentKey:k,reason:pathUnproven?'UNPROVEN_REDIRECT_IDENTITY_PATH':'SCOPE_EVIDENCE_INSUFFICIENT'});continue;}
      if(literalKey(d.surface)===literalKey(e.headword)){row.rejected.push({targetComponentKey:k,reason:'SAME_FORM_EVIDENCE_ONLY'});continue;}
      const mapkey=JSON.stringify([d.surfaceKey,k,relation]);
      for(const feature of [...new Set(features)].sort()){
        // A reverse comparison assertion does not license every homograph:
        // tables/typed blocks must anchor adjective/adverb comparison scope.
        if(['COMPARATIVE','SUPERLATIVE'].includes(feature)&&!table&&!e.notes.some(n=>n.kind==='EXPLICIT_FORM_TABLE'&&explicitForms(n.raw).some(v=>literalKey(v)===literalKey(d.surface))))continue;
        const selected=e.senses.filter(s=>args.r1?supportsSenseR1(s,feature,d.surface,{table,ownerForms:[e.headword,...e.notes.filter(n=>n.kind==='EXPLICIT_FORM_TABLE'&&n.region===e.sectionOrder).flatMap(n=>explicitForms(n.raw))]}):supportsSense(s,feature,d.surface));
        if(!selected.length)continue;
        const keys=selected.map(s=>'p'+s.providerOrder),origin=evidence(cross?'TARGET_VARIANT_DECLARATION':table?'SOURCE_FORM_TABLE':'SOURCE_RELATION',cross?e:d.evidence,cross?.sourceRange??d.sourceRange,proof.ruleId,e,[],d.evidence.edgeId);
        const proofs=selected.map(s=>{const p=evidence('TARGET_SENSE_SCOPE',e,s.sourceRange,args.r1?s.rawPos==='AUX'?'R1_AUXILIARY_FRAME_SCOPE':'R1_TYPED_GRAMMAR_SCOPE':'SCOPE_TYPED_GRAMMAR',e,['p'+s.providerOrder]);if(args.r1&&s.gradeEvidence?.length)p.supportingSourceRanges=s.gradeEvidence.map(g=>g.sourceRange);return p;});
        const ev=[origin,...proofs],ids=ev.map(v=>v.evidenceId).sort(),claim={senseKeys:keys,evidenceIds:ids,scopeBasis:basis,grammaticalFeatures:[feature]};
        claim.claimId=stableId(['scope-claim-v1',d.surfaceKey,k,relation,keys,ids,basis,[feature]]);
        let f=forms.get(mapkey);if(!f){f={surfaceKey:d.surfaceKey,entryId:k,relation,priority:relation==='INFLECTION'?10:20,evidence:[],claims:[]};forms.set(mapkey,f);}
        for(const v of ev)if(!f.evidence.some(x=>x.evidenceId===v.evidenceId))f.evidence.push(v);
        if(!f.claims.some(c=>c.claimId===claim.claimId)){f.claims.push(claim);if(args.r1)row.newClaimCount++;}if(args.r1)row.validProofCount++;
        row.scopeDecisions.push({targetComponentKey:k,feature,senseKeys:keys,claimId:claim.claimId});
      }
      if(args.r1?row.scopeDecisions.some(c=>c.targetComponentKey===k):forms.has(mapkey))row.accepted.push(k);else row.rejected.push({targetComponentKey:k,reason:'NO_PROVEN_INDEPENDENT_SENSE_SCOPE'});
    }
    row.uncoveredTargets=d.targetComponentKeys.map(k=>({targetComponentKey:k,senseKeys:(entries.get(k)?.senses??[]).filter(s=>s.contentRole==='INDEPENDENT'&&!row.scopeDecisions.some(c=>c.targetComponentKey===k&&c.senseKeys.includes('p'+s.providerOrder))).map(s=>'p'+s.providerOrder)}));
    row.reason=row.accepted.length?'ACCEPTED_SCOPED_IDENTITY':row.rejected[0]?.reason??d.reason??(d.resolutions.some(r=>r.status!=='TARGET_PRESENT')?'TARGET_NOT_QUERYABLE':'NO_RESOLVED_TARGET');
    row.outcome=row.accepted.length?'ACCEPTED':row.reason==='SAME_FORM_EVIDENCE_ONLY'?'EVIDENCE_ONLY':'PENDING';generated++;if(row.accepted.length)acceptedCount++;else pendingCount++;
    if(args.r1){row.contribution=row.newClaimCount?'NEW_CLAIM':row.validProofCount?'REPEATED_VALID_PROOF':'NO_VALID_PROOF';row.identityStatus=row.accepted.length||row.classification.identityProven?'PROVEN_IDENTITY':['SYNONYM','NAVIGATION','DERIVATION','CONTRACTION'].includes(row.classification.category)?'NON_IDENTITY':'UNRESOLVED_IDENTITY';row.scopeStatus=row.outcome==='EVIDENCE_ONLY'?'EVIDENCE_ONLY':row.accepted.length?'PROVEN_SCOPE':row.identityStatus==='PROVEN_IDENTITY'?'SCOPE_INSUFFICIENT':'NOT_AUTHORIZED';if(!row.accepted.length)warnings.push({decisionId:row.decisionId,sourceOrdinal:row.sourceOrdinal,identityStatus:row.identityStatus,scopeStatus:row.scopeStatus,reason:row.reason});}
    if(row.alias){let a=aliasState.get(row.sourceOrdinal);if(!a){a={sourceOrdinal:row.sourceOrdinal,indexKey:row.surface,resolved:true,mapped:false,partial:false,decisionIds:[]};aliasState.set(row.sourceOrdinal,a);}a.decisionIds.push(row.decisionId);a.resolved&&=row.resolutions.length>0&&row.resolutions.every(r=>r.status==='TARGET_PRESENT');a.mapped||=row.accepted.length>0;a.partial||=row.rejected.length>0;}
    if(args.r1)for(const [counts,key]of [[attemptStates,row.outcome],[identityStates,row.identityStatus],[scopeStates,row.scopeStatus],[contributions,row.contribution]])counts[key]=(counts[key]??0)+1;
    if(args.onDecision)args.onDecision(row);else ledger.push(row);
  }
  const sorted=[...forms.values()].sort((a,b)=>Buffer.compare(Buffer.from(JSON.stringify([a.surfaceKey,a.entryId,a.relation])),Buffer.from(JSON.stringify([b.surfaceKey,b.entryId,b.relation]))));
  for(const f of sorted){const e=entries.get(f.entryId),keys=[...new Set(f.claims.flatMap(c=>c.senseKeys))].sort((a,b)=>Number(a.slice(1))-Number(b.slice(1))),all=e.senses.filter(s=>s.contentRole==='INDEPENDENT').map(s=>'p'+s.providerOrder);f.scope={kind:JSON.stringify(keys)===JSON.stringify(all)?'ENTRY_ALL':'SENSE_SET',senseKeys:keys};f.evidence.sort((a,b)=>compareEvidence(a,b)||a.evidenceId.localeCompare(b.evidenceId));f.claims.sort((a,b)=>a.claimId.localeCompare(b.claimId));validateScope(f,e);}
  for(const a of aliasState.values())aliases.push({...a,partial:a.mapped&&a.partial});
  const rejected=ledger.filter(d=>!d.accepted.length);
  return {forms:sorted,generated,rejected,identityWarnings:warnings,ledger,aliases,summary:{...(args.r1?{attemptStates,identityStates,scopeStates,contributions,aliasPartial:aliases.filter(a=>a.partial).length}:{}),aliasTotal:aliases.length,aliasResolved:aliases.filter(a=>a.resolved).length,aliasMapped:aliases.filter(a=>a.mapped).length,aliasUnmapped:aliases.filter(a=>!a.mapped).length,formCandidates:generated,formAccepted:acceptedCount,formPending:pendingCount,scopeKinds:sorted.reduce((m,f)=>(m[f.scope.kind]=(m[f.scope.kind]??0)+1,m),{})}};
}
