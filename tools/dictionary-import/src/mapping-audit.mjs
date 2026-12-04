import { mkdir, readFile, writeFile, open, unlink, access } from 'node:fs/promises';
import {openSync,writeSync,closeSync} from 'node:fs';
import { join } from 'node:path';
import { rows } from './bundle.mjs';
import {SharedIndex} from './shared-index.mjs';
import { calculateFormsE03 } from './forms-e03.mjs';
import { calculateFormsScope } from './forms-scope.mjs';
import { calculateForms } from './forms.mjs';
import { fingerprint } from './parser-adapter.mjs';
import {PartialIndex} from './partial-r1.mjs';

export async function auditMappings({diagnostic,out}) {
  const started=performance.now();
  try { await access(join(diagnostic,'.partial')); throw new Error('DIAGNOSTIC_INCOMPLETE'); } catch(e){if(e.code!=='ENOENT')throw e;}
  const report=JSON.parse(await readFile(join(diagnostic,'quality-report.json'),'utf8'));
  if(!report.diagnosticOnly||!['col-extract-r4','col-extract-r4-e01','col-extract-r4-e02','col-extract-r4-e01-e02','col-extract-r4-e03','col-extract-r4-e01-e02-e03','col-extract-r5-identity-scope-1-dev1','col-extract-r5-identity-scope-2-dev1-r1','col-extract-r5-identity-scope-2-dev1-r1-partial'].includes(report.rulesVersion))throw new Error('DIAGNOSTIC_VERSION_UNSUPPORTED');
  const before=await fingerprint(join(diagnostic,'candidates.jsonl'));
  await mkdir(out);await writeFile(join(out,'.partial'),'mapping audit incomplete\n',{flag:'wx'});
  const r1=report.rulesVersion.startsWith('col-extract-r5-identity-scope-2-'),partial=report.rulesVersion.endsWith('-r1-partial'),scoped=r1||report.rulesVersion==='col-extract-r5-identity-scope-1-dev1',e03=scoped||report.rulesVersion.endsWith('-e03');
  const inputs=e03?['candidates.jsonl','dispositions.jsonl','references.jsonl','resolution-index.jsonl']:[];
  if(partial)inputs.push('partial-candidates.jsonl');
  const inputFingerprints=e03?Object.fromEntries(await Promise.all(inputs.map(async name=>[name,await fingerprint(join(diagnostic,name))]))):null;
  const entries=[],disposition=[],refs=[];
  const partialEntries=[];
  for(const name of ['candidates',...(partial?['partial-candidates']:[])])for await(const e of rows(join(diagnostic,name+'.jsonl'))){if(name==='partial-candidates')partialEntries.push({entryKey:e.entryKey,senses:e.senses.map(s=>({pos:s.pos}))});entries.push({...(e03?{sectionOrder:e.sectionOrder,sourceRecordHash:e.sourceRecordHash,sourceRange:e.sourceRange,references:e.references,senses:e.senses.map(s=>({pos:s.pos,experimentalIdentity:s.experimentalIdentity,sourceRange:s.sourceRange,providerOrder:s.providerOrder,...(scoped?{contentRole:s.contentRole,rawPos:s.rawPos,labels:s.labels.map(l=>({raw:l.raw})),...(r1?{gradeEvidence:s.gradeEvidence}:{}),...(s.rawPos==='N-PLURAL'||['adjective','adverb'].includes(s.pos)||r1&&s.rawPos==='AUX'?{lexicalText:s.lexicalText}:{})}:{})}))}:{}),entryId:e.entryKey,headword:e.headword,sourceOrdinal:e.sourceOrdinal,componentOrder:e.componentOrder,notes:e.notes});}
  for await(const d of rows(join(diagnostic,'dispositions.jsonl')))disposition.push(scoped?{sourceOrdinal:d.sourceOrdinal,indexKey:d.indexKey,sourceRecordHash:d.sourceRecordHash,outcome:d.outcome}:d);
  for await(const r of rows(join(diagnostic,'references.jsonl')))refs.push(r);
  let resolutionIndex;if(e03){const data=[];for await(const row of rows(join(diagnostic,'resolution-index.jsonl')))data.push(scoped?{...row,edges:[]}:row);resolutionIndex=partial?PartialIndex.restore(data,partialEntries):SharedIndex.restore(data);}
  let calculation;
  if(scoped){const fd=openSync(join(out,'decisions.jsonl'),'wx');try{calculation=calculateFormsScope({entries,disposition,refs,resolutionIndex,r1,onDecision:d=>{const line=JSON.stringify(d)+'\n';if(Buffer.byteLength(line)>512*1024)throw Error('JSONL_LINE_BUDGET');writeSync(fd,line);}});}finally{closeSync(fd);}}
  else calculation=e03?calculateFormsE03({entries,disposition,refs,resolutionIndex}):calculateForms({entries,disposition,refs,audit:true});
  const {forms,generated,rejected,identityWarnings}=calculation;
  const file=await open(join(out,'forms.jsonl'),'wx');
  try{for(const {entryId,...f} of forms){const line=JSON.stringify({targetComponentKey:entryId,...f})+'\n';if(Buffer.byteLength(line)>512*1024)throw new Error('JSONL_LINE_BUDGET');await file.write(line);}}finally{await file.close();}
  await writeFile(join(out,'rejected.json'),JSON.stringify(scoped?{count:calculation.summary.formPending,details:'decisions.jsonl'}:rejected,null,2));
  await writeFile(join(out,'identity-warnings.json'),JSON.stringify(identityWarnings,null,2));
  if(JSON.stringify(before)!==JSON.stringify(await fingerprint(join(diagnostic,'candidates.jsonl'))))throw new Error('DIAGNOSTIC_CHANGED');
  if(e03){for(const [name,values] of [...(scoped?[]:[['decisions',calculation.ledger]]),['aliases',calculation.aliases]]){const f=await open(join(out,name+'.jsonl'),'wx');try{for(const value of values){const line=JSON.stringify(value)+'\n';if(Buffer.byteLength(line)>512*1024)throw new Error('JSONL_LINE_BUDGET');await f.write(line);}}finally{await f.close();}}}
  if(e03)for(const name of inputs)if(JSON.stringify(inputFingerprints[name])!==JSON.stringify(await fingerprint(join(diagnostic,name))))throw new Error('DIAGNOSTIC_CHANGED');
  if(scoped&&process.resourceUsage().maxRSS*1024>1024**3)throw Error('RSS_BUDGET_EXCEEDED');
  const result={...(e03?{statistics:calculation.summary,inputFingerprints}:{}),schema:'readict-col-mapping-audit-1',diagnosticOnly:true,releaseEligible:false,rulesVersion:report.rulesVersion,source:report.source,entries:entries.length,generated,formCount:forms.length,rejectedAttempts:scoped?calculation.summary.formPending:rejected.length,identityWarnings:identityWarnings.length};
  await writeFile(join(out,'complete.json'),JSON.stringify(result,null,2));
  if(scoped)await writeFile(join(out,'run.json'),JSON.stringify({durationMs:Math.round(performance.now()-started),peakRssBytes:process.resourceUsage().maxRSS*1024,nodeVersion:process.version})+'\n');
  await unlink(join(out,'.partial'));return result;
}
