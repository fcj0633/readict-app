import { request } from '../../lib/http';
import { decodeTranslation, sourceText, wireTranslation, type TranslationTarget } from './model';
export const translate = (target: TranslationTarget, key: string, signal: AbortSignal) => request('/translations', v => decodeTranslation(v, sourceText(target), target.kind === 'WORD_EXPLANATION'), { method: 'POST', body: wireTranslation(target), headers: { 'Idempotency-Key': key }, signal });
