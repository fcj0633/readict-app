import { mkdir, readFile, writeFile, open, unlink, access } from 'node:fs/promises';
import { join } from 'node:path';
import { rows } from './bundle.mjs';
import { calculateForms } from './forms.mjs';
import { fingerprint } from './parser-adapter.mjs';

export async function auditMappings({diagnostic,out}) {
  try { await access(join(diagnostic,'.partial')); throw new Error('DIAGNOSTIC_INCOMPLETE'); } catch(e){if(e.code!=='ENOENT')throw e;}
  const report=JSON.parse(await readFile(join(diagnostic,'quality-report.json'),'utf8'));
  if(!report.diagnosticOnly||!['col-extract-r4','col-extract-r4-e01','col-extract-r4-e02','col-extract-r4-e01-e02'].includes(report.rulesVersion))throw new Error('DIAGNOSTIC_VERSION_UNSUPPORTED');
  const before=await fingerprint(join(diagnostic,'candidates.jsonl'));
  await mkdir(out);await writeFile(join(out,'.partial'),'mapping audit incomplete\n',{flag:'wx'});
  const entries=[],disposition=[],refs=[];
  for await(const e of rows(join(diagnostic,'candidates.jsonl')))entries.push({entryId:e.entryKey,headword:e.headword,sourceOrdinal:e.sourceOrdinal,componentOrder:e.componentOrder,notes:e.notes});
  for await(const d of rows(join(diagnostic,'dispositions.jsonl')))disposition.push(d);
  for await(const r of rows(join(diagnostic,'references.jsonl')))refs.push(r);
  const {forms,generated,rejected,identityWarnings}=calculateForms({entries,disposition,refs,audit:true});
  const file=await open(join(out,'forms.jsonl'),'wx');
  try{for(const {entryId,...f} of forms){const line=JSON.stringify({targetComponentKey:entryId,...f})+'\n';if(Buffer.byteLength(line)>512*1024)throw new Error('JSONL_LINE_BUDGET');await file.write(line);}}finally{await file.close();}
  await writeFile(join(out,'rejected.json'),JSON.stringify(rejected,null,2));
  await writeFile(join(out,'identity-warnings.json'),JSON.stringify(identityWarnings,null,2));
  if(JSON.stringify(before)!==JSON.stringify(await fingerprint(join(diagnostic,'candidates.jsonl'))))throw new Error('DIAGNOSTIC_CHANGED');
  const result={schema:'readict-col-mapping-audit-1',diagnosticOnly:true,releaseEligible:false,rulesVersion:report.rulesVersion,source:report.source,entries:entries.length,generated,formCount:forms.length,rejectedAttempts:rejected.length,identityWarnings:identityWarnings.length};
  await writeFile(join(out,'complete.json'),JSON.stringify(result,null,2));await unlink(join(out,'.partial'));return result;
}
