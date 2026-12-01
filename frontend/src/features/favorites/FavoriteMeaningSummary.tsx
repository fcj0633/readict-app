import { displayPos, type SenseGroup } from '../dictionary/sense-groups';

export function FavoriteMeaningSummary({ groups }: { groups: SenseGroup[] }) {
  if (!groups.length) return <span className="favorite-summary">暂无释义</span>;
  return <span className="favorite-summary">{groups.slice(0, 2).map((group, index, visible) => <span key={group.senseId}>
    <i>{displayPos(group.pos, group.rawPos)}</i>{displayPos(group.pos, group.rawPos) && ' '}{group.zh}
    {index < visible.length - 1 && (/[；;。.!?！？]\s*$/.test(group.zh) ? ' ' : '；')}
  </span>)}</span>;
}
