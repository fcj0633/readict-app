import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { SenseGroups } from './SenseGroups';
import type { LookupRegion } from './model';
import { candidateGroups, decodeSenseGroups, displayPos, groupSenses } from './sense-groups';

function region(entryId: string, sourceOrdinal: number, sectionOrder: number, senses: { id: string; zh: string; raw?: string }[]): LookupRegion {
  return {
    matchKind: 'EXACT', identityConfirmed: true, favoritable: true, priority: 0, regionOrder: 0, matchEvidence: null,
    entryId, headword: 'accept', lemma: 'accept', lemmaKey: 'accept', sourceOrdinal, sectionOrder, componentOrder: 0,
    phonetics: [], pronunciations: null, raw: {},
    senses: senses.map((sense, providerOrder) => ({
      senseId: sense.id, pos: 'verb', rawPos: sense.raw ?? null, zh: sense.zh, labels: [], providerOrder,
    })),
  };
}

test('uses all independent records and preserves native sense groups', () => {
  const regions = [
    region('a', 503, 0, [{ id: 'a1', zh: '接受;领受', raw: 'V-T' }, { id: 'a2', zh: '承认;认可', raw: 'V-T' }]),
    region('b', 510, 0, [{ id: 'b1', zh: '接受;领受', raw: 'V-T' }, { id: 'b2', zh: '承认;认可', raw: 'V-T' }]),
  ];
  assert.deepEqual(candidateGroups(regions).map(candidate => candidate.label), ['accept']);
  assert.deepEqual(groupSenses(regions, 0).map(group => group.senseId), ['a1', 'a2', 'b1', 'b2']);
});

test('collects all regions in response order', () => {
  const regions = [
    region('a0', 10, 0, [{ id: 'a1', zh: 'adj', raw: 'ADJ' }]),
    region('a1', 10, 1, [{ id: 'a2', zh: 'noun', raw: 'N-SING' }]),
    region('b0', 20, 0, [{ id: 'b1', zh: 'other', raw: 'V-T' }]),
  ];
  assert.deepEqual(groupSenses(regions, 0).map(group => group.senseId), ['a1', 'a2', 'b1']);
});

test('decodes backend groups and keeps nullable rawPos', () => {
  assert.deepEqual(decodeSenseGroups([{ senseId: 's', pos: 'verb', rawPos: null, zh: '做' }]),
    [{ senseId: 's', pos: 'verb', rawPos: null, zh: '做' }]);
  assert.throws(() => decodeSenseGroups([{ zh: 'missing' }]));
});

test('canonical POS takes precedence over raw grammatical labels', () => {
  assert.equal(displayPos('adverb', 'ADV'), 'adv.');
  assert.equal(displayPos('verb', 'V-T'), 'v.'); assert.equal(displayPos('verb', 'V-I'), 'v.');
  for (const code of ['N-COUNT', 'N-UNCOUNT', 'N-VAR', 'N-SING', 'N-PLURAL', 'N-PROPER']) assert.equal(displayPos('noun', code), 'n.');
  for (const code of ['PRON-SING', 'PRON-INDEF', 'PRON-PLURAL']) assert.equal(displayPos('pronoun', code), 'pron.');
  for (const code of ['V-RECIP', 'V-LINK', 'V-ERG']) assert.equal(displayPos('verb', code), 'v.');
  assert.equal(displayPos('verb', 'V-T/V-I'), 'v.');
  assert.equal(displayPos('noun', null), 'n.');
});

test('unknown provider labels fall back only to a recognized canonical POS', () => {
  assert.equal(displayPos('verb', 'CUSTOM-POS'), 'v.');
  assert.equal(displayPos('unknown', 'CUSTOM-POS'), '');
  assert.equal(displayPos('unknown', null), '');
  assert.equal(displayPos('NOT-A-POS', ''), '');
});

test('visual groups preserve order and every definition displays its own known POS', () => {
  const groups = ['PRON-SING', 'PRON-INDEF', null, 'PRON-SING'].map((rawPos, index) => ({
    senseId: `s${index}`, pos: rawPos ? 'pronoun' : 'unknown', rawPos, zh: `原义${index}（说明）`,
  }));
  const html = renderToStaticMarkup(createElement(SenseGroups, { groups }));
  assert.equal((html.match(/class="dictionary-pos-group"/g) ?? []).length, 3);
  assert.equal((html.match(/class="dictionary-sense-group"/g) ?? []).length, 4);
  assert.equal((html.match(/class="dictionary-pos">pron\./g) ?? []).length, 3);
  assert.equal((html.match(/class="dictionary-sense dictionary-definition"/g) ?? []).length, 4);
  assert.match(html, /class="dictionary-pos"><\/span>/);
  for (const group of groups) assert.ok(html.includes(group.zh));
  assert.ok(!html.includes('—') && !html.includes('PRON-'));
  assert.ok(!html.includes('dictionary-sense-number'));
  assert.ok(html.indexOf(groups[0]!.zh) < html.indexOf(groups[1]!.zh));
  assert.ok(html.indexOf(groups[1]!.zh) < html.indexOf(groups[2]!.zh));
  assert.ok(html.indexOf(groups[2]!.zh) < html.indexOf(groups[3]!.zh));
  const originalNumber = renderToStaticMarkup(createElement(SenseGroups, { groups: [{ ...groups[0]!, zh: '1. 原始词典文字' }] }));
  assert.ok(originalNumber.includes('1. 原始词典文字'));
});

test('deduplicates IDs only, preserves hint order and keeps lemmas separate', () => {
  const first = region('a', 20, 9, [{ id: 'x', zh: '相同' }, { id: 'y', zh: '相同' }]);
  first.senses[0]!.providerOrder = 9;
  const second = region('b', 1, 0, [{ id: 'x', zh: '重复' }, { id: 'z', zh: '保留' }]);
  const other = { ...second, lemmaKey: 'other' };
  assert.deepEqual(groupSenses([first, second, other], 0).map(s => s.senseId), ['x', 'y', 'z']);
  assert.equal(groupSenses([first, second], 0)[0]!.region, first);
  assert.equal(displayPos('unknown', 'PRON-SING'), '');
});
