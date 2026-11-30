import { displayPos, type SenseGroup } from './sense-groups';

export function SenseGroups({ groups, empty = '暂无释义', numbered = false, startIndex = 0, previousPos }: {
  groups: SenseGroup[]; empty?: string; numbered?: boolean; startIndex?: number; previousPos?: string;
}) {
  if (!groups.length) return <p className="dictionary-sense-empty">{empty}</p>;
  return <div className="dictionary-senses">
    {groups.map((group, index) => {
      const pos = displayPos(group.pos, group.rawPos);
      const previous = index ? displayPos(groups[index - 1]!.pos, groups[index - 1]!.rawPos) : previousPos;
      return <div className={`dictionary-sense${previous === pos ? ' dictionary-sense-continuation' : ''}`} key={group.senseId}>
        <span className="dictionary-pos">{previous === pos ? <span className="dictionary-sr-only">{pos}</span> : pos}</span>
        <p>{numbered && <span className="dictionary-sense-number" aria-hidden="true">{startIndex + index + 1}.</span>}<span className="dictionary-definition">{group.zh}</span></p>
      </div>;
    })}
  </div>;
}
