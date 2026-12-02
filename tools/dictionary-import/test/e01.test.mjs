import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, writeFile, readFile, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { extract } from '../src/extract.mjs';
import { diagnose } from '../src/diagnose.mjs';
import { trace } from '../src/trace.mjs';
import { calculateForms } from '../src/forms.mjs';
import { makeMdx } from './mdx-fixture.mjs';
const cli=fileURLToPath(new URL('../src/cli.mjs',import.meta.url));
const major=p=>`<div class="collinsMajorTrans"><p>${p}</p></div>`;
const html=(body,head='sample',pattern='')=>`<div class="wt-container"><h4><span class="title">${head}</span>${pattern}</h4>${body}</div>`;
const definition=major('<span title="自建词性">N-COUNT</span>自建释义');
const link=(target='missing',display=target)=>`<a href="entry://${target}">${display}</a>`;
const run=(raw,experiment='e01')=>extract({sourceOrdinal:1,indexKey:'sample',rawDecodedText:raw},{experiment});

for(const phrase of ['to sample something','a sample case','with sample items','sample as a unit','an early sample','the last sample','sample and repeat','a sample in time','to <b>sample</b> again','sample <em>with</em> care']) {
  test('E01 proves standalone DOM navigation: '+phrase,()=>{
    const r=run(html(definition+major(`${phrase} →see ${link()}`)));
    assert.equal(r.outcome,'ENTRY');assert.equal(r.regions[0].senses.length,1);
    assert.equal(r.references[0].scope,'PHRASE_NAVIGATION');assert.equal(r.references[0].required,false);
    assert.equal(r.references[0].scopeEvidence.ownerHasSenses,true);
  });
}
const negatives=[
  `sample →see ${link()}`,
  `another word →see ${link()}`,
  `<span title="pos">N</span> to sample again →see ${link()}`,
  `to sample again 中文 →see ${link()}`,
  `to sample again →see ${link('one','other')}`,
  `to sample again →see ${link()} trailing text`,
  `to sample again →see ${link()} ${link('other')}`,
  `to sample again →mystery ${link()}`,
  `to sample again →see missing`,
  `to sample again →see <img src="https://invalid.example/x">${link()}`,
  `<span class="additional">note</span> to sample again →see ${link()}`,
  `sampled once →see ${link()}`,
  `to sample again →see <a href="entry://missing"><span title="pos">missing</span></a>`,
  `to sample again →see <a href="entry://missing">missing<script>ignored()</script></a>`,
  `another name for sample →see ${link()}`,
  `same as sample →see ${link()}`,
  `plural of sample →see ${link()}`,
  `Sample is another type →see ${link()}`,
  `the sample means another type →see ${link()}`
];
for(const [i,body] of negatives.entries())test('E01 negative structure '+i,()=>{
  const r=run(html(definition+major(body)));
  assert.ok(r.references.every(ref=>ref.scope!=='PHRASE_NAVIGATION'));
  assert.ok(r.references.every(ref=>ref.required));
});
test('only explicitly listed source form can anchor a phrase',()=>{
  const r=run(html(definition+major(`sampled once →see ${link()}`),'sample','<span class="pattern">(sampled, samples)</span>'));
  assert.equal(r.references[0].scope,'PHRASE_NAVIGATION');assert.equal(r.references[0].scopeEvidence.navigation.matchedForm,'sampled');
});
test('a nested paragraph is not a direct navigation unit',()=>{
  const r=run(html(definition+`<div class="collinsMajorTrans"><div><p>to sample again →see ${link()}</p></div></div>`));
  assert.equal(r.references[0].required,true);
});
test('owner cannot borrow another component definition; navigation-only source cannot become alias',()=>{
  assert.equal(run(html(major(`to sample again →see ${link()}`))).outcome,'FAIL');
  const r=run(html(major(`child <span title="pos">ADV</span>自建子释义`)+major(`to sample again →see ${link()}`)));
  assert.equal(r.outcome,'FAIL');assert.equal(r.references[0].required,true);
});
test('same-head independent definition does not become a self redirect',()=>{
  const r=run(html(definition+major(`to sample again →see ${link('sample')}`)));
  assert.equal(r.outcome,'ENTRY');assert.equal(r.references[0].root,false);assert.equal(r.references[0].required,false);
});
test('pure root see and raw MDX redirect remain required',()=>{
  for(const raw of [html(major(`→see ${link()}`)),'@@@LINK=missing']) {
    const r=run(raw);assert.equal(r.outcome,'ALIAS');assert.ok(r.references.every(x=>x.scope==='ROOT_REDIRECT'&&x.required));
  }
});
test('unproven SEE is UNKNOWN and required rather than pretending semantic necessity was established',()=>{
  const r=run(html(definition+major(`sample →see ${link()}`)));
  assert.equal(r.references[0].scope,'UNKNOWN');assert.equal(r.references[0].required,true);
});
test('default r4 output is independent from an interleaved experimental call',()=>{
  const raw=html(definition+major(`to sample again →see ${link()}`));
  const source={sourceOrdinal:1,indexKey:'sample',rawDecodedText:raw};const before=extract(source);run(raw);assert.deepEqual(extract(source),before);
  assert.equal(before.references[0].scope,undefined);
});
test('strict graph and trace preserve required failed branches, cycles, aliases and limits',async()=>{
  const dir=await mkdtemp(join(tmpdir(),'readict-e01-'));
  try{
    const mdx=join(dir,'input.mdx'),out=join(dir,'diag'),words=join(dir,'words.txt');
    const records=[{key:'sample',text:html(definition+major(`to sample again →see ${link()}`))},
      {key:'alias',text:'@@@LINK=sample'},{key:'lost',text:'@@@LINK=absent'},{key:'loop',text:'@@@LINK=loop'},
      {key:'cycleA',text:'@@@LINK=cycleB'},{key:'cycleB',text:'@@@LINK=cycleA'},
      {key:'mixed',text:html(definition,'mixed')},{key:'mixed',text:'unrecognized'},
      {key:'required',text:html(major(`→see ${link('mixed')}`),'required')}];
    for(let i=0;i<9;i++)records.push({key:'hop'+i,text:'@@@LINK='+(i===8?'sample':'hop'+(i+1))});
    await writeFile(mdx,makeMdx(records));await writeFile(words,'sample\nalias\nrequired\n');
    await diagnose({mdx,out,experiment:'e01'});
    const ds=(await readFile(join(out,'dispositions.jsonl'),'utf8')).trim().split('\n').map(JSON.parse);
    const by=new Map(ds.map(d=>[d.indexKey,d]));
    assert.equal(by.get('sample').outcome,'ENTRY');assert.equal(by.get('alias').outcome,'ALIAS');
    for(const word of ['lost','loop','cycleA','cycleB','required','hop0'])assert.equal(by.get(word).outcome,'FAIL',word);
    assert.equal(by.get('hop1').outcome,'ALIAS');
    await trace({mdx,'words-file':words,diagnostic:out,out:join(dir,'trace'),experiment:'e01'});
    assert.equal(JSON.parse(await readFile(join(dir,'trace/complete.json'),'utf8')).releaseEligible,false);
    const local=JSON.parse(await readFile(join(dir,'trace/sources/0.json'),'utf8'));
    assert.equal(local.local.references[0].required,false);
    assert.equal(local.local.references[0].resolutions[0].results[0].status,'DANGLING');
    assert.equal(local.local.references[0].diagnosticRole,'NAVIGATION_ONLY_WARNING');
    const summary=JSON.parse(await readFile(join(dir,'trace/trace-summary.json'),'utf8'));
    assert.ok(!summary[0].stages.includes('REFERENCE_BLOCKED'));
  }finally{await rm(dir,{recursive:true});}
});
test('mapping audit is strict and never turns navigation into an alias',()=>{
  const entries=[{entryId:'s0:r0:c0',sourceOrdinal:0,headword:'sample',componentOrder:0,notes:[]}];
  const result=calculateForms({entries,disposition:[{sourceOrdinal:1,indexKey:'alias',outcome:'ALIAS'}],refs:[{sourceOrdinal:1,root:true,targets:[{target:'missing'}],kind:'REDIRECT',ruleId:'TEST',region:0}],audit:true});
  assert.equal(result.forms.length,0);assert.equal(result.rejected.length,1);
});
test('audit exposes cross-lemma root SEE identity risk without changing r4 mapping behavior',()=>{
  const args={entries:[{entryId:'s0:r0:c0',sourceOrdinal:0,headword:'target',componentOrder:0,notes:[]}],disposition:[{sourceOrdinal:1,indexKey:'compound-word',outcome:'ALIAS'}],refs:[{sourceOrdinal:1,root:true,kind:'SEE',targets:[{target:'target'}],ruleId:'TEST',region:0}]};
  const formal=calculateForms(args),audit=calculateForms({...args,audit:true});
  assert.deepEqual(audit.forms,formal.forms);assert.equal(audit.identityWarnings[0].reason,'ROOT_SEE_IS_NOT_LEMMA_EQUIVALENCE_PROOF');assert.equal(formal.identityWarnings.length,0);
});
test('formal commands reject experiment and unknown experimental names',()=>{
  for(const args of [['convert','--experiment','e01'],['validate','--experiment','e01'],['diagnose','--experiment','e03']]) {
    const r=spawnSync(process.execPath,[cli,...args],{encoding:'utf8'});assert.equal(r.status,2);assert.equal(r.stdout,'');
  }
});
