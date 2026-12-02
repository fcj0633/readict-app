import test from 'node:test';
import assert from 'node:assert/strict';
import { readWords, structure, failureStages } from '../src/trace.mjs';
import { resolveReference } from '../src/references.mjs';
import { extract } from '../src/extract.mjs';
import { sha256 } from '../src/parser-adapter.mjs';
import { trace } from '../src/trace.mjs';
import { makeMdx } from './mdx-fixture.mjs';
import { mkdtemp, writeFile, readFile, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';

test('bounded strict UTF8 words retain duplicates and apostrophes', () => {
  assert.deepEqual(readWords(Buffer.from("read\ncan't\nread\n\n")), ['read',"can't",'read']);
  for (const bytes of [Buffer.from([255]),Buffer.from('\ufeffread'),Buffer.from('a'.repeat(129)),Buffer.from(' read'),Buffer.from('x\n'.repeat(1001)),Buffer.alloc(131073)]) assert.throws(()=>readWords(bytes));
});
test('DOM diagnostic retains offsets, direct p only, and excludes executable/example subtrees', () => {
  const html='<div class="wt-container">😀<div class="collinsMajorTrans"><p><span title="pos">N</span>An invented item. 自建内容</p><div><p>nested</p></div></div><script>never()</script><div class="exampleLists"><p>excluded</p></div></div>';
  const s=structure(html);assert.equal(s.roots,1);assert.equal(s.paragraphs.length,1);
  const p=s.paragraphs[0];assert.equal(html.slice(p.sourceRange.startOffset,p.sourceRange.startOffset+3),'<p>');assert.equal(p.sourceRange.unit,'UTF16_CODE_UNIT');assert.ok(!p.value.includes('never'));
});
test('trace describes r4 atomic rejection without changing its output',()=>{
  const raw='<div class="wt-container"><h4><span class="title">sample</span></h4><div class="collinsMajorTrans"><p><span title="p">N</span>UnseparatedEnglish中文</p></div></div>';
  const source={sourceOrdinal:0,indexKey:'sample',rawDecodedText:raw,sourceRecordHash:sha256(raw)};
  const before=extract(source);structure(raw);const after=extract(source);assert.deepEqual(after,before);assert.equal(after.outcome,'FAIL');assert.equal(after.regions.length,0);
  assert.ok(failureStages(after,null,{entryIds:[]},true).includes('BOUNDARY_REJECTED'));
});
test('all duplicate reference branches, cycles and traversal limits remain visible',()=>{
  const index=new Map([['a',[{sourceOrdinal:1,available:true},{sourceOrdinal:2,available:false}]],['loop',[{redirects:['loop']}]]]);
  assert.deepEqual(resolveReference('a',index).map(r=>r.status),['TARGET_PRESENT','TARGET_QUARANTINED']);assert.equal(resolveReference('loop',index)[0].status,'CYCLE');
  for(let i=0;i<10;i++)index.set('x'+i,[{redirects:['x'+(i+1)]}]);assert.equal(resolveReference('x0',index)[0].status,'HOP_LIMIT');assert.equal(resolveReference('absent',index)[0].status,'DANGLING');
});
test('real parser trace retains duplicate physical records, discovers embedded head and refuses overwrite',async()=>{
  const dir=await mkdtemp(join(tmpdir(),'readict-trace-'));
  try {
    const html='<div class="wt-container"><h4><span class="title">root</span></h4><div class="collinsMajorTrans"><p><span title="p">N</span>自建主释义</p><p>child <span title="p">ADV</span>自建子释义</p></div></div>';
    const mdx=join(dir,'fixture.mdx'),words=join(dir,'words.txt'),out=join(dir,'trace');
    await writeFile(mdx,makeMdx([{key:'root',text:html},{key:'root',text:html}]));await writeFile(words,'root\nchild\nmissing\nroot\n');
    const result=await trace({mdx,'words-file':words,out});assert.equal(result.sourceTotal,2);
    const summaries=JSON.parse(await readFile(join(out,'trace-summary.json'),'utf8'));assert.deepEqual(summaries[0].sourceOrdinals,[0,1]);assert.deepEqual(summaries[1].sourceOrdinals,[0,1]);assert.ok(summaries[2].stages.includes('RAW_ABSENT'));assert.equal(summaries[0].bundle.status,'NOT_CHECKED');
    await assert.rejects(readFile(join(out,'.partial')));await assert.rejects(trace({mdx,'words-file':words,out}));
  }finally{await rm(dir,{recursive:true});}
});
