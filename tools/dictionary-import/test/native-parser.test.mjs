import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, writeFile, readFile, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { makeMdx } from './mdx-fixture.mjs';
import { ParserAdapter } from '../src/parser-adapter.mjs';

test('actual 6.0.6 parses self-authored duplicate keys and a UTF-8 record spanning blocks', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'readict-mdx-'));
  try {
    const path = join(dir, 'synthetic.mdx'); await writeFile(path, makeMdx([{ key: 'z', text: '甲' }, { key: 'same', text: '乙丙' }, { key: 'same', text: '丁' }], 4));
    const parser = new ParserAdapter(path); const found = [];
    try { for await (const r of parser.enumerate()) found.push([r.sourceOrdinal, r.indexKey, r.rawDecodedText]); } finally { parser.close(); }
    assert.deepEqual(found, [[0, 'z', '甲'], [1, 'same', '乙丙'], [2, 'same', '丁']]);
  } finally { await rm(dir, { recursive: true }); }
});
