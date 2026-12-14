import {test} from 'node:test';import assert from 'node:assert/strict';
import {findContinue,appendPage,progressPercent,coverPath,coverTone} from './shelf-model';import type {Book} from './model';
const b=(id:string,status:Book['status']='READY',progressRatio:number|null=null):Book=>({id,status,progressRatio,title:id,author:null,coverUrl:null,lastReadAt:'2026-11-28',createdAt:'2026-11-28'});
test('continue skips unread imports and nonready books and scans the next page for progress zero',async()=>{const calls:unknown[]=[];const candidate=await findContinue(async cursor=>{calls.push(cursor);return cursor?{items:[b('read','READY',0)],nextCursor:null}:{items:[b('import','IMPORTING'),b('unread')],nextCursor:'next'};},new AbortController().signal);assert.equal(candidate?.id,'read');assert.deepEqual(calls,[null,'next']);});
test('continue falls back only after scanning all pages and stops cyclic cursors',async()=>{assert.equal((await findContinue(async()=>({items:[b('unread')],nextCursor:null}),new AbortController().signal))?.id,'unread');await assert.rejects(findContinue(async()=>({items:[b('unread')],nextCursor:'loop'}),new AbortController().signal));});
test('pagination preserves order, deduplicates and refuses no-progress; covers stay same origin',()=>{assert.deepEqual(appendPage([b('a')],{items:[b('a'),b('b')],nextCursor:null},'old').map(x=>x.id),['a','b']);assert.throws(()=>appendPage([b('a')],{items:[b('a')],nextCursor:'next'},'old'));for(const n of [NaN,Infinity,-1,2,null])assert.equal(progressPercent(n),null);assert.equal(progressPercent(0),0);assert.equal(coverPath({...b('a'),coverUrl:'https://evil.test/cover'}),null);assert.equal(coverPath({...b('a'),coverUrl:'/api/v1/books/a/cover'}),'/api/v1/books/a/cover');});

test('default bindings are stable across refreshes and vary even for adjacent IDs', () => {
  const ids = Array.from({ length: 5 }, (_, i) => '00000000-0000-4000-a200-00000000000' + i);
  const tones = ids.map(coverTone);
  assert.equal(new Set(tones).size, ids.length);
  assert.deepEqual(ids.reverse().map(coverTone), tones.reverse());
});
