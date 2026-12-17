import { ArrowRight } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';

import { UUID } from '../../app/routes';
import { object } from '../../lib/http';
import { reviewApi, type Group, type Home, type Kind, type Operation, type Prompt as Question, type Revealed } from './api';
import { homeKind, studyPath, type Resolution } from './controller';
import { Feedback, Prompt, WordHead } from './Exercise';
import { issueText, Notice, startMessage, startReview } from './ReviewHome';
import { useReview, useReviewWork } from './ReviewSession';
import { SourcePicker } from './SourcePicker';
import { StudyHeader } from './StudyHeader';

type Action = 'SELECT_OPTION' | 'SHOW_ANSWER' | 'KNOW' | 'DONT_KNOW';
type GroupOperation = 'PAUSE' | 'RESUME' | 'RETRY' | 'SELECT' | 'PUBLISH';

export function ReviewStudy({ kind }: { kind: Kind }) {
  const controller = useReview();
  const navigate = useNavigate();
  const location = useLocation();
  const entry = useRef(object(location.state) ? location.state : {});
  const { run, busy, error } = useReviewWork();
  const [group, setGroup] = useState<Group | null>(null);
  const [home, setHome] = useState<Home | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [hideExercise, setHideExercise] = useState(false);
  const [autoAudio, setAutoAudio] = useState<boolean>();
  const [note, setNote] = useState<string | null>(null);
  const bodyRef = useRef<HTMLDivElement>(null);

  const pending = controller.pending(kind);
  const saved = controller.savedGroup(kind);
  const exercise = hideExercise ? null : group?.exercise ?? null;
  const answer = exercise?.state === 'REVEALED' ? exercise : null;
  const prompt = exercise?.state === 'UNANSWERED' ? exercise : null;

  async function fetchGroup(id: string, signal: AbortSignal) {
    const latest = await reviewApi.group(id, signal);
    return showGroup(latest, signal);
  }

  function showGroup(latest: Group, signal: AbortSignal) {
    signal.throwIfAborted();
    if (latest.kind !== kind) throw new Error('Review kind changed');
    setGroup(latest);
    setHideExercise(false);
    if (latest.status === 'TERMINAL' && !controller.pending(kind)) {
      const saved = controller.savedGroup(kind) === latest.groupId;
      controller.clearSaved(kind);
      void navigate('/review/summary/' + latest.groupId, { replace: true, state: { saved } });
    } else if (latest.exercise && !controller.pending(kind)) {
      controller.clearSaved(kind);
    }
    return latest;
  }

  function groupCommand(current: Group, operation: GroupOperation, signal: AbortSignal) {
    const fields: Record<string, string> = operation === 'PUBLISH'
      ? { slotRevision: current.slot?.slotRevision ?? '0' }
      : { expectedGroupRevision: current.groupRevision };
    return controller.execute(kind, { operation, target: current.groupId, groupId: current.groupId,
      body: fields }, signal);
  }

  async function afterWrite(result: Resolution, signal: AbortSignal) {
    if (result.state !== 'confirmed' || !result.original.groupId) return null;
    if (result.original.operation === 'START') {
      entry.current = { groupId: result.original.groupId };
      void navigate(studyPath(kind), { replace: true, state: entry.current });
    }
    if (result.original.operation === 'SUBMIT') setHideExercise(true);
    return result.current && 'groupId' in result.current ? showGroup(result.current, signal)
      : fetchGroup(result.original.groupId, signal);
  }

  async function prepare(current: Group, signal: AbortSignal) {
    let state = current;
    for (let step = 0; step < 4; step++) {
      if (state.status !== 'ACTIVE' || (state.nextAction !== 'SELECT' && state.nextAction !== 'PUBLISH')
        || controller.pending(kind)) return;
      const next = await afterWrite(await groupCommand(state, state.nextAction, signal), signal);
      if (!next) return;
      state = next;
    }
    if (!state.exercise && state.status === 'ACTIVE') setNote('还有题目待准备。');
  }

  async function load(signal: AbortSignal, resume: boolean) {
    setNote(null);
    let latest: Group | null = null;
    if (controller.pending(kind)) {
      const resolution = await controller.recover(kind, false, signal);
      if (resolution.state !== 'confirmed') return;
      latest = await afterWrite(resolution, signal);
      if (latest?.status === 'TERMINAL') return;
    }

    const home = await reviewApi.home(signal);
    signal.throwIfAborted();
    setHome(home);
    setAutoAudio(home.preferences.autoAudio);
    const wanted = entry.current.groupId;
    const id = controller.savedGroup(kind) ?? homeKind(home, kind).activeGroup?.groupId
      ?? (typeof wanted === 'string' && UUID.test(wanted) ? wanted : null);
    if (!latest && id) latest = await fetchGroup(id, signal);
    setLoaded(true);
    if (!latest) return;
    if (latest.status === 'PAUSED' && resume) latest = await afterWrite(await groupCommand(latest, 'RESUME', signal), signal) ?? latest;
    await prepare(latest, signal);
  }

  useEffect(() => {
    void run(signal => load(signal, entry.current.resume === true));
  }, [controller, kind, run]);

  useEffect(() => {
    if (bodyRef.current) bodyRef.current.scrollTop = 0;
  }, [exercise?.exerciseId, exercise?.attemptRevision, exercise?.state]);

  function changeGroup(operation: 'RESUME' | 'RETRY') {
    void run(async signal => {
      if (!group) return;
      setNote(null);
      const latest = await afterWrite(await groupCommand(group, operation, signal), signal);
      if (latest) await prepare(latest, signal);
    });
  }

  function recover() {
    void run(async signal => {
      if (controller.pending(kind)) {
        const resolution = await controller.recover(kind, true, signal);
        const latest = await afterWrite(resolution, signal);
        if (latest) await prepare(latest, signal);
        else if (resolution.state === 'confirmed' && !resolution.original.groupId) {
          if (!group) await load(signal, false);
          setNote(startMessage(resolution));
        }
        return;
      }
      if (!group) { await load(signal, false); return; }
      const latest = await fetchGroup(group.groupId, signal);
      await prepare(latest, signal);
    });
  }

  function switchSources(keys: string) {
    if (kind !== 'INITIAL' || !group || group.status === 'TERMINAL' || group.sourceKeys === keys) return;
    void run(async signal => {
      setNote(null);
      const target = await reviewApi.home(signal, keys);
      signal.throwIfAborted();
      setHome(target);
      const active = target.initial.activeGroup;
      if (active?.groupId !== group.groupId || active.groupRevision !== group.groupRevision) {
        if (active) await fetchGroup(active.groupId, signal);
        else await fetchGroup(group.groupId, signal);
        setNote('学习组已变化，请重新选择书籍。');
        return;
      }
      const result = await startReview(controller, target, kind, signal, group.groupId);
      const next = await afterWrite(result, signal);
      if (next) await prepare(next, signal);
      else if (result.state === 'confirmed') setNote(startMessage(result));
    });
  }

  function answerCommand(operation: Extract<Operation, 'REVEAL' | 'CORRECT' | 'REOPEN' | 'SUBMIT'>,
                         item: Question | Revealed, action?: Action, optionId?: string) {
    void run(async signal => {
      setNote(null);
      const body: Record<string, string | null> = { slotRevision: item.slotRevision, attemptRevision: item.attemptRevision };
      if (operation === 'REVEAL') {
        if (!action) return;
        body.action = action;
        if (optionId) body.optionId = optionId;
      } else body.answerRevision = item.answerRevision;
      const outcome = await controller.execute(kind, { operation, target: item.exerciseId, groupId: item.groupId, body }, signal);
      const latest = await afterWrite(outcome, signal);
      if (operation === 'SUBMIT' && latest) await prepare(latest, signal);
    });
  }

  function pause() {
    if (!group || controller.pending(kind) || group.status !== 'ACTIVE') {
      void navigate('/review');
      return;
    }
    void run(async signal => {
      try { await groupCommand(group, 'PAUSE', signal); }
      finally { if (!signal.aborted) void navigate('/review'); }
    });
  }

  function changeAudio(enabled: boolean) {
    void run(async signal => {
      const settings = await reviewApi.settings(signal);
      const outcome = controller.pending('preferences')
        ? await controller.recover('preferences', true, signal)
        : await controller.execute('preferences', { operation: 'PUT_PREFERENCES', target: null, groupId: null,
          body: { expectedUserVersion: settings.userVersion, zoneId: settings.zoneId, autoAudio: enabled } }, signal);
      if (outcome.state === 'confirmed') {
        const latest = outcome.current && 'autoAudio' in outcome.current ? outcome.current : await reviewApi.settings(signal);
        signal.throwIfAborted();
        setAutoAudio(latest.autoAudio);
      }
    });
  }

  const needsCheck = group?.nextAction === 'NEED_RECONCILE';
  const paused = group?.status === 'PAUSED';
  const savedFailure = !!saved && (!!error || !!pending || !exercise);
  const canAnswer = !busy && !pending && !error && !paused && !needsCheck;
  const recovery = !!pending || !!error || needsCheck || (loaded && group && !exercise && !paused);
  const notice = savedFailure && !busy ? '上一题已保存，下一题加载失败。'
    : pending && !busy ? pending.operation === 'SUBMIT' ? '提交结果尚未确认。请核对后继续。' : '上次操作尚未确认。请核对后继续。'
    : error ? issueText(error)
    : needsCheck ? '当前题需重新核对。' : note;
  const progress = group ? { completed: group.progress.C, size: group.progress.N - group.progress.R, blocked: group.progress.B } : undefined;

  return <div className="review-ui"><main className="study" aria-label={kind === 'INITIAL' ? '新词学习' : '旧词复习'}>
    <StudyHeader kind={kind} progress={progress} onExit={pause} exitDisabled={busy} audio={autoAudio}
      audioDisabled={busy} onAudio={autoAudio === undefined ? undefined : changeAudio} />
    {kind === 'INITIAL' && group && group.status !== 'TERMINAL' && home && (home.sources.length > 0 || group.sourceKeys) && (
      <div className="study-sources">
        <SourcePicker home={{ ...home, sourceKeys: group.sourceKeys }} disabled={busy || !!pending || !!error}
          onApply={switchSources} switching />
      </div>
    )}
    {exercise && <WordHead key={exercise.exerciseId} question={exercise} auto={autoAudio === true} />}
    <div className="study-body" ref={bodyRef}>
      <div className="measure">
        {answer && <Feedback key={answer.exerciseId + ':' + answer.attemptRevision} answer={answer}
          refresh={() => void run(async signal => { await fetchGroup(answer.groupId, signal); })} />}
        {prompt && <Prompt question={prompt} choose={id => answerCommand('REVEAL', prompt, 'SELECT_OPTION', id)} disabled={!canAnswer} />}
        {!exercise && !group && <div className="state-panel">
          {loaded && !pending && !error ? <><p>当前没有可继续的学习组。</p><Link to="/review">返回学习首页</Link></>
            : busy ? <p role="status">正在读取学习状态…</p> : null}
        </div>}
      </div>
    </div>
    <footer className="study-footer">
      {notice && <Notice>{notice}</Notice>}
      {controller.pending('preferences') && <button type="button" className="inline-button"
        disabled={busy} onClick={() => changeAudio(autoAudio ?? true)}>核对发音设置</button>}
      <div className="action-row" aria-busy={busy}>
        {busy ? <button type="button" className="button primary next" disabled>
          {pending?.operation === 'SUBMIT' ? '正在提交…' : '正在加载…'}
        </button>
          : recovery ? <button type="button" className="button primary next" onClick={() => {
            if (needsCheck && !error && !pending) changeGroup('RETRY');
            else recover();
          }}>{savedFailure ? '重试加载下一题'
            : pending ? pending.operation === 'SUBMIT' ? '核对提交结果' : '核对上次操作'
            : needsCheck ? '核对后重新准备' : '重试'}</button>
          : paused ? <button type="button" className="button primary next" onClick={() => changeGroup('RESUME')}>继续学习</button>
          : answer ? <>
            {answer.canCorrect && <button type="button" className="button secondary" onClick={() => answerCommand('CORRECT', answer)}>记错了</button>}
            <button type="button" className="button primary next" onClick={() => answerCommand('SUBMIT', answer)}>下一词<ArrowRight size={17} aria-hidden /></button>
            <button type="button" className="inline-button review-reopen" onClick={() => answerCommand('REOPEN', answer)}>重新作答</button>
          </>
          : prompt?.questionType === 'CHOICE' ? <button type="button" className="button text-button reveal" onClick={() => answerCommand('REVEAL', prompt, 'SHOW_ANSWER')}>查看释义</button>
          : prompt ? <>
            <button type="button" className="button secondary" onClick={() => answerCommand('REVEAL', prompt, 'DONT_KNOW')}>不认识</button>
            <button type="button" className="button primary" onClick={() => answerCommand('REVEAL', prompt, 'KNOW')}>认识</button>
          </> : null}
      </div>
    </footer>
  </main></div>;
}
