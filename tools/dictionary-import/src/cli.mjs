import { parseArgs } from 'node:util';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';
import { convert, validate } from './bundle.mjs';
import { diagnose } from './diagnose.mjs';
import { trace } from './trace.mjs';
import { auditMappings } from './mapping-audit.mjs';
import {coverage} from './coverage.mjs';
import { fingerprint, ParserAdapter, parserVersion, sha256 } from './parser-adapter.mjs';

export async function inspect(values) {
  const started = performance.now(); const result = { parserVersion, nodeVersion: process.version, rights: { status: 'UNVERIFIED', snapshotAllowed: false, distributionAllowed: false }, sources: {} };
  for (const kind of ['mdx', 'mdd']) {
    if (!values[kind]) continue;
    const before = await fingerprint(values[kind]); const parser = new ParserAdapter(values[kind], kind === 'mdd');
    let count = 0, maxRecordBytes = 0, duplicates = 0, crossBlockRecords = 0; const seen = new Map(); const resources = []; const duplicateEvidence = [];
    const recordHashes = [];
    try {
      for await (const record of parser.enumerate()) {
        if (seen.has(record.indexKey)) { duplicates++; const first = seen.get(record.indexKey); duplicateEvidence.push({ firstOrdinal: first.sourceOrdinal, duplicateOrdinal: record.sourceOrdinal, firstOffset: first.recordOffset, duplicateOffset: record.recordOffset, firstHash: first.sourceRecordHash, duplicateHash: record.sourceRecordHash }); } else seen.set(record.indexKey, { sourceOrdinal: record.sourceOrdinal, recordOffset: record.recordOffset, sourceRecordHash: record.sourceRecordHash });
        maxRecordBytes = Math.max(maxRecordBytes, record.byteLength);
        if (kind === 'mdd') resources.push(record.indexKey);
        const key = parser.keys[record.sourceOrdinal];
        if (parser.dictionary.recordInfoList.some(b => b.unpackAccumulatorOffset > key.recordStartOffset && b.unpackAccumulatorOffset < key.recordEndOffset)) crossBlockRecords++;
        recordHashes.push(record.sourceRecordHash);
        count++;
      }
    } finally { parser.close(); }
    const after = await fingerprint(values[kind]);
    if (JSON.stringify(before) !== JSON.stringify(after)) throw new Error('SOURCE_CHANGED');
    result.sources[kind] = { ...before, sourceTotal: count, duplicates, duplicateEvidence, crossBlockRecords, maxRecordBytes, decodedRecordHashesSha256: sha256(recordHashes.join('\n')), ...(kind === 'mdd' ? { resources } : {}) };
  }
  result.sourceHash = sha256(JSON.stringify(['readict-col-source-1', result.sources.mdx.sha256, result.sources.mdd?.sha256 ?? null]));
  result.durationMs = Math.round(performance.now() - started); result.peakRssBytes = process.resourceUsage().maxRSS * 1024;
  return result;
}
export async function main(args = process.argv.slice(2)) {
try {
  const { values, positionals } = parseArgs({ args, options: { 'evaluation-manifest':{type:'string'},mappings:{type:'string'},experiment: { type: 'string' }, mdx: { type: 'string' }, mdd: { type: 'string' }, out: { type: 'string' }, bundle: { type: 'string' }, 'words-file': { type: 'string' }, diagnostic: { type: 'string' }, 'dataset-version': { type: 'string' }, 'allow-local-mvp': { type: 'boolean' } }, allowPositionals: true, strict: true });
  const command=positionals[0];
  if(command==='trace'&&['e01-e02-e03-scope-r1','e01-e02-e03-scope-r1-partial'].includes(values.experiment))throw Error('USAGE: R1 scope evaluation requires diagnose, audit-mappings and coverage');
  if (values.experiment !== undefined && (!['diagnose','trace'].includes(command) || !['e01','e02','e01-e02','e03','e01-e02-e03','e01-e02-e03-scope','e01-e02-e03-scope-r1','e01-e02-e03-scope-r1-partial'].includes(values.experiment))) throw new Error('USAGE: experiment is diagnostic only');
  if (positionals.length!==1 || !['inspect','diagnose','convert','validate','trace','audit-mappings','coverage'].includes(command) || (command==='coverage'?!values['evaluation-manifest']||!values.diagnostic||!values.mappings:command==='validate' ? !values.bundle : command==='audit-mappings' ? !values.diagnostic : !values.mdx) || (['diagnose','convert','trace','audit-mappings','coverage'].includes(command) && !values.out) || (command==='trace' && !values['words-file'])) throw new Error('USAGE: inspect | diagnose | convert | validate | trace | audit-mappings | coverage');
  const result = command==='coverage'?await coverage(values):command==='audit-mappings' ? await auditMappings(values) : command==='trace' ? await trace(values) : command==='inspect' ? await inspect(values) : command==='diagnose' ? await diagnose(values) : command==='convert' ? await convert(values) : await validate(values);
  console.log(JSON.stringify(result, null, 2));
  if (positionals[0] === 'diagnose') process.exitCode = 3;
} catch (error) { const quality=/QUALITY|BUDGET|LOCAL_MVP_OPT_IN_REQUIRED/u.test(error.message); console.error(JSON.stringify({ code: quality ? 'QUALITY_REJECTED' : error.message.startsWith('USAGE:') ? 'INPUT_INVALID' : 'CONVERSION_FAILED', message: error.message })); process.exitCode = quality ? 3 : error.code?.startsWith('ERR_PARSE_ARGS') ? 2 : error instanceof TypeError ? 5 : 2; }

}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) await main();
