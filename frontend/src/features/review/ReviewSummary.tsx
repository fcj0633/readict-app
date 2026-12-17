import { Check } from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';

import { UUID } from '../../app/routes';
import { displayPos } from '../dictionary/sense-groups';
import { reviewApi, type Group, type Home } from './api';
import { homeKind, studyPath, type Resolution } from './controller';
import { issueText, Notice, routeStart, startMessage, startReview } from './ReviewHome';
import { useReview, useReviewWork } from './ReviewSession';
import { missingSources, sourceLabel } from './SourcePicker';
import { StudyHeader, studyTitle } from './StudyHeader';

const titles = {
  PARTIAL: '本组部分完成', SYSTEM_BLOCKED: '本组资料或计划暂不可用', INVALID: '本组已失效',
};
const memberStatus = { DONE: '已完成', BLOCKED: '暂缓', REMOVED: '已移除' };
export function ReviewSummaryRoute() {
  const { groupId = '' } = useParams();
  return UUID.test(groupId) ? <Summary key={groupId} id={groupId} /> : <div className="route-feedback">
    <h1>学习结算地址无效</h1><Link to="/review">返回学习首页</Link>
  </div>;
}

function Summary({ id }: { id: string }) {
  const controller = useReview();
  const navigate = useNavigate();
  const previouslySaved = useLocation().state?.saved === true;
  const { run, busy, error } = useReviewWork();
  const [group, setGroup] = useState<Group | null>(null);
  const [home, setHome] = useState<Home | null>(null);
  const [outcome, setOutcome] = useState<Resolution | null>(null);
  const result = group?.settlement;
  const kind = group?.kind;
  const info = kind && home ? homeKind(home, kind) : null;
  const end = () => void navigate('/review');

  async function load(signal: AbortSignal) {
    const group = await reviewApi.group(id, signal);
    signal.throwIfAborted();
    setGroup(group);
    const latest = await reviewApi.home(signal, group.sourceKeys);
    signal.throwIfAborted();
    setHome(latest);
  }

  useEffect(() => { void run(load); }, [id, run]);

  function again() {
    if (!kind) return;
    void run(async signal => {
      if (controller.pending(kind)) {
        const recovered = await controller.recover(kind, true, signal);
        if (!routeStart(recovered, kind, navigate)) setOutcome(recovered);
        return;
      }
      const latest = await reviewApi.home(signal, group?.sourceKeys);
      signal.throwIfAborted();
      setHome(latest);
      if (!latest.zoneId) { end(); return; }
      const active = homeKind(latest, kind).activeGroup;
      if (kind === 'INITIAL' && (latest.sourceKeys !== group?.sourceKeys || missingSources(latest)
          || (active && active.sourceKeys !== latest.sourceKeys))) { end(); return; }
      if (active) {
        void navigate(studyPath(kind), { state: { groupId: active.groupId, resume: true } });
        return;
      }
      const started = await startReview(controller, latest, kind, signal);
      if (!routeStart(started, kind, navigate)) setOutcome(started);
    });
  }

  const note = startMessage(outcome);
  const pendingStart = kind ? controller.pending(kind) : null;
  const scopeChanged = kind === 'INITIAL' && home && (missingSources(home) || home.sourceKeys !== group?.sourceKeys
    || !!info?.activeGroup && info.activeGroup.sourceKeys !== home.sourceKeys);
  const canContinue = !!(pendingStart || (!scopeChanged && result && result.outcome !== 'INVALID'
    && (result.outcome === 'SYSTEM_BLOCKED' || (info?.pending ?? 0) > 0 || info?.activeGroup)));
  return <div className="review-ui"><div className="summary-shell">
    <StudyHeader onExit={end} />
    <main className="summary">
      {result && kind ? <>
        <h1>{result.switchedSources ? '已切换学习书籍' : result.outcome === 'COMPLETE' ? <><Check size={24} className="done-icon" aria-hidden />本组{studyTitle[kind]}完成</>
          : titles[result.outcome]}</h1>
        {kind === 'INITIAL' && home && group && <p className="summary-source">
          {sourceLabel(group.sourceKeys, home.sources)}
          {scopeChanged && ' · 来源或当前组已变化，请返回首页核对'}
        </p>}
        {result.switchedSources ? <p className="summary-note">已完成 {result.progress.C} 词，已提交的练习进度已保留。</p>
          : result.outcome === 'INVALID' ? <p className="summary-note">原 {result.progress.R} 词均已取消收藏。</p>
          : <>
            <dl className="summary-stats">
              <div><dt>完成单词</dt><dd>{result.progress.C}<small> / {result.progress.N - result.progress.R}</small></dd></div>
              <div><dt>练习次数</dt><dd>{result.progress.P}</dd></div>
              <div><dt>未通过次数</dt><dd>{result.progress.E}</dd></div>
            </dl>
            {!!result.progress.B && <Notice>{result.progress.B} 词暂不可练，资料或计划恢复后可以继续。</Notice>}
            {result.progress.R > 0 && <p className="summary-note">本组原 {result.progress.N} 词，已移除 {result.progress.R} 词。</p>}
          </>}
        <ul className="members" aria-label="本组单词">{result.members.map(member => <li key={member.taskId}>
          <span className="member-word" lang={member.headword ? 'en' : undefined}>{member.headword ?? '词条已不可查看'}</span>
          <span className="member-meaning">{member.sense && <><small lang="en">{displayPos(member.sense.pos, null)}</small>{member.sense.text}</>}</span>
          <span className={'member-status ' + member.result.toLowerCase()}>
            {result.switchedSources && member.result === 'REMOVED' && member.headword ? '待继续' : memberStatus[member.result]}
          </span>
        </li>)}</ul>
        {Boolean(error) && <Notice>{issueText(error)}</Notice>}
        {controller.pending(kind) && <Notice>开始下一组的结果尚待核对。</Notice>}
        {note && <Notice>{note}</Notice>}
        {!info?.activeGroup && info?.pending === 0 && result.outcome !== 'INVALID' && <p className="summary-note">
          {kind === 'INITIAL' ? '暂无待学习单词。' : (home?.anomalies.unknownDue ?? 0) > 0 ? '仍有复习计划待核对。' : '暂无到期复习。'}
        </p>}
        <div className="summary-actions">
          <button type="button" className={'button ' + (canContinue ? 'secondary' : 'primary')} onClick={end}>
            {result.outcome === 'INVALID' ? '返回学习首页' : '结束学习'}
          </button>
          {canContinue && <button type="button" className="button primary"
            disabled={busy} onClick={again}>{pendingStart ? '核对结果'
              : result.outcome === 'SYSTEM_BLOCKED' ? '重试' : kind === 'INITIAL' ? '再学一组' : '再复习一组'}</button>}
        </div>
      </> : error ? <>
        <h1>本组结果暂无法读取</h1><Notice>{previouslySaved ? '最后一题已保存，请重试读取本组结果。' : issueText(error)}</Notice>
        <div className="summary-actions"><button type="button" className="button primary" onClick={() => void run(load)}>重试读取</button></div>
      </> : group ? <>
        <h1>本组仍在学习</h1><Link to={studyPath(group.kind)}>返回当前学习组</Link>
      </> : <p role="status">正在读取学习结果…</p>}
    </main>
  </div></div>;
}
