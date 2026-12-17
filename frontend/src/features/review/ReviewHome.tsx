import { CircleAlert } from 'lucide-react';
import { useEffect, useState, type FormEvent } from 'react';
import { useNavigate, type NavigateFunction } from 'react-router-dom';

import { ApiError } from '../../lib/api';
import { reviewApi, type Home, type Kind } from './api';
import { homeKind, studyPath, type Resolution, type ReviewController } from './controller';
import { useReview, useReviewBadge, useReviewWork } from './ReviewSession';
import { missingSources, SourcePicker } from './SourcePicker';
import { studyTitle } from './StudyHeader';

const kinds: Kind[] = ['INITIAL', 'DUE'];
const todayLabel = { INITIAL: '今日已学习新词', DUE: '今日已复习旧词' };

export function Notice({ children }: { children: React.ReactNode }) {
  return <p className="notice" role="status"><CircleAlert size={18} aria-hidden />{children}</p>;
}

export function issueText(error: unknown) {
  return error instanceof ApiError ? error.title : '暂时无法读取学习状态，请重试。';
}

export function routeStart(outcome: Resolution, kind: Kind, navigate: NavigateFunction) {
  if (outcome.state !== 'confirmed' || !outcome.original.groupId) return false;
  void navigate(studyPath(kind), { state: { groupId: outcome.original.groupId, resume: true } });
  return true;
}

export function startReview(controller: ReviewController, home: Home, kind: Kind, signal: AbortSignal, replaceGroupId?: string) {
  return controller.execute(kind, { operation: 'START', target: null, groupId: null,
    body: { kind, expectedUserVersion: home.userVersion,
      ...(kind === 'INITIAL' && home.sourceKeys ? { sourceKeys: home.sourceKeys } : {}),
      ...(replaceGroupId ? { replaceGroupId } : {}) } }, signal);
}

export function startMessage(outcome: Resolution | null) {
  if (outcome?.state === 'confirmed') {
    return outcome.original.result === 'BLOCKED_ONLY' ? '当前待办暂不可练，可以在资料可用后重试。'
      : outcome.original.result === 'NO_DUE_WORK' ? '当前没有可建立的学习组。' : null;
  }
  if (outcome?.state === 'scan') return '还有收藏待核验。';
  return null;
}

export function ReviewHome() {
  const controller = useReview();
  const { setCount } = useReviewBadge();
  const navigate = useNavigate();
  const { run, busy, error } = useReviewWork();
  const [home, setHome] = useState<Home | null>(null);
  const [groupProgress, setGroupProgress] = useState<Partial<Record<Kind, { completed: number; size: number }>>>({});
  const [outcome, setOutcome] = useState<Resolution | null>(null);
  const [sourceMessage, setSourceMessage] = useState<string | null>(null);
  const [editing, setEditing] = useState(false);
  const [zoneId, setZoneId] = useState(() => Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC');

  async function readHome(signal: AbortSignal, keys = controller.initialSources()) {
    let latest = await reviewApi.home(signal, keys).catch(failure => {
      if (!signal.aborted) setCount(null);
      throw failure;
    });
    signal.throwIfAborted();
    const fixed = latest.initial.activeGroup?.sourceKeys;
    if (fixed !== undefined && fixed !== latest.sourceKeys) {
      latest = await reviewApi.home(signal, fixed);
      signal.throwIfAborted();
    }
    setHome(latest);
    setCount(latest.due.pending);
    setGroupProgress({});
    const entries = await Promise.all(kinds.map(async kind => {
      const active = homeKind(latest, kind).activeGroup;
      if (!active) return [kind, undefined] as const;
      try {
        const group = await reviewApi.group(active.groupId, signal);
        if (group.status === 'TERMINAL') return [kind, undefined] as const;
        return [kind, { completed: group.progress.C, size: group.progress.N - group.progress.R }] as const;
      } catch { return [kind, undefined] as const; }
    }));
    if (!signal.aborted) setGroupProgress(Object.fromEntries(entries));
    return latest;
  }

  useEffect(() => {
    const refresh = () => {
      if (document.visibilityState === 'visible') void run(async signal => { await readHome(signal); });
    };
    refresh();
    document.addEventListener('visibilitychange', refresh);
    window.addEventListener('focus', refresh);
    return () => {
      document.removeEventListener('visibilitychange', refresh);
      window.removeEventListener('focus', refresh);
      setCount(null);
    };
  }, [run, setCount]);

  function chooseSources(keys: string) {
    if (!home || keys === home.sourceKeys) return;
    void run(async signal => {
      setOutcome(null);
      setSourceMessage(null);
      const active = home.initial.activeGroup;
      if (!active) {
        const latest = await readHome(signal, keys);
        if (!latest.initial.activeGroup && latest.sourceKeys === keys) controller.rememberSources(keys);
        return;
      }

      setSourceMessage('正在切换书籍…');
      try {
        const latest = await reviewApi.home(signal, keys);
        signal.throwIfAborted();
        const current = latest.initial.activeGroup;
        if (current?.groupId !== active.groupId || current.groupRevision !== active.groupRevision) {
          await readHome(signal);
          setSourceMessage('当前学习组已变化，请重新选择书籍。');
          return;
        }
        const switched = await startReview(controller, latest, 'INITIAL', signal, active.groupId);
        signal.throwIfAborted();
        if (switched.state === 'confirmed' && switched.original.groupId) {
          await readHome(signal, keys);
          setSourceMessage(null);
        } else {
          setOutcome(switched);
          setSourceMessage(switched.state === 'confirmed' ? '保留当前学习组。' : null);
        }
      } catch (failure) {
        if (!signal.aborted) setSourceMessage(null);
        throw failure;
      }
    });
  }

  function open(kind: Kind) {
    void run(async signal => {
      setOutcome(null);
      setSourceMessage(null);
      if (controller.pending(kind)) {
        const recovered = await controller.recover(kind, true, signal);
        signal.throwIfAborted();
        if (routeStart(recovered, kind, navigate)) return;
        setOutcome(recovered);
        await readHome(signal);
        return;
      }
      const latest = await readHome(signal, kind === 'INITIAL' && home ? home.sourceKeys : controller.initialSources());
      if (kind === 'INITIAL' && (latest.sourceKeys !== home?.sourceKeys
          || latest.initial.activeGroup?.groupId !== home?.initial.activeGroup?.groupId
          || (!latest.initial.activeGroup && missingSources(latest)))) return;
      const active = homeKind(latest, kind).activeGroup;
      if (active) {
        void navigate(studyPath(kind), { state: { groupId: active.groupId, resume: true } });
        return;
      }
      if (!latest.zoneId) { setEditing(true); return; }
      const started = await startReview(controller, latest, kind, signal);
      signal.throwIfAborted();
      if (!routeStart(started, kind, navigate)) {
        setOutcome(started);
        await readHome(signal);
      }
    });
  }

  function changeZone(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void run(async signal => {
      const settings = await reviewApi.settings(signal);
      const prior = controller.pending('preferences');
      const response = prior ? await controller.recover('preferences', true, signal)
        : await controller.execute('preferences', { operation: 'PUT_PREFERENCES', target: null, groupId: null,
          body: { expectedUserVersion: settings.userVersion, autoAudio: settings.autoAudio, zoneId: zoneId.trim() } }, signal);
      signal.throwIfAborted();
      if (response.state === 'confirmed') setEditing(false);
      await readHome(signal);
    });
  }

  const preferencesPending = Boolean(controller.pending('preferences'));
  const startNotice = startMessage(outcome);
  return <div className="review-ui"><section className="home-main" aria-labelledby="review-title">
    <h1 id="review-title">单词学习</h1>
    <p className="intro">从收藏的单词开始学习与复习。</p>
    {Boolean(error) && <Notice>{issueText(error)}{home && ' 当前显示上次读取的学习状态。'}</Notice>}
    {startNotice && <Notice>{startNotice}</Notice>}
    {sourceMessage && <p className="intro" role="status">{sourceMessage}</p>}
    <dl className="today">{kinds.map(kind => <div key={kind}><dt>{todayLabel[kind]}</dt>
      <dd>{home ? homeKind(home, kind).completedToday ?? '—' : '—'}</dd></div>)}</dl>
    <div className="entries">{kinds.map(kind => {
      const info = home && homeKind(home, kind);
      const pending = controller.pending(kind);
      const remaining = info?.pending ?? null;
      const initial = kind === 'INITIAL';
      const word = initial ? '学习' : '复习';
      const progress = groupProgress[kind];
      const dueUnknown = !initial && (home?.anomalies.unknownDue ?? 0) > 0;
      const empty = remaining === 0 && !info?.activeGroup && !dueUnknown && !pending;
      const lost = initial && home && !info?.activeGroup && !pending && missingSources(home);
      const waiting = pending?.operation !== undefined && pending.operation !== 'START';
      return <section className="entry" key={kind}>
        <div className="entry-heading">
          <h2>{studyTitle[kind]}</h2>
          {initial && home && (home.sources.length > 0 || home.sourceKeys)
            ? <SourcePicker home={home} disabled={busy || !!pending} onApply={chooseSources} switching={!!info?.activeGroup} />
            : !initial && <span>全部书籍 · 已到期</span>}
        </div>
        <p className="entry-count"><strong>{remaining ?? '—'}</strong><span>词待{word}</span></p>
        <div className="entry-notes">
          {!info && <p>{busy ? '正在读取学习状态…' : '学习状态暂时无法读取'}</p>}
          {pending && <p className="warn-text">{pending.scanToken ? '还有收藏待核验。' : '有一次操作尚未确认。'}</p>}
          {lost && <p className="warn-text">部分来源已移除，请重新选择书籍。</p>}
          {progress && <p>当前组完成 {progress.completed} / {progress.size} 词</p>}
          {!progress && info?.activeGroup && <p>{info.activeGroup.status === 'PAUSED' ? '当前组已暂停' : '有一组正在学习'}</p>}
          {!!info?.blocked && <p className="warn-text">其中 {info.blocked} 词暂不可练</p>}
          {dueUnknown && <p className="warn-text">有 {home?.anomalies.unknownDue} 词到期状态待核对。</p>}
          {!!home?.anomalies.identity && <p className="warn-text">有收藏的学习身份待核对。</p>}
          {empty && <p>{initial ? '暂无待学习单词' : '暂无到期复习'}</p>}
        </div>
        <button type="button" className="button primary" disabled={busy || empty || !!lost}
          onClick={() => {
            if (waiting) void navigate(studyPath(kind), { state: { groupId: pending.groupId, resume: true } });
            else if (!info || dueUnknown && remaining === 0 && !info.activeGroup && !pending) {
              void run(async signal => { await readHome(signal); });
            } else open(kind);
          }}>
          {pending ? (waiting ? '继续并核对' : pending.scanToken ? '继续核验' : '核对开始结果')
            : !info ? (busy ? '正在读取' : '重试')
            : empty ? (initial ? '暂无新词' : '暂无到期旧词')
            : info.activeGroup ? '继续' + word : dueUnknown && remaining === 0 ? '核对' : '开始' + word}
        </button>
      </section>;
    })}</div>
    {home && <>
      {home.zoneId && !editing && !preferencesPending && <button type="button" className="inline-button" onClick={() => {
        setZoneId(home.zoneId ?? zoneId);
        setEditing(true);
      }}>修改学习时区</button>}
      {(!home.zoneId || editing || preferencesPending) && <form className="zone-form" onSubmit={changeZone}>
        <label>学习时区<input value={zoneId} onChange={event => setZoneId(event.target.value)}
          required maxLength={64} autoComplete="off" list="review-timezones" disabled={busy || preferencesPending} /></label>
        <datalist id="review-timezones">{[...new Set([zoneId, 'UTC', ...Intl.supportedValuesOf('timeZone')])].map(zone => <option value={zone} key={zone} />)}</datalist>
        <button type="submit" className="button secondary" disabled={busy}>{preferencesPending ? '核对设置结果' : '确认时区'}</button>
      </form>}
      {!home.zoneId && <p className="intro">确认学习时区后可开始新组。今日统计以当地 04:00 为界。</p>}
    </>}
  </section></div>;
}
