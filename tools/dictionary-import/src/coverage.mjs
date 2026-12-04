import {readFile,writeFile,mkdir,access,unlink} from 'node:fs/promises';
import {resolve,dirname,join} from 'node:path';
import {rows} from './bundle.mjs';
import {fingerprint,sha256} from './parser-adapter.mjs';
import {normalize} from './normalize.mjs';
import {wordAt} from '../../../frontend/src/features/reader/engine/selection.ts';
import {representativeWords} from './diagnose.mjs';

export function tokenizeBlock(text){
  const spans=[];
  for(const match of text.matchAll(/[A-Za-z'’\-]+/gu)){const word=wordAt(text,match.index);if(!word)continue;let key=null;try{key=normalize(word.surface);}catch{/* retain unsupported occurrence */}spans.push({...word,key});}
  return spans;
}
export function freezeFrequent(counts,size=2000){return [...counts].sort((a,b)=>b[1]-a[1]||Buffer.compare(Buffer.from(a[0]),Buffer.from(b[0]))).slice(0,size).map(([key,occurrences])=>({key,occurrences}));}
export function roleIdentity(e,s){return sha256(JSON.stringify(['sense-role-address-v1',e.sourceRecordHash,e.headword??e.lemmaKey,e.sourceRange,s.sourceRange,sha256(s.zh??''),s.rawPos??null,s.pos,(s.labels??[]).map(l=>l.raw)]));}
export function usesScopedMappings(version){
  if(['col-extract-r5-identity-scope-1-dev1','col-extract-r5-identity-scope-2-dev1-r1','col-extract-r5-identity-scope-2-dev1-r1-partial'].includes(version))return true;
  if(['col-extract-r4','col-extract-r4-e01','col-extract-r4-e02','col-extract-r4-e01-e02','col-extract-r4-e03','col-extract-r4-e01-e02-e03'].includes(version))return false;
  throw Error('COVERAGE_RULES_UNSUPPORTED');
}
export function validateEvaluationManifest(manifest){
  const safeName=v=>typeof v==='string'&&/^[a-z0-9][a-z0-9-]{0,63}$/u.test(v),baselines=manifest.baselines??[];
  if(manifest.schemaVersion!=='readict-coverage-evaluation-1'||manifest.sampleSize!==2000||!Array.isArray(manifest.corpora)||manifest.corpora.length<3||!Array.isArray(baselines)||typeof manifest.evaluationCatalog!=='string'||! /^[a-f0-9]{64}$/u.test(manifest.evaluationCatalogSha256??''))throw Error('COVERAGE_MANIFEST_INVALID');
  if(new Set(manifest.corpora.map(c=>c.corpusId)).size!==manifest.corpora.length||manifest.corpora.some(c=>!safeName(c.corpusId)||! /^[a-f0-9]{64}$/u.test(c.sourceSha256??'')))throw Error('COVERAGE_CORPUS_INVALID');
  if(new Set(baselines.map(b=>b.name)).size!==baselines.length||baselines.some(b=>!safeName(b.name)||b.name==='dev1'||typeof b.diagnostic!=='string'||typeof b.mappings!=='string'))throw Error('COVERAGE_MODE_INVALID');
}
export function validateProjectionScope(form,entry){
  const keys=form.scope?.senseKeys,all=(entry?.senses??[]).filter(s=>s.contentRole==='INDEPENDENT').map(s=>'p'+s.providerOrder);
  if(!entry||!['ENTRY_ALL','SENSE_SET'].includes(form.scope?.kind)||!Array.isArray(keys)||!keys.length||new Set(keys).size!==keys.length||keys.some(k=>!all.includes(k))||form.scope.kind==='ENTRY_ALL'&&JSON.stringify(keys)!==JSON.stringify(all))throw Error('COVERAGE_SCOPE_INVALID');
}
export function queryProjection(key,exact,mapped,entries,scoped=false,roles=null){
  const selected=new Map();
  function add(k,allowed){const e=entries.get(k);if(!e)return;let set=selected.get(k);if(!set){set=new Set();selected.set(k,set);}for(const s of e.senses)if(!allowed||allowed.has('p'+s.providerOrder))set.add(s.providerOrder);}
  for(const k of exact.get(key)??[])add(k);
  for(const f of mapped.get(key)??[])add(f.targetComponentKey,scoped?new Set(f.scope.senseKeys):null);
  const candidates=[],lemmas=new Set();let independent=0,relation=0;
  for(const [k,orders]of selected){const e=entries.get(k),ss=[];for(const i of orders){const s=e.senses.find(s=>s.providerOrder===i);const role=s.contentRole??roles?.get(s.roleIdentity)??'UNRESOLVED';if(role==='INDEPENDENT'){independent++;ss.push('p'+i);}if(role==='RELATION_ONLY')relation++;}if(ss.length){lemmas.add(e.lemmaKey);candidates.push({entryKey:k,lemmaKey:e.lemmaKey,senseKeys:ss,...(e.adoptionClass?{adoptionClass:e.adoptionClass}:{})});}}
  return {status:lemmas.size>1?'AMBIGUOUS':lemmas.size?'FOUND':'NOT_FOUND',structuralHit:selected.size>0,independentHit:independent>0,relationDisplayAvailable:relation>0,lemmaKeys:[...lemmas].sort(),candidates};
}
export async function coverage({'evaluation-manifest':manifestPath,diagnostic,mappings,out}){
  const manifest=JSON.parse(await readFile(manifestPath,'utf8')),base=dirname(resolve(manifestPath)),path=p=>resolve(base,p);
  validateEvaluationManifest(manifest);
  await mkdir(out);await writeFile(join(out,'.partial'),'coverage incomplete\n',{flag:'wx'});
  const corpora=[],counts=new Map(),contexts=[];
  for(const c of manifest.corpora){
    if(c.status==='FAILED'){corpora.push({corpusId:c.corpusId,status:'FAILED',reason:c.reason,sourceSha256:c.sourceSha256});continue;}
    const f=await fingerprint(path(c.index));if(f.sha256!==c.indexSha256)throw Error('CORPUS_INDEX_HASH');
    const index=JSON.parse(await readFile(path(c.index),'utf8'));if(index.schemaVersion!=='readict-text-index-1'||index.pipelineVersion!=='epub-safe-v1'||index.segmentRules!=='segment-rules-v1')throw Error('CORPUS_PIPELINE_VERSION');
    const freq=new Map();let tokens=0,unsupported=0,allTextRuns=0,allTokenUnits=0;
    for(const chapter of index.chapters)for(const b of chapter.blocks){
      if(b.text.length!==b.utf16Length||sha256(b.text)!==b.textHash)throw Error('CORPUS_BLOCK_HASH');
      allTextRuns+=(b.text.match(/\S+/gu)??[]).length;
      const spans=tokenizeBlock(b.text);allTokenUnits+=(b.text.match(/[A-Za-z'’\-]+|[^\sA-Za-z'’\-]+/gu)??[]).length;
      for(const w of spans){tokens++;if(!w.key){unsupported++;continue;}freq.set(w.key,(freq.get(w.key)??0)+1);counts.set(w.key,(counts.get(w.key)??0)+1);if(parseInt(sha256(JSON.stringify([c.corpusId,chapter.spineHref,b.blockId,w.start])).slice(0,8),16)%97===0)contexts.push({corpusId:c.corpusId,key:w.key,spineHref:chapter.spineHref,blockId:b.blockId,start:w.start,end:w.end,textHash:b.textHash});}
    }
    corpora.push({corpusId:c.corpusId,status:'OK',sourceSha256:c.sourceSha256,indexSha256:f.sha256,tokens,unsupported,allTextRuns,allTokenUnits,freq});
  }
  const frequent=freezeFrequent(counts);if(frequent.length!==2000)throw Error('INSUFFICIENT_FREQUENCY_KEYS');
  if(manifest.frozenFrequency){const f=await fingerprint(path(manifest.frozenFrequency));if(f.sha256!==manifest.frozenFrequencySha256)throw Error('FROZEN_FREQUENCY_HASH');const old=JSON.parse(await readFile(path(manifest.frozenFrequency),'utf8'));if(JSON.stringify(old.keys)!==JSON.stringify(frequent)||JSON.stringify(old.corpora.filter(c=>c.status==='OK').map(c=>[c.corpusId,c.indexSha256,c.sourceSha256]))!==JSON.stringify(corpora.filter(c=>c.status==='OK').map(c=>[c.corpusId,c.indexSha256,c.sourceSha256])))throw Error('FROZEN_FREQUENCY_CHANGED');}
  const catalog=JSON.parse(await readFile(path(manifest.evaluationCatalog),'utf8'));
  if((await fingerprint(path(manifest.evaluationCatalog))).sha256!==manifest.evaluationCatalogSha256)throw Error('COVERAGE_CATALOG_HASH');
  const evaluationCategories=frequent.map(f=>({key:f.key,category:catalog[f.key]??'UNRESOLVED'}));
  const frozen={schemaVersion:'readict-frequency-freeze-1',meaning:'top keys from successfully indexed corpora; failed corpora remain explicit and do not enter numeric denominators',keys:frequent,evaluationCategories,corpora:corpora.map(({freq,...c})=>c)};
  // Freeze before loading any dictionary projection.
  await writeFile(join(out,'frequency-freeze.json'),JSON.stringify(frozen,null,2)+'\n',{flag:'wx'});
  const roles=new Map(),quarantinedKeys=new Set(),roleDiagnostic=manifest.roleDiagnostic?path(manifest.roleDiagnostic):diagnostic,roleInputs=[];
  for(const file of ['candidates.jsonl','quarantine.jsonl']){roleInputs.push({mode:'role-evidence',path:join(roleDiagnostic,file),...await fingerprint(join(roleDiagnostic,file))});for await(const row of rows(join(roleDiagnostic,file)))for(const e0 of file==='candidates.jsonl'?[row]:row.regions??[]){const e={...e0,sourceRecordHash:row.sourceRecordHash};for(const s of e.senses)if(s.contentRole){const id=roleIdentity(e,s),old=roles.get(id);roles.set(id,old&&old!==s.contentRole?'UNRESOLVED':s.contentRole);}}}
  for await(const row of rows(join(diagnostic,'quarantine.jsonl')))for(const e of row.regions??[])quarantinedKeys.add(e.lemmaKey);
  const referenceReport=JSON.parse(await readFile(join(diagnostic,'quality-report.json'),'utf8')),inputs=[...roleInputs];
  const modes=[...(manifest.baselines??[]).map(b=>({...b,diagnostic:path(b.diagnostic),mappings:path(b.mappings)})),{name:'dev1',diagnostic:resolve(diagnostic),mappings:resolve(mappings)}],results=[];
  for(const mode of modes){
    for(const p of [join(mode.diagnostic,'.partial'),join(mode.mappings,'.partial')]){let exists=true;try{await access(p);}catch(e){if(e.code!=='ENOENT')throw e;exists=false;}if(exists)throw Error('COVERAGE_INPUT_INCOMPLETE');}
    await access(join(mode.mappings,'complete.json'));const report=JSON.parse(await readFile(join(mode.diagnostic,'quality-report.json'),'utf8')),complete=JSON.parse(await readFile(join(mode.mappings,'complete.json'),'utf8'));
    if(!report.diagnosticOnly||complete.source.sha256!==report.source.sha256||report.source.sha256!==referenceReport.source.sha256||complete.rulesVersion!==report.rulesVersion)throw Error('COVERAGE_DICTIONARY_INPUT');
    const partial=report.rulesVersion.endsWith('-r1-partial'),bound=[join(mode.diagnostic,'candidates.jsonl'),join(mode.mappings,'forms.jsonl'),...(partial?[join(mode.diagnostic,'partial-candidates.jsonl')]:[])];for(const p of bound)inputs.push({mode:mode.name,path:p,...await fingerprint(p)});
    const entries=new Map(),exact=new Map(),mapped=new Map(),scoped=usesScopedMappings(report.rulesVersion),roleMatchStatistics={own:0,verifiedTransfer:0,unmatched:0};
    for(const file of ['candidates',...(partial?['partial-candidates']:[])])for await(const e of rows(join(mode.diagnostic,file+'.jsonl'))){entries.set(e.entryKey,{lemmaKey:e.lemmaKey,adoptionClass:e.adoptionClass,senses:e.senses.map(s=>{const id=roleIdentity(e,s);if(s.contentRole&&s.identityEvidence?.contentRole!==s.contentRole)throw Error('ROLE_EVIDENCE_CONFLICT');roleMatchStatistics[s.contentRole?'own':roles.has(id)?'verifiedTransfer':'unmatched']++;return {providerOrder:s.providerOrder,contentRole:s.contentRole??roles.get(id)??'UNRESOLVED',roleIdentity:id};})});if(!exact.has(e.lemmaKey))exact.set(e.lemmaKey,[]);exact.get(e.lemmaKey).push(e.entryKey);}
    for await(const f of rows(join(mode.mappings,'forms.jsonl'))){if(scoped)validateProjectionScope(f,entries.get(f.targetComponentKey));if(!mapped.has(f.surfaceKey))mapped.set(f.surfaceKey,[]);mapped.get(f.surfaceKey).push({targetComponentKey:f.targetComponentKey,relation:f.relation,scope:f.scope});}
    const queries=new Map([...counts.keys()].map(k=>[k,queryProjection(k,exact,mapped,entries,scoped,roles)]));
    const books=corpora.map(c=>{if(c.status!=='OK')return {corpusId:c.corpusId,status:c.status,reason:c.reason};let weighted=0,unique=0,structural=0,relation=0;for(const [key,n]of c.freq){const q=queries.get(key);if(q.independentHit){unique++;weighted+=n;}if(q.structuralHit)structural+=n;if(q.relationDisplayAvailable)relation+=n;}return {corpusId:c.corpusId,status:'OK',uniqueTotal:c.freq.size,uniqueHits:unique,uniqueCoverage:unique/c.freq.size,weightedTotal:[...c.freq.values()].reduce((a,b)=>a+b,0),weightedHits:weighted,weightedCoverage:weighted/(c.tokens-c.unsupported),structuralTokenHits:structural,relationDisplayTokenHits:relation,allTextRuns:c.allTextRuns,allTokenUnits:c.allTokenUnits,allTokenCoverage:weighted/c.allTokenUnits};});
    const high=frequent.map(f=>({...f,...queries.get(f.key),category:exact.has(f.key)&&mapped.has(f.key)?'MULTI_ROLE':exact.has(f.key)?'LEMMA':mapped.has(f.key)?'FORM':'UNRESOLVED'}));
    // Classification is separately frozen from the union of source-backed exact
    // and mapping evidence across modes below, not from DEV1 adoption alone.
    const overall={uniqueTotal:counts.size,uniqueHits:[...queries.values()].filter(q=>q.independentHit).length,weightedTotal:[...counts.values()].reduce((a,b)=>a+b,0),weightedHits:[...counts].reduce((n,[k,v])=>n+(queries.get(k).independentHit?v:0),0),successfulCorpora:books.filter(b=>b.status==='OK').length,failedCorpora:books.filter(b=>b.status!=='OK').length};
    overall.uniqueCoverage=overall.uniqueHits/overall.uniqueTotal;overall.weightedCoverage=overall.weightedHits/overall.weightedTotal;
    for(const book of books)if(book.status==='OK'){const c=corpora.find(c=>c.corpusId===book.corpusId);book.relationOnlyExtraTokens=[...c.freq].reduce((n,[k,v])=>n+(!queries.get(k).independentHit&&queries.get(k).relationDisplayAvailable?v:0),0);}
    results.push({name:mode.name,rulesVersion:report.rulesVersion,sourceSha256:report.source.sha256,roleMatchStatistics,overall,books,highFrequency:high,fixedQueries:representativeWords.map(key=>({key,...queryProjection(key,exact,mapped,entries,scoped,roles)}))});
    for(const book of books)if(book.status==='OK'){const c=corpora.find(c=>c.corpusId===book.corpusId);book.currentQuarantinedExactMissingTokens=[...c.freq].reduce((n,[k,v])=>n+(!queries.get(k).independentHit&&quarantinedKeys.has(k)?v:0),0);book.nonSelectableUnitRatio=(c.allTokenUnits-c.tokens)/c.allTokenUnits;}
    await writeFile(join(out,mode.name+'-queries.jsonl'),[...queries].map(([key,q])=>JSON.stringify({key,occurrences:counts.get(key),...q})).join('\n')+'\n');
  }
  for(const r of results){r.categoryCoverage={};for(const f of evaluationCategories){const a=r.categoryCoverage[f.category]??={total:0,hits:0};a.total++;a.hits+=r.highFrequency.find(q=>q.key===f.key).independentHit?1:0;}}
  for(const input of inputs)if((await fingerprint(input.path)).sha256!==input.sha256)throw Error('COVERAGE_INPUT_CHANGED');
  const summary={schemaVersion:'readict-offline-coverage-1',diagnosticOnly:true,releaseEligible:false,corpusComplete:corpora.every(c=>c.status==='OK'),sampleKeys:2000,inputFingerprints:inputs.map(({path,...i})=>i),evaluationCategoryMeaning:'frozen historical source evidence catalog, including unadopted candidates; not gold morphology',allTokenDefinition:'selectable word spans plus maximal non-whitespace non-word runs',evaluationCategories,results};
  if(process.resourceUsage().maxRSS*1024>1024**3)throw Error('RSS_BUDGET_EXCEEDED');
  await writeFile(join(out,'coverage.json'),JSON.stringify(summary,null,2)+'\n');await writeFile(join(out,'contexts.json'),JSON.stringify(contexts)+'\n');await writeFile(join(out,'run.json'),JSON.stringify({peakRssBytes:process.resourceUsage().maxRSS*1024})+'\n');await unlink(join(out,'.partial'));return {diagnosticOnly:true,corpusComplete:summary.corpusComplete,sampleKeys:2000,modes:results.map(r=>({name:r.name,books:r.books}))};
}
