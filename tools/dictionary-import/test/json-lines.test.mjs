import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,writeFile,rm} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {strictJson,rows} from '../src/json-lines.mjs';
test('shared audio JSON rejects duplicate keys and invalid Unicode',()=>{
 for(const raw of ['{"a":1,"a":2}','{"x":{"a":0,"\\u0061":1}}']) assert.throws(()=>strictJson(raw),/DUPLICATE_JSON_KEY/);
 assert.throws(()=>strictJson('"'+String.fromCharCode(92)+'ud800"'),/UNPAIRED_SURROGATE/);
 assert.deepEqual(strictJson('{"a":[true,null,"x"]}'),{a:[true,null,'x']});
});
test('shared JSONL preserves rows and rejects UTF-8, boundaries and budgets',async()=>{
 const dir=await mkdtemp(join(tmpdir(),'readict-json-'));const file=join(dir,'rows.jsonl');
 const read=async()=>{const result=[];for await(const row of rows(file))result.push(row);return result;};
 try{
  await writeFile(file,'{"a":1}\n{"a":2}\n');assert.deepEqual(await read(),[{a:1},{a:2}]);
  for(const value of ['{}','{}\r\n','\n',Buffer.from([0xff,10]),'"'+'x'.repeat(512*1024)+'"\n']){await writeFile(file,value);await assert.rejects(read);}
 }finally{await rm(dir,{recursive:true});}
});
