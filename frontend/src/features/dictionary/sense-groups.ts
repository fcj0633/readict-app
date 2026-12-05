import type { LookupRegion } from './model';

export interface SenseGroup {
  senseId: string;
  pos: string;
  rawPos: string | null;
  zh: string;
}

export interface Candidate {
  key: string;
  label: string;
  index: number;
}

function label(region: LookupRegion): string {
  return region.lemma || region.headword;
}

/** One candidate per real dictionary lemma; duplicate source records are not separate candidates. */
export function candidateGroups(regions: LookupRegion[]): Candidate[] {
  const seen = new Set<string>();
  const result: Candidate[] = [];
  regions.forEach((region, index) => {
    if (seen.has(region.lemmaKey)) return;
    seen.add(region.lemmaKey);
    result.push({ key: region.lemmaKey, label: label(region), index });
  });
  return result;
}

export function activeLemma(regions: LookupRegion[], activeIndex: number): LookupRegion | undefined {
  return regions[activeIndex] ?? regions[0];
}

/** Response array order is the display order; only identical sense IDs collapse. */
export function groupSenses(regions: LookupRegion[], activeIndex: number): LookupSenseGroup[] {
  const active = activeLemma(regions, activeIndex);
  if (!active) return [];
  const seen = new Set<string>();
  return regions.filter(region => region.lemmaKey === active.lemmaKey).flatMap(region =>
    region.senses.filter(sense => {
      if (seen.has(sense.senseId)) return false;
      seen.add(sense.senseId); return true;
    }).map(sense => ({ ...sense, region })));
}

export interface LookupSenseGroup extends SenseGroup { region: LookupRegion }

export function preferredPhonetic(region: LookupRegion | undefined) {
  return ['en-GB', 'unknown', 'en-US'].flatMap(accent =>
    region?.phonetics.filter(item => item.accent === accent && item.ipa.trim()) ?? [])[0];
}

/** Backend favorite groups already follow response display order. */
export function decodeSenseGroups(value: unknown): SenseGroup[] {
  if (!Array.isArray(value)) throw new Error('INVALID_SENSE_GROUPS');
  return value.map(item => {
    if (!item || typeof item !== 'object') throw new Error('INVALID_SENSE_GROUPS');
    const group = item as Record<string, unknown>;
    if (typeof group.senseId !== 'string' || typeof group.zh !== 'string') throw new Error('INVALID_SENSE_GROUPS');
    return {
      senseId: group.senseId,
      pos: typeof group.pos === 'string' ? group.pos : 'unknown',
      rawPos: typeof group.rawPos === 'string' && group.rawPos ? group.rawPos : null,
      zh: group.zh,
    };
  });
}

/** Presentation only: show concise parts of speech, never provider codes or grammar qualifiers. */
export function displayPos(pos: string, rawPos: string | null): string {
  const raw = rawPos?.trim();
  const known: Record<string, string> = {
    N: 'n.', NOUN: 'n.',
    V: 'v.', VERB: 'v.', VT: 'vt.', 'V-T': 'vt.', VI: 'vi.', 'V-I': 'vi.',
    'V-T/V-I': 'vt./vi.', 'V-I/V-T': 'vi./vt.',
    ADJ: 'adj.', ADJECTIVE: 'adj.', ADV: 'adv.', ADVERB: 'adv.', PREP: 'prep.', PREPOSITION: 'prep.',
    PRON: 'pron.', PRONOUN: 'pron.', CONJ: 'conj.', CONJUNCTION: 'conj.', DET: 'det.', DETERMINER: 'det.',
    AUX: 'aux.', AUXILIARY: 'aux.', MODAL: 'modal v.', INTERJ: 'interj.', INTERJECTION: 'interj.',
    EXCLAM: 'interj.', NUM: 'num.', NUMBER: 'num.', NUMERAL: 'num.', ARTICLE: 'art.',
    PHRASE: 'phr.', 'PHRASAL VERB': 'phr. v.', 'PHRASAL-VB': 'phr. v.', ABBR: 'abbr.',
  };
  const normalize = (value: string) => value.trim().toUpperCase().replace(/\.$/, '');
  if (known[normalize(pos)]) return known[normalize(pos)];
  if (raw) {
    const code = normalize(raw);
    if (known[code]) return known[code];

  }
  return known[normalize(pos)] ?? '';
}
