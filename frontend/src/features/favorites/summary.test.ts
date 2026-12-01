import test from 'node:test';
import assert from 'node:assert/strict';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { FavoriteMeaningSummary } from './FavoriteMeaningSummary';
test('favorite summary preserves first two native meanings and does not split their punctuation', () => {
  const groups = ['甲，乙；丙', '第二义。', '第三义不应显示'].map((zh, i) => ({ senseId: `${i}`, pos: 'noun', rawPos: 'N-VAR', zh }));
  const html = renderToStaticMarkup(createElement(FavoriteMeaningSummary, { groups }));
  assert.ok(html.includes('甲，乙；丙') && html.includes('第二义。'));
  assert.ok(!html.includes('第三义') && !html.includes('[C/U]'));
  assert.equal((html.match(/<i>n\.<\/i>/g) ?? []).length, 2);
  assert.ok(renderToStaticMarkup(createElement(FavoriteMeaningSummary, { groups: [] })).includes('暂无释义'));
});
