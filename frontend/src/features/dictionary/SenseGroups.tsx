import { displayPos, type SenseGroup } from './sense-groups';

export function SenseGroups({ groups, empty = '暂无释义' }: {
  groups: SenseGroup[]; empty?: string;
}) {
  if (!groups.length) return <p className="dictionary-sense-empty">{empty}</p>;
  const sections: { pos: string; senses: SenseGroup[] }[] = [];
  for (const group of groups) {
    const pos = displayPos(group.pos, group.rawPos);
    const previous = sections.at(-1);
    if (previous?.pos === pos) previous.senses.push(group);
    else sections.push({ pos, senses: [group] });
  }
  return <div className="dictionary-senses">
    {sections.map(section => <div className="dictionary-pos-group" key={section.senses[0]!.senseId}>
      {section.senses.map(group => <div className="dictionary-sense-group" key={group.senseId}>
        <span className="dictionary-pos">{section.pos}</span>
        <p className="dictionary-sense dictionary-definition">{group.zh}</p>
      </div>)}
    </div>)}
  </div>;
}
