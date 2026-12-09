import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ApiError } from '../../lib/api';
import { decodeLookup } from './model';

const source = {
  artifactId: 'a0000000-0000-4000-8000-000000000001',
  artifactHash: 'a'.repeat(64), pipelineVersion: 'epub-safe-v1',
  spineHref: 'OEBPS/Text/ch1.xhtml', blockId: 'b-1',
  sentenceStart: 0, sentenceEnd: 19, contextKind: 'sentence',
  sentence: 'The children are running.', surface: 'children',
  wordStart: 4, wordEnd: 12,
  wordRangeCfi: 'epubcfi(/6/2!/4/2/1:4)', sentenceRangeCfi: 'epubcfi(/6/2!/4/2/1:0)',
  quote: { exact: 'The children are running.', prefix: '', suffix: '' },
};

const region = {
  entryId: 'e0000000-0000-4000-8000-000000000001', headword: 'children', lemma: 'children', lemmaKey: 'children',
  phonetics: [{ ipa: '/ˈtʃɪldrən/', accent: 'unknown' }],
  senses: [{ senseId: 'b0000000-0000-4000-8000-000000000001', pos: 'noun', zh: '孩子们', labels: [], providerOrder: 0 }],
  matchKind: 'EXACT', identityConfirmed: true, favoritable: true, priority: 0, regionOrder: 0,
  pronunciations: null,
};

test('decodes a FOUND lookup and its canonical source', () => {
  const value = decodeLookup({
    lookupId: 'c0000000-0000-4000-8000-000000000001', expiresAt: '2026-11-25T00:00:00Z',
    status: 'FOUND', resultKind: 'TRUSTED', queryKey: 'children',
    dataset: { datasetId: 'd0000000-0000-4000-8000-000000000001', datasetVersion: 'v1', normalizationVersion: 'lexical-normalize-v1', provider: 'local-oald10', policyVersion: 'unverified' },
    resolvedLemmaKey: 'children', entry: region, regions: [region], source,
    pronunciations: { status: 'available', word: 'children', source: 'local-sound', audioDatasetId: null, audioDatasetVersion: null, items: [] },
    audioError: null, favoriteState: null,
  });
  assert.equal(value.status, 'FOUND');
  assert.equal(value.entry?.senses[0]?.zh, '孩子们');
  assert.equal(value.source.wordStart, 4);
});

test('decodes NOT_FOUND without inventing an entry', () => {
  const value = decodeLookup({
    status: 'NOT_FOUND', resultKind: 'NONE', queryKey: 'zzzz', dataset: null, entry: null, regions: [], source,
    pronunciations: null, audioError: null, favoriteState: null,
  });
  assert.equal(value.entry, null);
  assert.deepEqual(value.regions, []);
});

test('rejects unknown status and malformed source', () => {
  assert.throws(() => decodeLookup({ status: 'MAYBE', source, regions: [] }), ApiError);
  assert.throws(() => decodeLookup({ status: 'FOUND', source: { ...source, artifactId: 'bad' }, regions: [region], entry: region }), ApiError);
});

test('reference results never acquire identity and contradictory flags are rejected', () => {
  const reference = { status: 'NOT_FOUND', resultKind: 'REFERENCE_ONLY', source,
    dataset: { datasetId: 'd0000000-0000-4000-8000-000000000001', datasetVersion: 'v1', normalizationVersion: 'lexical-normalize-v1', provider: 'local-oald10', policyVersion: 'p' },
    entry: null, regions: [{ ...region, matchKind: 'NAVIGATION', priority: 30, identityConfirmed: false, favoritable: false }] };
  assert.equal(decodeLookup(reference).resultKind, 'REFERENCE_ONLY');
  for (const patch of [{ lookupId: 'c0000000-0000-4000-8000-000000000001' },
    { regions: [{ ...region, matchKind: 'NAVIGATION' }] }, { resultKind: undefined }])
    assert.throws(() => decodeLookup({ ...reference, ...patch }), ApiError);
});

test('trusted results without receipt stay read-only and optional fields do not hide Chinese', () => {
  const value = { status: 'FOUND', resultKind: 'TRUSTED', source, resolvedLemmaKey: 'children',
    dataset: { datasetId: 'd0000000-0000-4000-8000-000000000001', datasetVersion: 'v1', normalizationVersion: 'lexical-normalize-v1', provider: 'local-oald10', policyVersion: 'p' },
    entry: null, regions: [{ ...region, phonetics: 'unusable optional data', senses: [{ ...region.senses[0], rawPos: null, labels: null }] }] };
  const decoded = decodeLookup(value);
  assert.equal(decoded.lookupId, null); assert.equal(decoded.regions[0]!.senses[0]!.zh, '孩子们');
  for (const changes of [{ identityConfirmed: undefined }, { identityConfirmed: 'true' }, { favoritable: false }, { priority: 30 }, { regionOrder: 1 }])
    assert.throws(() => decodeLookup({ ...value, regions: [{ ...value.regions[0], ...changes }] }), ApiError);
});
