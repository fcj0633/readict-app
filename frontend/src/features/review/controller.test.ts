import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ApiError } from '../../lib/api';
import { decodeExercise, type Command, type CommandResult, type Confirmation } from './api';
import { ReviewController } from './controller';

const exerciseId = 'a0000000-0000-4000-8000-000000000001';
const groupId = 'a0000000-0000-4000-8000-000000000002';
const taskId = 'a0000000-0000-4000-8000-000000000003';
const eventId = 'a0000000-0000-4000-8000-000000000004';
const favoriteId = 'a0000000-0000-4000-8000-000000000005';
const requestId = 'a0000000-0000-4000-8000-000000000006';

const draft = { operation: 'SUBMIT' as const, target: exerciseId, groupId,
  body: { slotRevision: '9007199254740993', attemptRevision: '1', answerRevision: '2' } };
const original: Confirmation = { requestId, operation: 'SUBMIT', result: 'APPLIED', userVersion: '17',
  confirmedAt: '2026-01-02T12:00:00.000Z', groupId, exerciseId, eventId, taskId, groupSeq: '1',
  formalResult: 'PASS', taskCompleted: false };
const success = { confirmation: original, replayed: false, current: null, currentUnavailable: true };

function memory() {
  const values = new Map<string, string>();
  return { getItem: (key: string) => values.get(key) ?? null, setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => { values.delete(key); } };
}

test('missing receipt preserves the exact request across reload; confirmation and saved marker are independent', async () => {
  const storage = memory();
  const sent: Command[] = [];
  const api = {
    async lookup() { return { status: 'NOT_FOUND_YET' as const, confirmation: null }; },
    async write(command: Command) {
      sent.push(command);
      if (sent.length === 1) throw new DOMException('cancelled', 'AbortError');
      return success;
    },
  };
  const owner = new ReviewController('owner', storage, api, () => requestId);
  const signal = new AbortController().signal;
  await assert.rejects(owner.execute('INITIAL', draft, signal), { name: 'AbortError' });
  const reload = new ReviewController('owner', storage, api);
  assert.equal(new ReviewController('different-user', storage, api).pending('INITIAL'), null);
  assert.equal((await reload.recover('INITIAL', false, signal)).state, 'unknown');
  assert.equal((await reload.execute('INITIAL', draft, signal)).state, 'unknown');
  assert.equal(sent.length, 1);
  assert.deepEqual(await reload.recover('INITIAL', true, signal),
    { state: 'confirmed', original, current: null });
  assert.deepEqual(sent[0], sent[1]);
  assert.equal(reload.pending('INITIAL'), null);
  assert.equal(reload.savedGroup('INITIAL'), groupId);
  assert.equal(new ReviewController('owner', storage, api).savedGroup('INITIAL'), groupId);
  assert.equal(reload.firstAudio(exerciseId), true);
  assert.equal(new ReviewController('owner', storage, api).firstAudio(exerciseId), false);
});

test('a confirmed receipt avoids resending the submit; a failed publish retains the prior saved group', async () => {
  let receipt: Confirmation | null = null;
  const api = {
    async lookup() { return { status: 'CONFIRMED' as const, confirmation: receipt }; },
    async write(command: Command): Promise<CommandResult> {
      if (command.operation === 'SUBMIT') receipt = original;
      throw new ApiError(503, 'REVIEW_PREPARATION_UNAVAILABLE', 'offline');
    },
  };
  const controller = new ReviewController('owner', memory(), api, () => requestId);
  const signal = new AbortController().signal;
  await assert.rejects(controller.execute('DUE', draft, signal));
  assert.equal((await controller.recover('DUE', true, signal)).state, 'confirmed');
  await assert.rejects(controller.execute('DUE', { operation: 'PUBLISH', groupId, target: groupId,
    body: { slotRevision: '4' } }, signal));
  assert.equal(controller.pending('DUE')?.operation, 'PUBLISH');
  assert.equal(controller.savedGroup('DUE'), groupId);
});

test('question decoder keeps opaque options and fences answer-bearing or malformed server payloads', () => {
  const prompt = { state: 'UNANSWERED', exerciseId, taskId, groupId, favoriteId, phase: 'N1',
    questionType: 'CHOICE', slotRevision: '9007199254740993', attemptRevision: '1', answerRevision: '0',
    headword: 'test', ipa: null, options: [exerciseId, taskId, groupId, eventId].map(id => ({ id, text: '词义' })), context: null };
  assert.deepEqual(decodeExercise(prompt), prompt);
  assert.throws(() => decodeExercise({ ...prompt, slotRevision: Number(prompt.slotRevision) }));
  assert.throws(() => decodeExercise({ ...prompt, correctOptionId: exerciseId }));
  assert.throws(() => decodeExercise({ ...prompt, options: [prompt.options[0], ...prompt.options.slice(0, 3)] }));
});

test('scoped start keeps the entire canonical selection across scan, reload and retry', async () => {
  const storage = memory();
  const sent: Command[] = [];
  const keys = ['a'.repeat(64), 'b'.repeat(64)].join(',');
  const api = {
    async lookup() { return { status: 'NOT_FOUND_YET' as const, confirmation: null }; },
    async write(command: Command): Promise<CommandResult> {
      sent.push(command);
      return { confirmation: null, result: 'SCAN_MORE', nextAction: 'CONTINUE_SCAN', scanToken: groupId };
    },
  };
  const first = new ReviewController('scope', storage, api, () => requestId);
  const signal = new AbortController().signal;
  await first.execute('INITIAL', { operation: 'START', target: null, groupId: null,
    body: { kind: 'INITIAL', expectedUserVersion: '1', sourceKeys: keys, replaceGroupId: groupId } }, signal);
  const reloaded = new ReviewController('scope', storage, api);
  assert.equal(reloaded.pending('DUE'), null);
  await reloaded.recover('INITIAL', true, signal);
  assert.deepEqual(sent[1], { ...sent[0], scanToken: groupId });
  assert.equal(sent[1].body.sourceKeys, keys);
  assert.equal(sent[1].body.replaceGroupId, groupId);
});
