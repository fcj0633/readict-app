import { createReadStream } from 'node:fs';
import { TextDecoder } from 'node:util';
function requireThat(ok, code) { if (!ok) throw new Error(code); }
// Validate duplicate keys before JSON.parse can overwrite them, including nested objects.
export function strictJson(raw) {
  let i = 0;
  const space = () => { while (/\s/u.test(raw[i] ?? '') && i < raw.length) i++; };
  function value() {
    space(); const c = raw[i];
    if (c === '{') { i++; const seen = new Set(); space(); if (raw[i] === '}') { i++; return; } while (true) { space(); const k = string(); requireThat(!seen.has(k),'DUPLICATE_JSON_KEY'); seen.add(k); space(); requireThat(raw[i++] === ':','INVALID_JSON'); value(); space(); const end = raw[i++]; if (end === '}') return; requireThat(end === ',','INVALID_JSON'); } }
    if (c === '[') { i++; space(); if (raw[i] === ']') { i++; return; } while (true) { value(); space(); const end = raw[i++]; if (end === ']') return; requireThat(end === ',','INVALID_JSON'); } }
    if (c === '"') { string(); return; }
    const m = raw.slice(i).match(/^(?:true|false|null|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)/u); requireThat(m,'INVALID_JSON'); i += m[0].length;
  }
  function string() { requireThat(raw[i] === '"','INVALID_JSON'); const start = i++; while (i < raw.length) { if (raw[i++] === '"') return JSON.parse(raw.slice(start,i)); if (raw[i-1] === '\\') i++; } throw new Error('INVALID_JSON'); }
  value(); space(); requireThat(i === raw.length,'INVALID_JSON'); const parsed=JSON.parse(raw);const unicode=v=>{if(typeof v==='string')requireThat(v.isWellFormed(),'UNPAIRED_SURROGATE');else if(v&&typeof v==='object')for(const [k,x]of Object.entries(v)){requireThat(k.isWellFormed(),'UNPAIRED_SURROGATE');unicode(x);}};unicode(parsed);return parsed;
}
function shape(value) {
  if(typeof value==='number')requireThat(Number.isSafeInteger(value)&&value>=0,'INTEGER_INVALID');
  if(value&&typeof value==='object')for(const [key,child]of Object.entries(value)) {
    if(key==='sourceRange'&&child!==null)requireThat(child.unit==='UTF16_CODE_UNIT'&&Number.isSafeInteger(child.startOffset)&&Number.isSafeInteger(child.endOffset)&&child.startOffset>=0&&child.endOffset>=child.startOffset&&child.endOffset<=2*1024*1024&&Object.keys(child).every(k=>['startOffset','endOffset','unit'].includes(k)),'SOURCE_RANGE_INVALID');
    shape(child);
  }
}
export async function* rows(file) {
  const decoder = new TextDecoder('utf-8',{fatal:true}); let pending = ''; let first = true;
  for await (const chunk of createReadStream(file)) {
    const text = decoder.decode(chunk,{stream:true}); if (first) { requireThat(chunk[0] !== 239,'BOM_REJECTED'); first = false; }
    pending += text; let idx;
    while ((idx = pending.indexOf('\n')) >= 0) { const current = pending.slice(0,idx); pending = pending.slice(idx+1); requireThat(current && !current.includes('\r') && Buffer.byteLength(current) <= 512*1024,'LINE_INVALID'); const parsed=strictJson(current);shape(parsed);yield parsed; }
    requireThat(Buffer.byteLength(pending) <= 512*1024,'LINE_BUDGET');
  }
  pending += decoder.decode(); requireThat(!pending,'FINAL_LF_REQUIRED');
}
