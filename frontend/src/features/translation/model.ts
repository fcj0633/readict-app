import { ApiError } from '../../lib/api';
import { object } from '../../lib/http';
import type { SelectionSource, PassageSource } from '../reader/engine/selection';
export type TranslationTarget = { kind: 'WORD_SENTENCE' | 'WORD_EXPLANATION'; bookId: string; wordSource: SelectionSource } | { kind: 'PASSAGE'; bookId: string; passageSource: PassageSource }
  | { kind: 'FAVORITE_EXAMPLE'; favoriteSource: { favoriteId: string; exampleId: string }; expectedText: string };
export interface TranslationResult { translationId: string | null; sourceText: string; text: string; provider: 'qwen'; model: 'qwen-mt-flash' | 'qwen-flash'; sourceLang: 'en'; targetLang: 'zh-CN'; translatedAt: string; cacheHit: boolean }
export const sourceText = (target: TranslationTarget) => 'wordSource' in target ? target.wordSource.sentence : target.kind === 'PASSAGE' ? target.passageSource.text : target.expectedText;
export function wireTranslation(target: TranslationTarget) {
  const language = { sourceLang: 'en', targetLang: 'zh-CN' };
  switch (target.kind) {
    case 'WORD_SENTENCE': case 'WORD_EXPLANATION': return { kind: target.kind, bookId: target.bookId, wordSource: target.wordSource, ...language };
    case 'PASSAGE': return { kind: target.kind, bookId: target.bookId, passageSource: target.passageSource, ...language };
    case 'FAVORITE_EXAMPLE': return { kind: target.kind, favoriteSource: { favoriteId: target.favoriteSource.favoriteId, exampleId: target.favoriteSource.exampleId }, ...language };
  }
}
export function decodeTranslation(v: unknown, expected: string, explanation = false): TranslationResult {
  if (!object(v) || v.sourceText !== expected || typeof v.text !== 'string' || !v.text.trim() || v.text.length > 8000 || Array.from(v.text).length > (explanation ? 320 : 4000) || v.provider !== 'qwen' || v.model !== (explanation ? 'qwen-flash' : 'qwen-mt-flash') || v.sourceLang !== 'en' || v.targetLang !== 'zh-CN' || typeof v.translatedAt !== 'string' || !Number.isFinite(Date.parse(v.translatedAt)) || typeof v.cacheHit !== 'boolean' || !(v.translationId === null || !explanation && typeof v.translationId === 'string' && /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(v.translationId))) throw new ApiError(0, 'INVALID_RESPONSE', '翻译响应无法识别', undefined, true);
  return v as unknown as TranslationResult;
}
export function retryMode(code: string): 'same' | 'new' | 'confirm' | 'none' {
  if (['TRANSLATION_RESULT_UNKNOWN', 'TRANSLATION_RESULT_EXPIRED'].includes(code)) return 'confirm';
  if (['NETWORK_ERROR', 'INVALID_RESPONSE', 'TRANSLATION_IN_PROGRESS', 'TRANSLATION_TIMEOUT', 'TRANSLATION_UPSTREAM_UNAVAILABLE'].includes(code)) return 'same';
  if (['TRANSLATION_INVALID_RESPONSE', 'TRANSLATION_UNAVAILABLE', 'TRANSLATION_RATE_LIMITED', 'TRANSLATION_BUSY'].includes(code)) return 'new';
  return 'none';
}
