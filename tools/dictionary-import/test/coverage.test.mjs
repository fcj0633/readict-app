import test from 'node:test';import assert from 'node:assert/strict';
import {tokenizeBlock,freezeFrequent,queryProjection,validateProjectionScope,validateEvaluationManifest} from '../src/coverage.mjs';
import {wordAt} from '../../../frontend/src/features/reader/engine/selection.ts';
for(const body of ["don't re-read. 'word' --",'one,two;three','😀Hello—world café','a\nb','mother-in-law',"‘can't’",'123 456','—中文—','foo--bar',"'---'"]){
 test('coverage uses actual reader spans '+body,()=>{for(const w of tokenizeBlock(body)){assert.deepEqual({start:w.start,end:w.end,surface:w.surface},wordAt(body,w.start));assert.equal(body.slice(w.start,w.end),w.surface);}});
}
test('frequency tie is frozen UTF8 order and counts retained',()=>assert.deepEqual(freezeFrequent(new Map([['b',4],['a',4],['c',3]]),2),[{key:'a',occurrences:4},{key:'b',occurrences:4}]));
test('evaluation mode names cannot escape output or overwrite current projection',()=>{const m={schemaVersion:'readict-coverage-evaluation-1',sampleSize:2000,evaluationCatalog:'catalog.json',evaluationCatalogSha256:'a'.repeat(64),corpora:[1,2,3].map(i=>({corpusId:'book-'+i,sourceSha256:'b'.repeat(64)}))};validateEvaluationManifest(m);for(const name of ['../outside','dev1','a/b',''])assert.throws(()=>validateEvaluationManifest({...m,baselines:[{name,diagnostic:'d',mappings:'m'}]}),/COVERAGE_MODE_INVALID/);assert.throws(()=>validateEvaluationManifest({...m,corpora:[m.corpora[0],m.corpora[0],m.corpora[1]]}),/COVERAGE_CORPUS_INVALID/);});
test('unknown, empty, foreign and relation-only scopes cannot become coverage',()=>{const e={senses:[{providerOrder:0,contentRole:'INDEPENDENT'},{providerOrder:1,contentRole:'RELATION_ONLY'}]};validateProjectionScope({scope:{kind:'ENTRY_ALL',senseKeys:['p0']}},e);for(const scope of [undefined,{kind:'UNKNOWN',senseKeys:['p0']},{kind:'SENSE_SET',senseKeys:[]},{kind:'SENSE_SET',senseKeys:['p0','p0']},{kind:'SENSE_SET',senseKeys:['p99']},{kind:'SENSE_SET',senseKeys:['p1']}])assert.throws(()=>validateProjectionScope({scope},e),/COVERAGE_SCOPE_INVALID/);});
test('mapping scope cannot expose whole entry; exact and mapped senses deduplicate',()=>{
 const entries=new Map([['e',{lemmaKey:'act',senses:[{providerOrder:0,contentRole:'INDEPENDENT'},{providerOrder:1,contentRole:'INDEPENDENT'},{providerOrder:2,contentRole:'RELATION_ONLY'}]}]]),mapped=new Map([['acted',[{targetComponentKey:'e',scope:{senseKeys:['p0']}}]]]);
 const r=queryProjection('acted',new Map(),mapped,entries,true);assert.deepEqual(r.candidates[0].senseKeys,['p0']);
 const exact=queryProjection('acted',new Map([['acted',['e']]]),mapped,entries,true);assert.deepEqual(exact.candidates[0].senseKeys,['p0','p1']);
 const relation=queryProjection('acted',new Map(),new Map([['acted',[{targetComponentKey:'e',scope:{senseKeys:['p2']}}]]]),entries,true);assert.equal(relation.independentHit,false);assert.equal(relation.relationDisplayAvailable,true);
});
