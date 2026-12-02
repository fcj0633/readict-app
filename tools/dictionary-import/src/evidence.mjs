// Offsets are parse5 UTF-16 character offsets into the original HTML, not bytes.
export const classes = n => (n.attrs?.find(a => a.name === 'class')?.value ?? '').split(/\s+/u);
export const has = (n, name) => classes(n).includes(name);
export const attr = (n, name) => n.attrs?.find(a => a.name === name)?.value ?? null;
export const compact = s => s.replace(/\s+/gu, ' ').trim();
const forbidden = new Set(['script', 'style', 'iframe', 'object', 'embed', 'link', 'img', 'audio', 'video', 'template']);
export const blocked = n => forbidden.has(n.tagName) || has(n, 'exampleLists');
export function nodes(root, predicate) {
  const found = [];
  function visit(n) { if (blocked(n)) return; if (predicate(n)) found.push(n); for (const c of n.childNodes ?? []) visit(c); }
  visit(root); return found;
}
export function text(n, omit = () => false) {
  if (blocked(n) || omit(n)) return '';
  return n.nodeName === '#text' ? n.value : (n.childNodes ?? []).map(c => text(c, omit)).join('');
}
// Decoded text intervals point to whole original text nodes. Entity expansion
// means decoded offsets must never be presented as raw HTML offsets.
export function textEvidence(root, omit = () => false) {
  const parts = []; let decoded = '';
  function visit(n) {
    if (blocked(n) || omit(n)) return;
    if (n.nodeName === '#text') { const start = decoded.length; decoded += n.value; parts.push({ decodedStart:start, decodedEnd:decoded.length, sourceRange:range(n) }); }
    else for (const c of n.childNodes ?? []) visit(c);
  }
  visit(root);
  const start = decoded.search(/\S/u), end = decoded.trimEnd().length;
  const at = i => start < 0 ? 0 : decoded.slice(start, Math.max(start, Math.min(i,end))).replace(/\s+/gu,' ').length;
  return { value:compact(decoded), offsetBasis:'DECODED_COMPACT_BODY', fragments:parts.map(p=>({...p,compactStart:at(p.decodedStart),compactEnd:at(p.decodedEnd)})) };
}
export function aroundNode(root, pivot, omit = () => false) {
  let after = false; const beforeNodes = new Set(), afterNodes = new Set();
  function visit(n) {
    if (blocked(n) || omit(n)) return;
    if (n === pivot) { after = true; return; }
    if (n.nodeName === '#text') (after ? afterNodes : beforeNodes).add(n);
    else for (const c of n.childNodes ?? []) visit(c);
  }
  visit(root);
  const select = selected => textEvidence(root,n=>omit(n)||(n.nodeName==='#text'&&!selected.has(n))||n===pivot);
  return {before:select(beforeNodes),after:select(afterNodes)};
}
export const range = n => n.sourceCodeLocation ? { startOffset: n.sourceCodeLocation.startOffset, endOffset: n.sourceCodeLocation.endOffset, unit: 'UTF16_CODE_UNIT' } : null;
export function sourceHead(value) {
  if (!value || !value.isWellFormed() || /[\p{Cc}\p{Cf}]/u.test(value) || [...value].length > 128 || Buffer.byteLength(value) > 512) return { type: 'INVALID', key: null };
  const key = value.normalize('NFKC').toLowerCase().replace(/[‘’]/gu, "'");
  if (/\s/u.test(key)) return { type: 'PHRASE', key: null };
  if (/^[-']/u.test(key) || /[-']$/u.test(key)) return { type: 'BOUND_FORM', key: null };
  if (/^[\p{L}\p{N}\p{M}]+(?:[-'][\p{L}\p{N}\p{M}]+)*$/u.test(key) && /\p{L}/u.test(key)) return { type: 'WORD', key };
  return { type: 'SYMBOL_OR_ABBREVIATION', key: null };
}
