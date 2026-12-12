import { Check, Loader2, Square, Volume2, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { displayPos } from '../dictionary/sense-groups';
import { FavoriteExample } from '../favorites/FavoriteExample';
import { useFavoriteAudio } from '../favorites/useFavoriteAudio';
import type { Exercise, Prompt as Question, Revealed } from './api';
import { useReview } from './ReviewSession';

export function WordHead({ question, auto }: { question: Exercise; auto: boolean }) {
  const controller = useReview();
  const audio = useFavoriteAudio('en-GB');
  const heading = useRef<HTMLHeadingElement>(null);
  const initial = useRef({ question, auto, play: audio.play, controller });
  const automatic = useRef(false);
  useEffect(() => {
    heading.current?.focus({ preventScroll: true });
    const setup = initial.current;
    let current = true;
    queueMicrotask(() => {
      if (!current || automatic.current || setup.question.state !== 'UNANSWERED') return;
      automatic.current = true;
      const fresh = setup.controller.firstAudio(setup.question.exerciseId);
      if (fresh && setup.auto) void setup.play(setup.question.favoriteId);
    });
    return () => { current = false; };
  }, []);

  const headword = question.headword ?? (question.state === 'UNANSWERED' ? question.context?.surface : null) ?? '';
  const loading = audio.loadingWord === question.favoriteId || audio.playback.status === 'loading';
  const playing = audio.playback.status === 'playing';
  const failure = audio.errors[question.favoriteId];
  const ipa = question.ipa && (question.ipa.startsWith('/') ? question.ipa : '/' + question.ipa + '/');
  return <div className="word-head">
    <h1 ref={heading} tabIndex={-1} lang="en" className={headword.length > 19 ? 'long-word' : undefined}>{headword}</h1>
    <div className="word-pronunciation">
      {ipa && <span className="ipa">{ipa}</span>}
      <button type="button" className="icon-button" aria-label={loading || playing ? '停止发音' : '播放发音'}
        onClick={() => void audio.play(question.favoriteId)}>
        {loading ? <Loader2 className="spinner" size={19} aria-hidden /> : playing ? <Square size={17} aria-hidden /> : <Volume2 size={20} aria-hidden />}
      </button>
      <span className="audio-note" role="status">{loading ? '正在加载' : failure ??
        (audio.accent?.toLowerCase() === 'en-gb' ? '英式发音' : audio.accent ?? '')}</span>
    </div>
  </div>;
}

export function Prompt({ question, choose, disabled }: { question: Question; choose: (id: string) => void; disabled: boolean }) {
  if (question.questionType === 'CHOICE') {
    return <div className="choices" role="group" aria-label="选择最恰当的中文释义">
      {question.options.map((option, index) => <button type="button" className="choice" key={option.id}
        disabled={disabled} onClick={() => choose(option.id)}>
        <span className="choice-letter">{'ABCD'[index]}</span><span>{option.text}</span>
      </button>)}
    </div>;
  }
  if (question.context) {
    const { sentence, start, end } = question.context;
    return <p className="original" lang="en">{sentence.slice(0, start)}<mark>{sentence.slice(start, end)}</mark>{sentence.slice(end)}</p>;
  }
  return <p className="recall-hint">回忆单词含义</p>;
}

export function Feedback({ answer, refresh }: { answer: Revealed; refresh: () => void }) {
  const [expanded, setExpanded] = useState(false);
  const toggle = useRef<HTMLButtonElement>(null);
  const feedback = useRef<HTMLParagraphElement>(null);
  useEffect(() => { feedback.current?.focus({ preventScroll: true }); }, [answer.answerRevision]);
  const groups = expanded ? answer.senses : answer.senses.slice(0, 3);
  const pass = answer.provisionalResult === 'PASS';
  const { selectedText, correctText } = answer.feedback;
  const Icon = pass ? Check : X;
  const label = correctText
    ? (pass ? '回答正确' : selectedText ? '回答未通过' : '已查看释义 · 本题未通过')
    : (pass ? '认识 · 核对释义' : '未通过 · 查看释义');
  return <div className="feedback">
    <div role="status" className={'judgment ' + (pass ? 'success' : 'failure')}>
      <p ref={feedback} tabIndex={-1} className="judgment-label"><Icon size={18} aria-hidden />{label}</p>
      {selectedText && !pass && <p><strong>你的选择</strong>{selectedText}</p>}
      {correctText && pass && <p>{correctText}</p>}
    </div>
    {correctText && !pass && <p className="judgment success"><strong>正确答案</strong>{correctText}</p>}
    <section className="definitions" aria-label="单词释义">
      <div className="sense-list">{groups.map((sense, index) => <div className="sense" key={index}>
        <span lang="en">{displayPos(sense.pos, null)}</span><p>{sense.text}</p>
      </div>)}</div>
      {answer.senses.length > 3 && <button type="button" ref={toggle} className="inline-button" aria-expanded={expanded} onClick={() => {
        setExpanded(!expanded);
        if (expanded) requestAnimationFrame(() => toggle.current?.scrollIntoView({ block: 'nearest' }));
      }}>{expanded ? '收起释义' : '更多释义（剩余' + (answer.senses.length - 3) + '组）'}</button>}
    </section>
    {answer.examples.length > 0 && <section className="examples">
      <h2>原文例句</h2>
      {answer.examples.map(example => <div className="example" key={example.exampleId}>
        <FavoriteExample favoriteId={answer.favoriteId} onRefresh={refresh}
          example={{ ...example, id: example.exampleId, bookTitle: example.bookTitle ?? '' }} />
      </div>)}
    </section>}
  </div>;
}
