import test from 'node:test';
import assert from 'node:assert/strict';
import { passageSegments } from './blocks';
const blocks = [{ text: 'First line.', globalStart: 0 }, { text: 'Second 😀 line.', globalStart: 11 }];
test('passage respects directional block edges and canonical LF', () => {
  assert.deepEqual(passageSegments(blocks, ['a', 'b'], 6, 17), { segments: [{ blockId: 'a', start: 6, end: 11 }, { blockId: 'b', start: 0, end: 6 }], text: 'line.\nSecond' });
  assert.deepEqual(passageSegments(blocks, ['a', 'b'], 11, 17)?.segments, [{ blockId: 'b', start: 0, end: 6 }]);
  assert.deepEqual(passageSegments(blocks, ['a', 'b'], 0, 11)?.segments, [{ blockId: 'a', start: 0, end: 11 }]);
});
test('passage rejects empty unsupported and excessive selection', () => {
  assert.equal(passageSegments(blocks, ['a', 'b'], 0, 0), null);
  assert.equal(passageSegments([{ text: 'a'.repeat(1001), globalStart: 0 }], ['a'], 0, 1001), null);
  assert.equal(passageSegments([{ text: '!!', globalStart: 0 }], ['a'], 0, 2), null);
});
