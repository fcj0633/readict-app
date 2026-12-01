import test from 'node:test';
import assert from 'node:assert/strict';
import { decodeTranslation, retryMode, wireTranslation, sourceText } from './model';
import { retryAfterSeconds } from '../../lib/http';
const response = { translationId: null, sourceText: 'quiet harbor', text: '宁静的港湾', provider: 'qwen', model: 'qwen-mt-flash', sourceLang: 'en', targetLang: 'zh-CN', translatedAt: '2026-11-30T10:00:00Z', cacheHit: false };
test('favorite translation wire sends only source IDs and fixed languages', () => {
  const target = { kind: 'FAVORITE_EXAMPLE' as const, favoriteSource: { favoriteId: 'favorite', exampleId: 'example' }, expectedText: 'Private original.' };
  assert.equal(sourceText(target), 'Private original.');
  assert.deepEqual(wireTranslation(target), { kind: 'FAVORITE_EXAMPLE', favoriteSource: target.favoriteSource, sourceLang: 'en', targetLang: 'zh-CN' });
  assert.ok(!JSON.stringify(wireTranslation(target)).includes('Private'));
  assert.equal(retryMode('FAVORITE_EXAMPLE_ALREADY_TRANSLATED'), 'none');
  assert.equal(retryMode('FAVORITE_EXAMPLE_NOT_FOUND'), 'none');
});
test('translation decoder requires exact source and complete fixed provider contract', () => {
  assert.equal(decodeTranslation(response, 'quiet harbor').text, '宁静的港湾');
  for (const patch of [{ sourceText: 'other' }, { text: '' }, { model: 'other' }, { translationId: 'bad' }, { translatedAt: 'bad' }]) assert.throws(() => decodeTranslation({ ...response, ...patch }, 'quiet harbor'));
});
test('unknown delivery reuses key until explicit confirmation and retry-after is bounded', () => {
  assert.equal(retryMode('NETWORK_ERROR'), 'same'); assert.equal(retryMode('TRANSLATION_TIMEOUT'), 'same');
  assert.equal(retryMode('TRANSLATION_RESULT_UNKNOWN'), 'confirm'); assert.equal(retryMode('TRANSLATION_INVALID_RESPONSE'), 'new');
  assert.equal(retryAfterSeconds('60'), 60); for (const value of ['-1', 'Infinity', '99999999', 'tomorrow']) assert.equal(retryAfterSeconds(value), undefined);
});
