import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { registerHooks } from 'node:module';
// Node rendering checks markup; real styles and interactions run in the browser acceptance.
registerHooks({ load(url, context, nextLoad) {
  return url.endsWith('.css') ? { format: 'module', source: '', shortCircuit: true } : nextLoad(url, context);
} });
const { DictionaryCard } = await import('./DictionaryCard');
import type { LookupResult, LookupRegion } from './model';
import type { TextSelection } from '../reader/engine/selection';

const source = { artifactId: 'a0000000-0000-4000-8000-000000000001', artifactHash: 'a'.repeat(64), pipelineVersion: 'epub-safe-v1', spineHref: 'chapter.xhtml', blockId: 'b1', sentenceStart: 0, sentenceEnd: 9, contextKind: 'sentence' as const, sentence: 'Men read.', surface: 'Men', wordStart: 0, wordEnd: 3, wordRangeCfi: 'epubcfi(/6/2)', sentenceRangeCfi: 'epubcfi(/6/2)', quote: { exact: 'Men read.', prefix: '', suffix: '' } };
const selection: TextSelection = { source, contextKind: 'sentence', rects: [], rect: { left: 1, top: 1, right: 9, bottom: 9, width: 8, height: 8 } };
const region: LookupRegion = { entryId: 'entry', headword: 'man', lemma: 'man', lemmaKey: 'man', sourceOrdinal: 0, sectionOrder: 0, componentOrder: 0, regionOrder: 0, priority: 30, matchKind: 'NAVIGATION', identityConfirmed: false, favoritable: false, matchEvidence: [], phonetics: [{ ipa: 'UNKNOWN', accent: 'unknown' }, { ipa: 'GB', accent: 'en-GB' }], senses: Array.from({ length: 4 }, (_, i) => ({ senseId: `s${i}`, pos: i ? 'noun' : 'unknown', rawPos: null, zh: `原义${i}`, labels: [], providerOrder: i })), pronunciations: null, raw: {} };
function render(resultKind: LookupResult['resultKind'], lookupId: string | null = null, phase: 'ready' | 'error' = 'ready') {
  const data: LookupResult = { status: resultKind === 'TRUSTED' ? 'FOUND' : 'NOT_FOUND', resultKind, lookupId, expiresAt: null, dataset: null, queryKey: 'men', resolvedLemmaKey: null, entry: null, regions: resultKind === 'NONE' ? [] : [{ ...region, identityConfirmed: resultKind === 'TRUSTED', favoritable: resultKind === 'TRUSTED', matchKind: resultKind === 'TRUSTED' ? 'EXACT' : 'NAVIGATION' }], source, pronunciations: null, audioError: null, favoriteState: null };
  return renderToStaticMarkup(createElement(DictionaryCard, { bookId: 'book', selection, state: { phase, data }, activeRegion: 0, playback: { audioId: null, status: 'idle' }, onRegion() {}, onRetry() {}, onPlay() {}, onClose() {} }));
}
test('reference card browses meanings and related audio without any favorite component', () => {
  const html = render('REFERENCE_ONLY');
  assert.ok(html.includes('牛津高阶') && html.includes('<h2>Men</h2>') && html.includes('相关词条：man'));
  assert.ok(!html.includes('favorite-button-area') && !html.includes('未收录'));
  assert.equal((html.match(/class="dictionary-sense-group"/g) ?? []).length, 3);
  assert.ok(html.includes('更多释义（1）') && html.includes('GB'));
});
test('trusted card without receipt never enters source-only mode', () => {
  assert.ok(!render('TRUSTED').includes('favorite-button-area'));
  assert.ok(!render('TRUSTED', null, 'error').includes('favorite-button-area'));
  assert.ok(render('TRUSTED', 'receipt').includes('favorite-button-area'));
  assert.ok(render('NONE').includes('favorite-button-area'));
});
test('AI explanation is offered on a dictionary miss, including when related entries exist', () => {
  assert.match(render('NONE'), /AI 解释这个词/);
  assert.match(render('REFERENCE_ONLY'), /AI 解释这个词/);
  assert.doesNotMatch(render('TRUSTED', 'receipt'), /AI 解释这个词/);
  assert.doesNotMatch(render('NONE', null, 'error'), /AI 解释这个词/);
});
