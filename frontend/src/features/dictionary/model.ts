import { ApiError } from '../../lib/api';

export type LookupStatus = 'FOUND' | 'AMBIGUOUS' | 'NOT_FOUND' | 'UNSUPPORTED_QUERY';

export interface LookupDataset {
  datasetId: string; datasetVersion: string; normalizationVersion: string; provider: string; policyVersion: string;
}

export interface LookupQuote { exact: string; prefix: string; suffix: string }

export interface LookupSource {
  artifactId: string; artifactHash: string; pipelineVersion: string;
  spineHref: string; blockId: string; sentenceStart: number; sentenceEnd: number;
  contextKind: 'sentence' | 'fragment'; sentence: string; surface: string;
  wordStart: number; wordEnd: number; wordRangeCfi: string; sentenceRangeCfi: string; quote: LookupQuote;
}

export interface PronunciationItem { audioId: string; accent: string; mime: string; durationMs: number }

export interface Pronunciation {
  status: string; word: string; source: string; audioDatasetId: string | null;
  audioDatasetVersion: string | null; items: PronunciationItem[];
}

export interface DictionarySense {
  senseId: string; pos: string; rawPos: string | null; zh: string; labels: string[]; providerOrder: number;
}

export interface Phonetic { ipa: string; accent: string }

export type ResultKind = 'TRUSTED' | 'REFERENCE_ONLY' | 'NONE';
export type MatchKind = 'EXACT' | 'INFLECTION' | 'NAVIGATION';
export interface LookupRegion {
  matchKind: MatchKind; identityConfirmed: boolean; favoritable: boolean;
  priority: number; regionOrder: number; matchEvidence: unknown;
  entryId: string; headword: string; lemma: string; lemmaKey: string;
  sourceOrdinal: number; sectionOrder: number; componentOrder: number;
  phonetics: Phonetic[]; senses: DictionarySense[]; pronunciations: Pronunciation | null;
  raw: Record<string, unknown>;
}

export interface LookupResult {
  resultKind: ResultKind;
  lookupId: string | null; expiresAt: string | null; status: LookupStatus; queryKey: string | null;
  dataset: LookupDataset | null; resolvedLemmaKey: string | null; entry: LookupRegion | null;
  regions: LookupRegion[]; source: LookupSource; pronunciations: Pronunciation | null;
  audioError: string | null; favoriteState: null;
}

export interface LookupViewState {
  phase: 'loading' | 'ready' | 'error';
  data?: LookupResult;
  message?: string;
  code?: string;
  retryable?: boolean;
}

const STATUSES = new Set<LookupStatus>(['FOUND', 'AMBIGUOUS', 'NOT_FOUND', 'UNSUPPORTED_QUERY']);
const POS = new Set(['noun','verb','adjective','adverb','pronoun','preposition','conjunction','determiner','interjection','auxiliary','number','unknown']);
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function invalid(): never { throw new ApiError(0, 'INVALID_RESPONSE', '服务响应无法识别'); }
function object(value: unknown): value is Record<string, unknown> { return !!value && typeof value === 'object' && !Array.isArray(value); }
function text(value: unknown, max = 512): string {
  if (typeof value !== 'string' || value.length > max) invalid(); return value;
}
function nullableText(value: unknown, max = 512): string | null {
  return value === null || value === undefined ? null : text(value, max);
}
function integer(value: unknown, min = 0): number {
  if (!Number.isSafeInteger(value) || (value as number) < min) invalid(); return value as number;
}
function array(value: unknown): unknown[] { if (!Array.isArray(value)) invalid(); return value; }

function decodeDataset(value: unknown): LookupDataset {
  if (!object(value)) invalid();
  if (!uuid.test(text(value.datasetId, 64)) || value.provider !== 'local-oald10' || value.normalizationVersion !== 'lexical-normalize-v1') invalid();
  return {
    datasetId: text(value.datasetId, 64), datasetVersion: text(value.datasetVersion, 64),
    normalizationVersion: text(value.normalizationVersion, 64), provider: text(value.provider, 64),
    policyVersion: text(value.policyVersion, 64),
  };
}

function decodeSource(value: unknown): LookupSource {
  if (!object(value)) invalid();
  const quote = value.quote;
  if (!object(quote)) invalid();
  const contextKind = value.contextKind === 'fragment' ? 'fragment' : value.contextKind === 'sentence' ? 'sentence' : invalid();
  const artifactId = text(value.artifactId, 64);
  if (!uuid.test(artifactId)) invalid();
  return {
    artifactId, artifactHash: text(value.artifactHash, 64), pipelineVersion: text(value.pipelineVersion, 64),
    spineHref: text(value.spineHref, 512), blockId: text(value.blockId, 128),
    sentenceStart: integer(value.sentenceStart), sentenceEnd: integer(value.sentenceEnd),
    contextKind, sentence: text(value.sentence, 10000), surface: text(value.surface, 128),
    wordStart: integer(value.wordStart), wordEnd: integer(value.wordEnd),
    wordRangeCfi: text(value.wordRangeCfi, 4096), sentenceRangeCfi: text(value.sentenceRangeCfi, 4096),
    quote: { exact: text(quote.exact, 10000), prefix: text(quote.prefix, 128), suffix: text(quote.suffix, 128) },
  };
}

export function decodePronunciation(value: unknown): Pronunciation | null {
  if (value === null || value === undefined) return null;
  if (!object(value)) invalid();
  return {
    status: text(value.status, 32), word: text(value.word, 128), source: text(value.source, 64),
    audioDatasetId: nullableText(value.audioDatasetId, 64), audioDatasetVersion: nullableText(value.audioDatasetVersion, 64),
    items: array(value.items).map(item => {
      if (!object(item)) invalid();
      const audioId = text(item.audioId, 64);
      if (!uuid.test(audioId)) invalid();
      return { audioId, accent: text(item.accent, 16), mime: text(item.mime, 64), durationMs: integer(item.durationMs) };
    }),
  };
}

function decodeRegion(value: unknown): LookupRegion {
  if (!object(value)) invalid();
  const headword = text(value.headword, 128);
  if (!headword.trim() || !text(value.lemma, 128).trim() || !text(value.lemmaKey, 128).trim()) invalid();
  if (!['EXACT', 'INFLECTION', 'NAVIGATION'].includes(String(value.matchKind))
      || typeof value.identityConfirmed !== 'boolean' || typeof value.favoritable !== 'boolean') invalid();
  if (!uuid.test(text(value.entryId, 64))) invalid();
  if ((value.matchKind === 'EXACT' && value.priority !== 0)
      || (value.matchKind === 'INFLECTION' && ![10,20].includes(Number(value.priority)))
      || (value.matchKind === 'NAVIGATION' && value.priority !== 30)) invalid();
  return {
    matchKind: value.matchKind as MatchKind, identityConfirmed: value.identityConfirmed,
    favoritable: value.favoritable, priority: integer(value.priority), regionOrder: integer(value.regionOrder),
    matchEvidence: value.matchEvidence, entryId: text(value.entryId, 64), headword,
    lemma: text(value.lemma, 128),
    lemmaKey: text(value.lemmaKey, 128),
    sourceOrdinal: typeof value.sourceOrdinal === 'number' ? integer(value.sourceOrdinal) : 0,
    sectionOrder: typeof value.sectionOrder === 'number' ? integer(value.sectionOrder) : 0,
    componentOrder: typeof value.componentOrder === 'number' ? integer(value.componentOrder) : 0,
    phonetics: (Array.isArray(value.phonetics) ? value.phonetics : []).flatMap(item =>
      object(item) && typeof item.ipa === 'string' && item.ipa.length <= 256
        ? [{ ipa: item.ipa, accent: ['en-GB', 'en-US', 'unknown'].includes(String(item.accent)) ? String(item.accent) : 'unknown' }] : []),
    senses: array(value.senses ?? []).map(item => {
      if (!object(item)) invalid();
      if (!uuid.test(text(item.senseId, 64)) || !POS.has(text(item.pos, 32)) || !text(item.zh, 10000).trim()) invalid();
      return {
        senseId: text(item.senseId, 64), pos: text(item.pos, 32),
        rawPos: typeof item.rawPos === 'string' && item.rawPos.length <= 128 && item.rawPos ? item.rawPos : null,
        zh: text(item.zh, 10000), labels: (Array.isArray(item.labels) ? item.labels : []).filter((label): label is string => typeof label === 'string' && label.length <= 128),
        providerOrder: typeof item.providerOrder === 'number' ? item.providerOrder : 0,
      };
    }),
    pronunciations: decodePronunciation(value.pronunciations),
    raw: value,
  };
}

export function decodeLookup(value: unknown): LookupResult {
  if (!object(value) || typeof value.status !== 'string' || !STATUSES.has(value.status as LookupStatus)) invalid();
  const regions = array(value.regions ?? []).map(decodeRegion);
  const entry = value.entry === null || value.entry === undefined ? null : decodeRegion(value.entry);
  const kind = value.resultKind;
  const lemmas = new Set(regions.map(region => region.lemmaKey));
  if (kind === 'TRUSTED') {
    if (value.dataset == null || !['FOUND', 'AMBIGUOUS'].includes(value.status) || !regions.length
        || regions.some(r => !r.identityConfirmed || !r.favoritable || r.matchKind === 'NAVIGATION' || !r.senses.length)
        || (lemmas.size === 1 ? value.status !== 'FOUND' || value.resolvedLemmaKey !== regions[0].lemmaKey
          : value.status !== 'AMBIGUOUS' || value.resolvedLemmaKey != null)) invalid();
  } else if (kind === 'REFERENCE_ONLY') {
    if (value.dataset == null || value.status !== 'NOT_FOUND' || !regions.length || value.lookupId != null || entry != null
        || value.resolvedLemmaKey != null || regions.some(r => r.matchKind !== 'NAVIGATION' || r.identityConfirmed || r.favoritable || !r.senses.length)) invalid();
  } else if (kind !== 'NONE' || !['NOT_FOUND', 'UNSUPPORTED_QUERY'].includes(value.status)
      || regions.length || entry != null || value.lookupId != null || value.resolvedLemmaKey != null) invalid();
  if (regions.some((r, i) => r.regionOrder !== i)) invalid();
  if (entry && (!regions[0] || entry.entryId !== regions[0].entryId || value.status !== 'FOUND'
      || entry.matchKind !== regions[0].matchKind || entry.identityConfirmed !== regions[0].identityConfirmed
      || entry.favoritable !== regions[0].favoritable || entry.lemmaKey !== regions[0].lemmaKey)) invalid();
  if (value.lookupId != null && !uuid.test(text(value.lookupId, 64))) invalid();
  return {
    resultKind: kind as ResultKind,
    lookupId: nullableText(value.lookupId, 64), expiresAt: nullableText(value.expiresAt, 40),
    status: value.status as LookupStatus, queryKey: nullableText(value.queryKey, 128),
    dataset: value.dataset === null || value.dataset === undefined ? null : decodeDataset(value.dataset),
    resolvedLemmaKey: nullableText(value.resolvedLemmaKey, 128), entry, regions,
    source: decodeSource(value.source),
    pronunciations: decodePronunciation(value.pronunciations),
    audioError: nullableText(value.audioError, 64), favoriteState: null,
  };
}

export function decodeLookupRequest(value: unknown): LookupResult { return decodeLookup(value); }
