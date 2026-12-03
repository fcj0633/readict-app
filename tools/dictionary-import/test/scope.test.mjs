import test from 'node:test';import assert from 'node:assert/strict';
import {senseRole,appendedNavigation,listedFeatures,supportsSense} from '../src/scope-identity.mjs';
import {calculateFormsScope,validateScope} from '../src/forms-scope.mjs';
import {extract} from '../src/extract.mjs';
const experiment='e01-e02-e03-scope',range={startOffset:10,endOffset:30,unit:'UTF16_CODE_UNIT'};
const s=(pos,rawPos,order=0)=>({contentRole:'INDEPENDENT',pos,rawPos,providerOrder:order,sourceRange:range,labels:[],lexicalText:'A fixture is a thing. 释义'});
for(let i=0;i<10;i++){
 test('source-grounded independent definition '+i,()=>assert.equal(senseRole({body:`A token${i} is a thing. 释义`,zh:'释义',pos:'noun',rawPos:'N-COUNT',boundary:'COL',headword:'token'}).contentRole,'INDEPENDENT'));
 test('no absent-boundary default '+i,()=>assert.equal(senseRole({body:'text',zh:'释义',pos:'unknown',headword:'text'}).contentRole,'UNRESOLVED'));
 test('relation-only assertion '+i,()=>assert.equal(senseRole({body:'past tense of act. 过去式',zh:'过去式',pos:'unknown',boundary:'COL',headword:'acted'}).contentRole,'RELATION_ONLY'));
 test('subject contraction is evidence, not independent '+i,()=>assert.equal(senseRole({body:"Ab's is the usual spoken form of absolute. 缩约",zh:'缩约',pos:'unknown',boundary:'COL',headword:"ab's"}).contentRole,'RELATION_ONLY'));
 test('bilingual expansion needs a real boundary '+i,()=>{const body=['Argentina','Boron','Canada','Denmark','Egypt','France','Germany','Helium','Iceland','Japan'][i]+' 释义';assert.equal(senseRole({body,zh:'释义',pos:'unknown',boundary:'COL'}).contentRole,'INDEPENDENT');assert.equal(senseRole({body,zh:'释义',pos:'unknown'}).contentRole,'UNRESOLVED');});
 test('grammatical usage definition versus compound relationship '+i,()=>{assert.equal(senseRole({body:`You use token${i} to describe the past tense of a reported action. 释义`,zh:'释义',pos:'adverb',rawPos:'ADV',boundary:'COL',headword:'token'}).contentRole,'INDEPENDENT');assert.equal(senseRole({body:'Token is used to form the comparative of compound adjectives. 关系说明',zh:'关系说明',pos:'unknown',boundary:'COL',headword:'token'}).contentRole,'RELATION_ONLY');});
 test('appended navigation requires definition '+i,()=>{const r={root:false,kind:'SEE',conflict:false};assert.equal(appendedNavigation(r,{contentRole:'INDEPENDENT'},'A token is a thing. 释义'),true);assert.equal(appendedNavigation(r,{contentRole:'RELATION_ONLY'},'past tense of act. 过去式'),false);assert.equal(appendedNavigation({...r,root:true},{contentRole:'INDEPENDENT'},'A token is a thing. 释义'),false);});
 test('listed form classification does not license wrong POS '+i,()=>{assert.deepEqual(listedFeatures('tokens','token'),['PLURAL','THIRD_PERSON']);assert.equal(supportsSense(s('noun','N-UNCOUNT'),'PLURAL','tokens'),false);assert.equal(supportsSense(s('noun','N-COUNT'),'PLURAL','tokens'),true);assert.equal(supportsSense(s('noun','N-COUNT'),'THIRD_PERSON','tokens'),false);});
 test('only imperative/continuous never past '+i,()=>{for(const raw of ['only imper','only cont'])assert.equal(supportsSense({...s('verb','V'),labels:[{raw}]},'PAST_TENSE','acted'),false);assert.equal(supportsSense({...s('verb','V'),labels:[{raw:'no cont'}]},'PRESENT_PARTICIPLE','acting'),false);});
 test('comparison requires gradability or actual scoped attestation '+i,()=>{assert.equal(supportsSense(s('adjective','ADJ'),'COMPARATIVE','finer'),false);assert.equal(supportsSense(s('adjective','ADJ-UNGRADED'),'COMPARATIVE','finer'),false);assert.equal(supportsSense(s('adjective','ADJ-GRADED'),'COMPARATIVE','finer'),true);assert.equal(supportsSense({...s('adjective','ADJ'),lexicalText:'a finer measure 释义'},'COMPARATIVE','finer'),true);});
}
test('mixed noun and verb receive separate source-scoped claims',()=>{
 const e={entryId:'s1:r0:c0',entryKey:'s1:r0:c0',sourceOrdinal:1,sourceRecordHash:'a'.repeat(64),sectionOrder:0,componentOrder:0,headword:'token',senses:[s('noun','N-COUNT'),s('verb','V-T',1),s('unknown','PHRASE',2)],notes:[{kind:'EXPLICIT_FORM_TABLE',region:0,raw:'(tokening, tokened, tokens)',sourceRange:range}],references:[]};
 const r=calculateFormsScope({entries:[e],disposition:[{sourceOrdinal:1,indexKey:'token',outcome:'ENTRY'}],refs:[]});const f=r.forms.find(f=>f.surfaceKey==='tokens');assert.deepEqual(f.scope,{kind:'SENSE_SET',senseKeys:['p0','p1']});assert.equal(f.claims.length,2);assert.deepEqual(f.claims.flatMap(c=>c.grammaticalFeatures).sort(),['PLURAL','THIRD_PERSON']);assert.throws(()=>validateScope({...f,scope:{kind:'ENTRY_ALL',senseKeys:['p0','p1']}},e),/ALL_SCOPE/);
 for(const mutate of [x=>x.scope.kind='UNKNOWN',x=>x.scope.senseKeys=[],x=>x.scope.senseKeys.push('p0'),x=>x.scope.senseKeys.push('p99'),x=>x.scope.senseKeys.reverse(),x=>x.claims=[],x=>x.claims[0].senseKeys=[],x=>x.claims[0].evidenceIds=[],x=>x.evidence.forEach(v=>v.targetEntryKey='other'),x=>x.evidence.forEach(v=>v.sourceRange=null),x=>x.entryId='other',x=>x.claims[0].evidenceIds.push('missing')]){const invalid=structuredClone(f);mutate(invalid);assert.throws(()=>validateScope(invalid,e));}
});
test('appended navigation participates before fixed point; required references remain required',()=>{
 const source={sourceOrdinal:1,indexKey:'fixture',sourceRecordHash:'a'.repeat(64),rawDecodedText:'<div class="wt-container"><h4><span class="title">fixture</span></h4><div class="collinsMajorTrans"><p><span class="additional" title="noun">N</span>A fixture is a thing. 事物 →see <a href="entry://other phrase">other phrase</a></p></div></div>'};
 const r=extract(source,{experiment});assert.equal(r.outcome,'ENTRY');assert.equal(r.references[0].scope,'APPENDED_NAVIGATION');assert.equal(r.references[0].required,false);
 const no=extract({...source,rawDecodedText:source.rawDecodedText.replace('A fixture is a thing. 事物 ','')},{experiment});assert.equal(no.references[0].required,true);
});

test('unsupported alias spelling cannot gain a scope through target declaration',()=>{
 const e={entryId:'s1:r0:c0',entryKey:'s1:r0:c0',sourceOrdinal:1,sourceRecordHash:'a'.repeat(64),sectionOrder:0,componentOrder:0,headword:'token',senses:[s('noun','N-COUNT')],notes:[{kind:'VARIANT_INTRO',region:0,candidates:[{surface:'two words'}],sourceRange:range}],references:[]};
 const r=calculateFormsScope({entries:[e],disposition:[{sourceOrdinal:2,indexKey:'two words',sourceRecordHash:'b'.repeat(64),outcome:'ALIAS'}],refs:[{sourceOrdinal:2,root:true,kind:'MDX_LINK',relationText:'',targets:[{target:'token'}],sourceRange:range}]});assert.equal(r.forms.length,0);assert.equal(r.ledger[0].outcome,'PENDING');
});
