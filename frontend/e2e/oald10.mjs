// Opt-in real application acceptance, launched by Oald10ApplicationIT.
// All paths, credentials and local ports arrive in an ignored runtime file.
import { readFile, writeFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import assert from 'node:assert/strict';
const config = JSON.parse(await readFile(process.argv[2], 'utf8'));
const { chromium, request } = await import(pathToFileURL(config.playwright).href);
const { createServer } = await import('vite');
const server = await createServer({ root: new URL('..', import.meta.url).pathname.replace(/^\/(\w:)/, '$1'),
  server: { host: '127.0.0.1', port: 15173, strictPort: true,
    proxy: { '/api': `http://127.0.0.1:${config.port}` } } });
await server.listen();
const base = 'http://127.0.0.1:15173';
const api = await request.newContext({ baseURL: base });
const checks = [], queries = [], responses = [], translations = [], mediaRequests = [];
let browser;
const check = (name, value = true) => { assert.ok(value, name); checks.push(name); console.log(name); };
async function csrf(client = api) { return (await client.get('/api/v1/auth/csrf')).json(); }
async function post(path, data, client = api, extra = {}) {
  const token = await csrf(client);
  return client.post('/api/v1' + path, { data, headers: { [token.headerName]: token.token, ...extra } });
}
async function jsonPost(path, data, extra = {}) {
  const r = await post(path, data, api, extra); assert.equal(r.status(), 200, `${path}: ${await r.text()}`); return r.json();
}
try {
  check('real login', (await post('/auth/login', { identifierType: 'email', identifier: config.emails[0], password: config.password })).status() === 200);
  let token = await csrf();
  const upload = await api.post('/api/v1/books/imports', { multipart: { file: { name: 'oald-it.epub', mimeType: 'application/epub+zip', buffer: await readFile(config.epub) } }, headers: { [token.headerName]: token.token, 'Idempotency-Key': crypto.randomUUID() } });
  assert.ok([200, 202].includes(upload.status()), 'upload accepts new or reused ready self-authored input'); let task = await upload.json();
  for (let i = 0; i < 120 && task.state !== 'SUCCEEDED'; i++) { await new Promise(r => setTimeout(r, 500)); task = await (await api.get('/api/v1/books/imports/' + task.importId)).json(); if (task.state === 'FAILED') throw Error('EPUB import failed'); }
  check('self-authored EPUB uploaded through real API', task.state === 'SUCCEEDED');
  const bookId = task.bookId;
  const manifest = await (await api.get(`/api/v1/books/${bookId}/reader-manifest`)).json();
  const href = manifest.spine[0].href;
  const index = await (await api.get(manifest.textIndexUrl.replace('{spineHref}', encodeURIComponent(href)))).json();
  const text = await readFile(config.work + '/text.txt', 'utf8');
  const block = index.blocks.find(b => b.utf16Length === text.length); assert.ok(block);
  function source(word) {
    const start = text.search(new RegExp('(?<![A-Za-z])' + word + '(?![A-Za-z])')); assert.ok(start >= 0);
    const sentence = block.sentences.find(s => s.start <= start && s.end >= start + word.length); assert.ok(sentence);
    const body = text.slice(sentence.start, sentence.end);
    return { artifactId: manifest.artifactId, spineHref: href, blockId: block.blockId,
      sentenceStart: sentence.start, sentenceEnd: sentence.end, sentence: body, surface: word,
      wordStart: start - sentence.start, wordEnd: start + word.length - sentence.start,
      wordRangeCfi: 'epubcfi(/6/2!/4/2/1:0)', sentenceRangeCfi: 'epubcfi(/6/2!/4/2/1:0)',
      quote: { exact: body, prefix: text.slice(Math.max(0, sentence.start - 128), sentence.start), suffix: text.slice(sentence.end, sentence.end + 128) } };
  }
  const results = new Map();
  for (const word of ['book','write','see','leave','read','written','went','children','people','oxen','saw','left','lie','lying','okay','verandah','an',"can't",'men','geese','knives','run','runs','take','takes','better','obscure','reluctant','apprehension','wistful','zzzznonexistentword']) {
    const body = { bookId, source: source(word) }, value = await jsonPost('/dictionary/lookups', body);
    results.set(word, value); queries.push({ word, body });
    responses.push({ word, status: value.status, resultKind: value.resultKind, candidates: [...new Set(value.regions.map(r => r.lemmaKey))], entries: value.regions.length, senses: value.regions.reduce((n, r) => n + r.senses.length, 0), audioStatuses: [...new Set(value.regions.map(r => r.pronunciations?.status))], receipt: !!value.lookupId });
    if (value.resultKind === 'TRUSTED') check(`${word}: complete receipt`, !!value.lookupId);
    else check(`${word}: no identity receipt`, !value.lookupId);
  }
  for (const word of ['run','runs','take','takes','better']) {
    const value = results.get(word); let checked = 0;
    for (const region of value.regions) for (const sense of region.senses) {
      const r = await api.get(`/api/v1/favorites/state?lookupId=${value.lookupId}&senseId=${sense.senseId}`);
      assert.equal(r.status(), 200, `${word}: omitted receipt draft`); checked++;
    }
    check(`${word}: all ${checked} real HTTP drafts accessible`);
  }
  for (const word of ['okay', 'verandah']) check(`${word}: reference only`, results.get(word).resultKind === 'REFERENCE_ONLY');
  for (const word of ['men','geese','knives']) check(`${word}: native trusted morphology without navigation`, results.get(word).resultKind === 'TRUSTED' && results.get(word).regions.every(r => r.matchKind === 'INFLECTION' && r.identityConfirmed));
  const saw = results.get('saw'), sawRegion = saw.regions.find(r => r.lemmaKey === 'saw'), seeRegion = saw.regions.find(r => r.lemmaKey === 'see');
  assert.ok(sawRegion && seeRegion);
  const saved = await jsonPost('/favorites', { lookupId: saw.lookupId, senseId: sawRegion.senses[0].senseId, source: source('saw') }, { 'Idempotency-Key': crypto.randomUUID() });
  const seeState = await (await api.get(`/api/v1/favorites/state?lookupId=${saw.lookupId}&senseId=${seeRegion.senses[0].senseId}`)).json();
  check('see candidate never inherits saw favorite', seeState.state === 'NOT_FAVORITED');
  const sourceState = await post('/favorites/state-source', { bookId, source: source('saw') });
  check('source-only refuses ambiguous saw despite one saved lemma', sourceState.status() === 409);
  const nav = results.get('okay');
  check('navigation sense cannot use trusted receipt', (await post('/favorites', { lookupId: saw.lookupId, senseId: nav.regions[0].senses[0].senseId, source: source('saw') }, api, { 'Idempotency-Key': crypto.randomUUID() })).status() === 400);
  const run = results.get('run');
  const runSaved = await jsonPost('/favorites', { lookupId: run.lookupId, senseId: run.regions[0].senses[0].senseId, source: source('run') }, { 'Idempotency-Key': crypto.randomUUID() });
  const runAgain = await jsonPost('/favorites', { lookupId: results.get('runs').lookupId, senseId: results.get('runs').regions[0].senses[0].senseId, source: source('runs') }, { 'Idempotency-Key': crypto.randomUUID() });
  check('run/runs normalize to same favorite', runAgain.favoriteId === runSaved.favoriteId && !runAgain.createdWord);
  const runDetail = await (await api.get('/api/v1/favorites/' + runSaved.favoriteId)).json();
  const runCount = run.regions.filter(r => r.lemmaKey === 'run').reduce((n,r)=>n+r.senses.length,0);
  check('favorite detail retains every run sense', runDetail.favorite.groups.length === runCount);
  const runsSourceState = await jsonPost('/favorites/state-source', { bookId, source: source('runs') });
  check('source-only uses trusted run/runs morphology', runsSourceState.state === 'FAVORITED' && runsSourceState.favoriteId === runSaved.favoriteId);
  const write = results.get('write');
  const writeSaved = await jsonPost('/favorites', { lookupId: write.lookupId, senseId: write.regions[0].senses[0].senseId, source: source('write') }, { 'Idempotency-Key': crypto.randomUUID() });
  const written = results.get('written'), writtenWrite = written.regions.find(r => r.lemmaKey === 'write'); assert.ok(writtenWrite);
  const writtenState = await (await api.get(`/api/v1/favorites/state?lookupId=${written.lookupId}&senseId=${writtenWrite.senses[0].senseId}`)).json();
  check('written trusted write candidate recognizes saved write', writtenState.state === 'FAVORITED' && writtenState.favoriteId === writeSaved.favoriteId);
  const favoriteAudioResponse = await api.get('/api/v1/favorites/' + runSaved.favoriteId + '/pronunciations');
  const favoriteAudio = await favoriteAudioResponse.json();
  check('OALD favorite uses independent real audio dataset', favoriteAudioResponse.status() === 200
    && favoriteAudio.word === 'run' && favoriteAudio.audioDatasetId === run.regions[0].pronunciations.audioDatasetId);
  const list = await (await api.get('/api/v1/favorites?view=words&sort=recent')).json();
  check('favorite list keeps two senses', list.items.find(item => item.id === runSaved.favoriteId).groups.length === 2);
  check('duplicate save keeps first example only', runDetail.examples.length === 1);
  const other = await request.newContext({ baseURL: base });
  await post('/auth/login', { identifierType: 'email', identifier: config.emails[1], password: config.password }, other);
  check('other account cannot read favorite', (await other.get('/api/v1/favorites/' + saved.favoriteId)).status() === 404); await other.dispose();
  // Real external translation, with self-authored text only. Preserve failure honestly.
  const natural = 'The small boat reached the quiet harbor before sunset.';
  const naturalBlock = index.blocks.find(b => b.utf16Length === natural.length);
  const naturalSource = { ...source('book'), blockId: naturalBlock.blockId, sentenceStart: 0, sentenceEnd: natural.length, sentence: natural, surface: 'boat', wordStart: 10, wordEnd: 14, quote: { exact: natural, prefix: '', suffix: '' } };
  let translated;
  for (const [kind, data] of [['WORD_SENTENCE', { kind: 'WORD_SENTENCE', bookId, wordSource: naturalSource }], ['PASSAGE', { kind: 'PASSAGE', bookId, passageSource: { artifactId: manifest.artifactId, spineHref: href, segments: [{ blockId: naturalBlock.blockId, start: natural.indexOf('quiet harbor'), end: natural.indexOf('quiet harbor') + 12 }], text: 'quiet harbor' } }]]) {
    const r = await post('/translations', { ...data, sourceLang: 'en', targetLang: 'zh-CN' }, api, { 'Idempotency-Key': crypto.randomUUID() });
    const value = await r.json(); translations.push({ kind, status: r.status(), provider: value.provider, model: value.model, translationId: value.translationId, code: value.code });
    if (kind === 'WORD_SENTENCE' && r.ok()) translated = value;
  }
  if (translated) {
    const lookup = await jsonPost('/dictionary/lookups', { bookId, source: naturalSource });
    const boat = await jsonPost('/favorites', { lookupId: lookup.lookupId, senseId: lookup.regions[0].senses[0].senseId, source: naturalSource, translationId: translated.translationId }, { 'Idempotency-Key': crypto.randomUUID() });
    const detail = await (await api.get('/api/v1/favorites/' + boat.favoriteId)).json();
    check('first favorite example retains real translation snapshot', JSON.stringify(detail).includes(translated.text));
    const example = detail.examples[0];
    const r = await post('/translations', { kind: 'FAVORITE_EXAMPLE', favoriteSource: { favoriteId: boat.favoriteId, exampleId: example.id }, sourceLang: 'en', targetLang: 'zh-CN' }, api, { 'Idempotency-Key': crypto.randomUUID() });
    const value = await r.json(); check('saved translation snapshot cannot be overwritten', r.status() === 409 && value.code === 'FAVORITE_EXAMPLE_ALREADY_TRANSLATED');
    translations.push({ kind: 'FAVORITE_EXAMPLE_ALREADY_SAVED', status: r.status(), provider: value.provider, model: value.model, code: value.code });
  }
  browser = await chromium.launch({ channel: 'chrome', headless: true });
  const context = await browser.newContext({ storageState: await api.storageState(), viewport: { width: 1440, height: 900 } });
  await context.addInitScript(() => { window.__media = []; const Original = window.Audio; window.Audio = class extends Original { constructor(...args) { super(...args); for (const event of ['playing','timeupdate','ended','pause','error']) this.addEventListener(event, () => window.__media.push({ event, time: this.currentTime, src: this.currentSrc })); } }; });
  const page = await context.newPage(); page.setDefaultTimeout(12000); const errors = []; let sourceRequests = 0;
  page.on('response', r => { if (r.url().includes('/dictionary/audio/')) mediaRequests.push({ status: r.status(), path: new URL(r.url()).pathname }); });
  page.on('pageerror', e => errors.push(e.message)); page.on('request', r => { if (r.url().includes('/favorites/state-source')) sourceRequests++; });
  await page.goto(base + '/reader/' + bookId); await page.locator('.reader-canvas[data-phase="ready"]').waitFor({ timeout: 30000 }); await page.waitForTimeout(500);
  const frame = page.frames().find(f => f !== page.mainFrame());
  async function clickWord(word, paragraph = 0) {
    await page.keyboard.press('Escape');
    const point = await frame.locator('p').nth(paragraph).evaluate((p, word) => { const walk = document.createTreeWalker(p, NodeFilter.SHOW_TEXT); let node; while ((node = walk.nextNode())) { const at = node.textContent.indexOf(word); if (at >= 0) { const range = document.createRange(); range.setStart(node, at); range.setEnd(node, at + word.length); const r = range.getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; } } }, word);
    const box = await page.locator('iframe').boundingBox(); await page.mouse.click(box.x + point.x, box.y + point.y);
    await page.locator('.dictionary-card').waitFor(); await page.waitForTimeout(250);
  }
  await clickWord('run'); check('Oxford badge rendered', await page.getByText('牛津高阶', { exact: true }).count() === 1);
  const card = page.locator('.dictionary-card'), rect = await card.boundingBox();
  check('default three senses', await card.locator('.dictionary-sense-group').count() === 3);
  await page.getByRole('button', { name: /更多释义/ }).click();
  check('all run senses expandable', await card.locator('.dictionary-sense-group').count() === results.get('run').regions.filter(r => r.lemmaKey === 'run').reduce((n,r)=>n+r.senses.length,0));
  const expanded = await card.boundingBox(); check('expansion keeps anchor', rect.x === expanded.x && rect.y === expanded.y);
  await clickWord('saw'); await page.getByRole('button', { name: 'see', exact: true }).click();
  check('see heading selected', await card.locator('h2').innerText() === 'see');
  await page.getByRole('button', { name: '收藏 see', exact: true }).waitFor();
  check('see cannot cancel saw', !(await card.innerText()).includes('已收藏'));
  const beforeFailure = sourceRequests;
  await page.route('**/api/v1/favorites/state?**', route => route.abort());
  await page.getByRole('button', { name: 'saw', exact: true }).click();
  await page.getByRole('button', { name: '重试状态', exact: true }).waitFor();
  check('candidate state failure never falls back to source-only', sourceRequests === beforeFailure);
  await page.unroute('**/api/v1/favorites/state?**');
  await page.getByRole('button', { name: '重试状态', exact: true }).click();
  await page.getByRole('button', { name: '取消收藏 saw', exact: true }).waitFor();
  await page.getByRole('button', { name: 'see', exact: true }).click();
  await page.getByRole('button', { name: '收藏 see', exact: true }).click();
  await page.getByRole('button', { name: '取消收藏 see', exact: true }).waitFor();
  check('real browser saves selected see candidate');
  await page.getByRole('button', { name: '取消收藏 see', exact: true }).click();
  await page.getByRole('button', { name: '收藏 see', exact: true }).waitFor();
  const sawStillSaved = await (await api.get(`/api/v1/favorites/state?lookupId=${saw.lookupId}&senseId=${sawRegion.senses[0].senseId}`)).json();
  check('browser cancels see without cancelling saw', sawStillSaved.state === 'FAVORITED');
  const audioButton = card.locator('.dictionary-audio-button').first(); await audioButton.click();
  await page.waitForFunction(() => window.__media.some(e => e.event === 'ended' && e.time > 0), { timeout: 12000 });
  let media = await page.evaluate(() => window.__media); check('real recording progresses and ends', media.some(e => e.event === 'timeupdate' && e.time > 0));
  await audioButton.click();
  await page.waitForFunction(() => window.__media.filter(e => e.event === 'playing').length >= 2);
  await page.getByRole('button', { name: 'saw', exact: true }).click();
  await page.waitForTimeout(200); media = await page.evaluate(() => window.__media);
  check('candidate switch stops previous recording', media.some(e => e.event === 'pause'));
  check('browser fetched real media', mediaRequests.some(r => r.status === 200 || r.status === 206));
  const audioId = results.get('saw').regions.find(r => r.lemmaKey === 'see').pronunciations.items[0].audioId;
  const range = await api.get('/api/v1/dictionary/audio/' + audioId, { headers: { Range: 'bytes=0-31' } }); check('real recording Range', range.status() === 206 && (await range.body()).length === 32);
  await clickWord('left');
  await page.getByRole('button', { name: 'leave', exact: true }).click();
  check('left candidate switches to leave', await card.locator('h2').innerText() === 'leave');
  check('leave recording belongs to leave', await card.locator('.dictionary-audio-button').first().getAttribute('aria-label').then(label => label.startsWith('leave ')));
  await clickWord('lying');
  const lyingLemmas = [...new Set(results.get('lying').regions.map(r => r.lemmaKey))];
  check('lying exposes exactly the actual response candidates', lyingLemmas.length === 1
    ? await card.locator('h2').innerText() === results.get('lying').regions[0].lemma
    : await card.locator('.dictionary-candidate').count() === lyingLemmas.length);
  await clickWord('okay'); check('reference uses selected surface', await card.locator('h2').innerText() === 'okay');
  check('reference has related label', (await card.innerText()).includes('相关词条：'));
  check('reference has no favorite control', await card.locator('.favorite-button-area').count() === 0);
  const beforeSource = sourceRequests; await clickWord('verandah'); check('navigation never calls state-source', sourceRequests === beforeSource);
  await page.keyboard.press('Escape'); check('Escape closes card', await card.count() === 0);
  await clickWord('book');
  await page.screenshot({ path: config.work + '/oxford-card.png' });
  if (translated) {
    await clickWord('boat', 1); await page.getByRole('button', { name: '翻译原句', exact: true }).click();
    await page.locator('.translation-text').waitFor(); check('reader translation interaction uses real result');
  }
  await page.getByRole('button', { name: '关闭词典卡片', exact: true }).click();
  check('close button closes card', await card.count() === 0);
  await page.getByRole('button', { name: '下一页', exact: true }).click();
  await page.locator('.reader-canvas[data-phase="ready"]').waitFor();
  check('page change closes dictionary', await card.count() === 0);
  await page.waitForTimeout(1500);
  const progress = await (await api.get(`/api/v1/books/${bookId}/progress`)).json();
  check('real reading progress persisted', progress.progress?.version > 0);
  await page.getByRole('button', { name: '上一页', exact: true }).click();
  await page.locator('.reader-canvas[data-phase="ready"]').waitFor();
  await page.goto(base + '/favorites'); await page.getByText('run', { exact: true }).first().waitFor();
  check('real favorites page reachable');
  await page.locator('.favorite-word-main').filter({ has: page.getByText('run', { exact: true }) }).click();
  await page.waitForFunction(() => document.querySelectorAll('#favorite-detail .dictionary-sense-group').length > 3);
  check('browser favorite detail keeps all run senses', await page.locator('#favorite-detail .dictionary-sense-group').count() === runCount);
  await page.getByRole('button', { name: '播放 run 发音', exact: true }).first().click();
  await page.waitForFunction(() => window.__media.some(e => e.event === 'ended' && e.time > 0));
  check('favorite plays real recording to completion');
  await page.goto(base + '/reader/' + bookId); await page.locator('.reader-canvas[data-phase="ready"]').waitFor();
  check('returns to real reader');
  const resumedFrame = page.frames().find(f => f !== page.mainFrame());
  await page.route('**/api/v1/dictionary/lookups', async route => { const response = await route.fetch(); await new Promise(r => setTimeout(r, 400)); await route.fulfill({ response }).catch(() => {}); });
  // Use a real selected word after returning; close while the response is still pending.
  const pendingPoint = await resumedFrame.locator('p').first().evaluate(p => { const r = document.createRange(); r.setStart(p.firstChild, 4); r.setEnd(p.firstChild, 12); const box = r.getBoundingClientRect(); return { x: box.x + box.width / 2, y: box.y + box.height / 2 }; });
  const pendingBox = await page.locator('iframe').boundingBox(); await page.mouse.click(pendingBox.x + pendingPoint.x, pendingBox.y + pendingPoint.y);
  await page.locator('.dictionary-card').waitFor(); await page.keyboard.press('Escape'); await page.waitForTimeout(600);
  check('late response cannot reopen a closed card', await page.locator('.dictionary-card').count() === 0);
  await page.unroute('**/api/v1/dictionary/lookups');

  check('no browser runtime errors', errors.length === 0);
  token = await csrf(); const state = await api.storageState();
  await writeFile(config.work + '/http-session.json', JSON.stringify({ csrf: token.token, cookie: state.cookies.map(c => `${c.name}=${c.value}`).join('; '), queries: queries.filter(q => ['book','written','saw','okay','zzzznonexistentword'].includes(q.word)) }));
  const del = await api.delete('/api/v1/favorites/' + saved.favoriteId, { headers: { [token.headerName]: token.token } }); check('real cancellation', del.status() === 204);
  await writeFile(config.work + '/browser-results.json', JSON.stringify({ checks, responses, translations, media, mediaRequests, errors }, null, 2));
} catch (error) { console.error(error); process.exitCode = 1; }
finally { if (browser) await browser.close(); await api.dispose(); await server.close(); }
