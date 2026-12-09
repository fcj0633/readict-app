import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ProgressSaver, type ProgressApi } from './model';
import type { ReadingAnchor, ReadingProgress } from '../engine/types';

const anchor = (cfi: string): ReadingAnchor => ({
  artifactId: 'a0000000-0000-4000-8000-000000000001',
  artifactHash: 'a'.repeat(64), pipelineVersion: 'epub-safe-v1',
  spineHref: 'OEBPS/Text/ch1.xhtml', cfi, blockId: 'b-1', blockOffset: 0,
  quote: { exact: 'abc', prefix: '', suffix: '' },
});

const progress = (version: number, cfi: string): ReadingProgress => ({
  bookId: 'b0000000-0000-4000-8000-000000000001', anchor: anchor(cfi),
  progressRatio: 0.1, version, updatedAt: '2026-11-23T00:00:00Z',
});

function memoryStorage(): Storage {
  const map = new Map<string, string>();
  return {
    get length() { return map.size; },
    clear: () => map.clear(),
    getItem: (key: string) => map.get(key) ?? null,
    key: (index: number) => Array.from(map.keys())[index] ?? null,
    removeItem: (key: string) => { map.delete(key); },
    setItem: (key: string, value: string) => { map.set(key, value); },
  };
}

test('initializes from the server and saves with expectedVersion 0', async () => {
  Object.defineProperty(globalThis, 'localStorage', { value: memoryStorage(), configurable: true });
  const saved: { expectedVersion: number; requestId: string }[] = [];
  const api: ProgressApi = {
    load: async () => ({ progress: null }),
    save: async (_bookId, body) => { saved.push(body); return progress(1, body.anchor.cfi); },
  };
  const states: string[] = [];
  const saver = new ProgressSaver('b0000000-0000-4000-8000-000000000001',
    'a0000000-0000-4000-8000-000000000001', 'u1', state => states.push(state.status), api);
  saver.initialize(null);
  saver.update(anchor('epubcfi(/6/2!/4/2/1:0)'));
  await saver.flush();
  assert.equal(saved.length, 1);
  assert.equal(saved[0]!.expectedVersion, 0);
  assert.equal(saver.currentVersion, 1);
  assert.ok(states.includes('saved'));
  saver.dispose();
});

test('stops automatic saving on conflict and can resume from the server version', async () => {
  Object.defineProperty(globalThis, 'localStorage', { value: memoryStorage(), configurable: true });
  const versions: number[] = [];
  const api: ProgressApi = {
    load: async () => ({ progress: progress(3, 'server') }),
    save: async (_bookId, body) => {
      versions.push(body.expectedVersion);
      if (body.expectedVersion === 3) {
        const error = new Error('conflict') as Error & { currentVersion: number; serverProgress: ReadingProgress | null };
        error.currentVersion = 7; error.serverProgress = progress(7, 'server-7');
        throw error;
      }
      return progress(8, body.anchor.cfi);
    },
  };
  const saver = new ProgressSaver('b0000000-0000-4000-8000-000000000001',
    'a0000000-0000-4000-8000-000000000001', 'u1', () => {}, api);
  saver.initialize(progress(3, 'server'));
  saver.update(anchor('local'));
  await saver.flush();
  assert.equal(saver.state.status, 'conflict');
  assert.equal(saver.state.conflict?.currentVersion, 7);
  await saver.resolveKeepLocal();
  assert.deepEqual(versions, [3, 7]);
  assert.equal(saver.state.status, 'saved');
  saver.dispose();
});

test('keeps a local pending anchor when the network fails', async () => {
  Object.defineProperty(globalThis, 'localStorage', { value: memoryStorage(), configurable: true });
  const api: ProgressApi = {
    load: async () => ({ progress: null }),
    save: async () => { throw new Error('offline'); },
  };
  const saver = new ProgressSaver('b0000000-0000-4000-8000-000000000001',
    'a0000000-0000-4000-8000-000000000001', 'u1', () => {}, api);
  saver.initialize(null);
  saver.update(anchor('epubcfi(/6/2!/4/2/1:0)'));
  await saver.flush();
  assert.equal(saver.state.status, 'unsynced');
  assert.ok(globalThis.localStorage.getItem('readict:progress:v1:u1:b0000000-0000-4000-8000-000000000001:a0000000-0000-4000-8000-000000000001'));
  saver.dispose();
});

const bookId = 'b0000000-0000-4000-8000-000000000001';
const artifactId = 'a0000000-0000-4000-8000-000000000001';
const storageKey = `readict:progress:v1:u1:${bookId}:${artifactId}`;
function deferred<T>() { let resolve!: (value: T) => void; const promise = new Promise<T>(r => { resolve = r; }); return { promise, resolve }; }

test('navigation flush joins an old save and drains the newest page without moving displayed anchor backwards', async () => {
  Object.defineProperty(globalThis, 'localStorage', { value: memoryStorage(), configurable: true });
  const first = deferred<ReadingProgress>(), second = deferred<ReadingProgress>();
  const requests: { expectedVersion: number; requestId: string; anchor: ReadingAnchor }[] = [];
  const saver = new ProgressSaver(bookId, artifactId, 'u1', () => {}, {
    load: async () => ({ progress: null }), save: async (_id, request) => {
      requests.push(request); return requests.length === 1 ? first.promise : second.promise;
    },
  });
  saver.initialize(null); saver.update(anchor('page-1')); const initial = saver.flush();
  const oldId = requests[0]!.requestId;
  saver.update(anchor('page-2')); saver.update(anchor('page-3'));
  let left = false; const leaving = saver.flush().then(() => { left = true; });
  first.resolve(progress(1, 'page-1')); await new Promise(resolve => setTimeout(resolve, 0));
  assert.equal(left, false); assert.equal(saver.currentAnchor?.cfi, 'page-3');
  assert.equal(requests[0]!.anchor.cfi, 'page-1'); assert.equal(requests[0]!.requestId, oldId);
  assert.equal(requests[1]!.anchor.cfi, 'page-3'); assert.equal(requests[1]!.expectedVersion, 1);
  assert.notEqual(requests[1]!.requestId, oldId); assert.ok(globalThis.localStorage.getItem(storageKey));
  second.resolve(progress(2, 'page-3')); await Promise.all([initial, leaving]);
  assert.equal(saver.state.status, 'saved'); assert.equal(saver.currentAnchor?.cfi, 'page-3');
  assert.equal(globalThis.localStorage.getItem(storageKey), null); saver.dispose();
});

test('unmount during an older save preserves the newest page for reopening', async () => {
  Object.defineProperty(globalThis, 'localStorage', { value: memoryStorage(), configurable: true });
  const request = deferred<ReadingProgress>(); let sentId = '';
  const saver = new ProgressSaver(bookId, artifactId, 'u1', () => {}, {
    load: async () => ({ progress: null }), save: async (_id, body) => { sentId = body.requestId; return request.promise; },
  });
  saver.initialize(null); saver.update(anchor('page-1')); const saving = saver.flush(); saver.update(anchor('page-4')); saver.dispose();
  request.resolve(progress(1, 'page-1')); await saving;
  const local = JSON.parse(globalThis.localStorage.getItem(storageKey)!);
  assert.equal(local.latest.cfi, 'page-4'); assert.equal(local.version, 0); assert.equal(local.pending.requestId, sentId);
  const resumed: string[] = [];
  const next = new ProgressSaver(bookId, artifactId, 'u1', () => {}, { load: async () => ({ progress: null }),
    save: async (_id, body) => { resumed.push(body.anchor.cfi); if (resumed.length === 1) { assert.equal(body.requestId, sentId); return progress(1, body.anchor.cfi); } assert.notEqual(body.requestId, sentId); return progress(2, body.anchor.cfi); } });
  next.initialize(progress(1, 'page-1')); assert.equal(next.currentAnchor?.cfi, 'page-4'); await next.flush();
  assert.deepEqual(resumed, ['page-1', 'page-4']); next.dispose();
});

test('offline retries reuse request identity before saving newer positions', async () => {
  Object.defineProperty(globalThis, 'localStorage', { value: memoryStorage(), configurable: true });
  const calls: { anchor: ReadingAnchor; requestId: string }[] = [];
  const api: ProgressApi = { load: async () => ({ progress: null }), save: async (_id, body) => {
    calls.push(body); if (calls.length === 1) throw Error('offline'); return progress(calls.length - 1, body.anchor.cfi);
  } };
  const saver = new ProgressSaver(bookId, artifactId, 'u1', () => {}, api); saver.initialize(null);
  saver.update(anchor('page-1')); await saver.flush(); saver.update(anchor('page-5')); await saver.flush();
  assert.equal(calls[0]!.requestId, calls[1]!.requestId); assert.equal(calls[1]!.anchor.cfi, 'page-1');
  assert.equal(calls[2]!.anchor.cfi, 'page-5'); assert.equal(saver.state.dirty, false); saver.dispose();
});

test('newer server position requires explicit conflict resolution for an unsent local position', () => {
  Object.defineProperty(globalThis, 'localStorage', { value: memoryStorage(), configurable: true });
  const saver = new ProgressSaver(bookId, artifactId, 'u1', () => {}); saver.initialize(progress(2, 'old')); saver.update(anchor('local')); saver.dispose();
  const next = new ProgressSaver(bookId, artifactId, 'u1', () => {}); next.initialize(progress(3, 'remote'));
  assert.equal(next.state.status, 'conflict'); assert.equal(next.currentAnchor?.cfi, 'local');
  next.resolveServer(); assert.equal(next.currentAnchor?.cfi, 'remote'); assert.equal(globalThis.localStorage.getItem(storageKey), null); next.dispose();
});

test('an unmounted save cannot erase recovery data belonging to a reopened reader', async () => {
  Object.defineProperty(globalThis, 'localStorage', { value: memoryStorage(), configurable: true });
  const reply = deferred<ReadingProgress>();
  const old = new ProgressSaver(bookId, artifactId, 'u1', () => {}, {
    load: async () => ({ progress: null }), save: async () => reply.promise,
  });
  old.initialize(null); old.update(anchor('old')); const pending = old.flush(); old.dispose();
  const next = new ProgressSaver(bookId, artifactId, 'u1', () => {}); next.initialize(null); next.update(anchor('newest'));
  reply.resolve(progress(1, 'old')); await pending;
  assert.equal(JSON.parse(globalThis.localStorage.getItem(storageKey)!).latest.cfi, 'newest'); next.dispose();
});
