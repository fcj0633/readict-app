import { useTranslation } from '../translation/useTranslation';
import { TranslationPanel } from '../translation/TranslationPanel';
import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties } from 'react';
import { ChevronDown, Loader2, Volume2, X } from 'lucide-react';
import { placeCard } from '../reader/preview/position';
import type { TextSelection } from '../reader/engine/selection';
import type { LookupRegion, LookupViewState } from './model';
import { activeLemma, candidateGroups, groupSenses, preferredPhonetic } from './sense-groups';
import { SenseGroups } from './SenseGroups';
import { FavoriteButton } from '../favorites/FavoriteButton';
import '../favorites/favorites.css';
import type { PlaybackState } from './PronunciationPlayer';

interface Props {
  bookId: string;
  selection: TextSelection;
  state: LookupViewState;
  activeRegion: number;
  playback: PlaybackState;
  onRegion: (index: number) => void;
  onRetry: () => void;
  onPlay: (audioId: string) => void;
  onClose: () => void;
}

function contextText(selection: TextSelection) {
  const source = selection.source;
  const before = source.sentence.slice(0, source.wordStart);
  const word = source.sentence.slice(source.wordStart, source.wordEnd);
  const after = source.sentence.slice(source.wordEnd);
  return { before, word, after };
}

function accentLabel(accent: string): string {
  const value = accent.toLowerCase();
  if (value === 'en-gb' || value === 'uk' || value === 'gb') return '英';
  if (value === 'en-us' || value === 'us') return '美';
  return '发音';
}

function sameWord(a: string, b: string): boolean {
  return a.normalize('NFC').toLowerCase() === b.normalize('NFC').toLowerCase();
}

function displayLemma(region: LookupRegion | undefined, surface: string): string {
  return region?.lemma || region?.headword || surface;
}

function WordExplanation({ bookId, selection }: { bookId: string; selection: TextSelection }) {
  const translation = useTranslation({ kind: 'WORD_EXPLANATION', bookId, wordSource: selection.source });
  return <TranslationPanel translation={translation} label="AI 解释这个词" explanation />;
}

export function DictionaryCard({ bookId, selection, state, activeRegion, playback, onRegion, onRetry, onPlay, onClose }: Props) {
  const translation = useTranslation({ kind: 'WORD_SENTENCE', bookId, wordSource: selection.source });
  const cardRef = useRef<HTMLElement | null>(null);
  const [style, setStyle] = useState<CSSProperties>({ visibility: 'hidden' });
  const [expanded, setExpanded] = useState(false);

  useEffect(() => { setExpanded(false); }, [selection]);

  // One position per selection. Expanding, changing candidates or favorite state must never
  // remeasure: the card grows inside its fixed top/left and bounded scroll area.
  useLayoutEffect(() => {
    const card = cardRef.current;
    if (!card) return;
    const rect = card.getBoundingClientRect();
    const placement = placeCard(selection.rect, { width: rect.width, height: rect.height },
      { width: window.innerWidth, height: window.innerHeight }, 14, 16, 72, 600);
    setStyle({ left: placement.left, top: placement.top, maxHeight: placement.maxHeight, visibility: 'visible' });
  }, [selection]);

  const data = state.data;
  const regions = data ? (data.regions.length ? data.regions : data.entry ? [data.entry] : []) : [];
  const region = activeLemma(regions, activeRegion) ?? data?.entry ?? undefined;
  const lemma = displayLemma(region, selection.source.surface);
  const groups = groupSenses(regions, activeRegion);
  const phonetic = preferredPhonetic(groups[0]?.region)?.ipa;
  const reference = data?.resultKind === 'REFERENCE_ONLY';
  const visibleGroups = groups.slice(0, 3);
  const moreGroups = groups.slice(3);
  const candidates = candidateGroups(regions);
  const selectedLemmaKey = region?.lemmaKey;
  const audio = region?.pronunciations;
  const context = contextText(selection);
  const playable = audio?.items ?? [];
  const primarySenseId = groups[0]?.senseId;
  const showSurface = !sameWord(selection.source.surface, lemma);

  return <section ref={cardRef} className="dictionary-preview dictionary-card" style={style}
    role="dialog" aria-label={region ? `查询 ${lemma}` : '查词'} data-testid="dictionary-card">
    <div className="dictionary-topline">
      <span className="dictionary-preview-badge">牛津高阶</span>
      <div className="dictionary-top-actions">
        {data?.resultKind === 'TRUSTED' && groups[0]?.region.favoritable && data.lookupId && primarySenseId
          ? <FavoriteButton key={`${data.lookupId}:${primarySenseId}`} compact lookupId={data.lookupId} senseId={primarySenseId}
              source={data.source} lemma={lemma} translationId={selection.contextKind === 'sentence' ? translation.result?.translationId : null} bookId={bookId} />
          : !reference && data?.resultKind !== 'TRUSTED' && (state.phase === 'error' || data?.resultKind === 'NONE')
            ? <FavoriteButton key={`${bookId}:${selection.source.artifactId}:${selection.source.wordRangeCfi}:state-source`} compact bookId={bookId} source={selection.source} lemma={selection.source.surface} /> : null}
        <button type="button" className="reader-icon-button" aria-label="关闭词典卡片" onClick={onClose}><X size={18} aria-hidden="true" /></button>
      </div>
    </div>
    <div className="dictionary-word-info">
      <h2>{reference ? selection.source.surface : lemma}</h2>
      {reference && <p className="dictionary-meta">相关词条：{lemma}</p>}
      {showSurface && !reference && <p className="dictionary-meta">原文词形：{selection.source.surface}</p>}
      <div className="dictionary-pronunciation-row">
        {phonetic && <span className="dictionary-inline-ipa">{phonetic}</span>}
        {(data?.resultKind === 'TRUSTED' || reference) && region && <div className="dictionary-audio" aria-label={reference ? `相关词条 ${lemma} 发音` : '发音'}>
          {data.audioError ? <span>音频暂不可用</span>
            : audio?.status === 'notConfigured' ? <span>音频未配置</span>
            : audio?.status === 'missing' || playable.length === 0 ? <span>暂无录音</span>
            : playable.map(item => {
              const active = playback.audioId === item.audioId && (playback.status === 'loading' || playback.status === 'playing');
              return <button key={item.audioId} type="button" className={`dictionary-audio-button${active ? ' active' : ''}`}
                onClick={() => onPlay(item.audioId)} title={`${audio?.word ?? lemma} ${accentLabel(item.accent)}音`} aria-label={`${audio?.word ?? lemma} ${accentLabel(item.accent)}音`}>
                {active ? <Loader2 size={17} className="dictionary-spin" aria-hidden="true" /> : <Volume2 size={17} aria-hidden="true" />}
                {accentLabel(item.accent)}
              </button>;
            })}
          {playback.status === 'error' && playback.audioId && <span role="alert">播放失败，请重试</span>}
        </div>}
      </div>
    </div>

    {state.phase === 'loading' && <div className="dictionary-loading" role="status">
      <Loader2 size={16} className="dictionary-spin" aria-hidden="true" />正在查询…
    </div>}

    {state.phase === 'error' && <div className="dictionary-error" role="alert">
      <p>{state.message ?? '查词暂时不可用。'}</p>
      {state.retryable && <button type="button" className="dictionary-action primary" onClick={onRetry}>重试查询</button>}
    </div>}

    {state.phase === 'ready' && data && <>
      {data.status === 'NOT_FOUND' && !reference && <div className="dictionary-empty">
        <p>未收录「{data.source.surface}」。</p>
      </div>}
      {data.status === 'UNSUPPORTED_QUERY' && <div className="dictionary-empty">
        <p>暂不支持这个查询。</p>
        <span>请选择英文单词后重试。</span>
      </div>}
      {(data.resultKind === 'TRUSTED' || reference) && region && <>
        {candidates.length > 1 && <div className="dictionary-candidates" aria-label="词条候选">
          {candidates.map(candidate => <button key={candidate.key} type="button"
            className={`dictionary-candidate${candidate.key === selectedLemmaKey ? ' active' : ''}`}
            aria-pressed={candidate.key === selectedLemmaKey} onClick={() => onRegion(candidate.index)}>
            {candidate.label}
          </button>)}
        </div>}

        <SenseGroups groups={expanded ? groups : visibleGroups} />
        {moreGroups.length > 0 && <div className="dictionary-more">
          <button type="button" className="dictionary-more-button" aria-expanded={expanded}
            onClick={() => setExpanded(value => !value)}>
            {expanded ? '收起更多释义' : `更多释义（${moreGroups.length}）`}
            <ChevronDown size={14} className={expanded ? 'dictionary-rotate' : ''} aria-hidden="true" />
          </button>
        </div>}


      </>}
      {data.status === 'NOT_FOUND' && <WordExplanation bookId={bookId} selection={selection} />}
    </>}
    <TranslationPanel translation={translation} caption="原文语境" label={selection.contextKind === 'fragment' ? '翻译原文片段' : '翻译原句'}>
      <p className="translation-source" lang="en">{context.before}<mark>{context.word}</mark>{context.after}</p>
    </TranslationPanel>
  </section>;
}
