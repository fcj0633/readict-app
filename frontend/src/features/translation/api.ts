import { request } from '../../lib/http';
import { decodeTranslation, sourceText, type TranslationTarget } from './model';
export const translate = (target: TranslationTarget, key: string, signal: AbortSignal) => request('/translations', v => decodeTranslation(v, sourceText(target)), { method: 'POST', body: { ...target, sourceLang: 'en', targetLang: 'zh-CN' }, headers: { 'Idempotency-Key': key }, signal });
