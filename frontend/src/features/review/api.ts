import { UUID } from '../../app/routes';
import { invalid, object, request } from '../../lib/http';

type Decoder<T> = (value: unknown) => T;
const text = (value: unknown): string => typeof value === 'string' ? value : invalid();
const uuid = (value: unknown): string => typeof value === 'string' && UUID.test(value) ? value.toLowerCase() : invalid();
const version = (value: unknown): string => typeof value === 'string' && /^(0|[1-9][0-9]{0,18})$/.test(value)
  && BigInt(value) <= 9223372036854775807n ? value : invalid();
const count = (value: unknown): number => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : invalid();
const bool = (value: unknown): boolean => typeof value === 'boolean' ? value : invalid();
const time = (value: unknown): string => {
  const result = text(value);
  return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(result) && Number.isFinite(Date.parse(result)) ? result : invalid();
};
const day = (value: unknown): string => /^\d{4}-\d{2}-\d{2}$/.test(text(value)) ? text(value) : invalid();
const choice = <T extends string>(...choices: T[]): Decoder<T> =>
  value => typeof value === 'string' && choices.some(item => item === value) ? value as T : invalid();
const maybe = <T>(decode: Decoder<T>): Decoder<T | null> => value => value === null ? null : decode(value);
const list = <T>(decode: Decoder<T>): Decoder<T[]> => value => Array.isArray(value) ? value.map(decode) : invalid();
const row = <T>(fields: { [K in keyof T]: Decoder<T[K]> }): Decoder<T> => value => {
  if (!object(value)) return invalid();
  return Object.fromEntries(Object.entries<Decoder<unknown>>(fields).map(([field, decode]) => [field, decode(value[field])])) as T;
};

const kind = choice('INITIAL', 'DUE');
const status = choice('ACTIVE', 'PAUSED', 'TERMINAL');
const result = choice('PASS', 'FAIL');
const phase = choice('N1', 'N2', 'N3', 'O1', 'O2', 'O3');
const qtype = choice('CHOICE', 'CONTEXT_RECALL', 'FREE_RECALL', 'FALLBACK_RECALL');
const nextAction = choice('SELECT', 'PUBLISH', 'REVEAL', 'SUBMIT', 'RESUME', 'NEED_RECONCILE', 'SETTLEMENT');
const stamp = { userVersion: version, serverNow: time, learningDate: maybe(day) };
const prefs = { autoAudio: bool, zoneId: maybe(text) };
const preferences = row({ ...stamp, ...prefs });
const sourceKey = (value: unknown) => typeof value === 'string' && /^[0-9a-f]{64}$/.test(value) ? value : invalid();
export function sourceKeys(value: unknown): string {
  if (value === undefined || value === '') return '';
  const parts = text(value).split(',').map(sourceKey);
  if (parts.length > 64 || [...new Set(parts)].sort().join(',') !== value) return invalid();
  return parts.join(',');
}
const sources = list(row({ key: sourceKey, title: text, pending: maybe(count) }));
const active = row({ sourceKeys, groupId: uuid, status: choice('ACTIVE', 'PAUSED'), groupRevision: version });
const homeKind = row({ pending: maybe(count), blocked: maybe(count), unchecked: maybe(count), completedToday: maybe(count), activeGroup: maybe(active) });
export const decodeHome = row({
  ...stamp, zoneId: maybe(text), countsStatus: choice('CONFIRMED', 'PARTIAL_UNKNOWN'),
  sourceKeys, sources: (value: unknown) => value === undefined ? [] : sources(value),
  allInitialPending: (value: unknown) => value === undefined ? null : maybe(count)(value),
  initial: homeKind, due: homeKind, anomalies: row({ unknownDue: count, identity: count }), preferences: row(prefs),
});
const progress = row({ N: count, R: count, C: count, B: maybe(count), P: version, E: version, unknown: count });
const slot = row({ state: choice('EMPTY', 'PREPARING', 'PUBLISHED'), slotRevision: version, taskId: maybe(uuid), exerciseId: maybe(uuid) });
const sense = row({ pos: text, text });
const settlement = row({
  switchedSources: (value: unknown) => value === undefined ? false : bool(value),
  outcome: choice('COMPLETE', 'PARTIAL', 'SYSTEM_BLOCKED', 'INVALID'), endedAt: time, progress,
  members: list(row({ taskId: uuid, position: count, result: choice('DONE', 'BLOCKED', 'REMOVED'), headword: maybe(text), sense: maybe(sense) })),
});
const common = {
  exerciseId: uuid, taskId: uuid, groupId: uuid, favoriteId: uuid, phase, questionType: qtype,
  slotRevision: version, attemptRevision: version, answerRevision: version, headword: maybe(text), ipa: maybe(text),
};
const option = row({ id: uuid, text });
const context = row({ exampleId: uuid, sentence: text, surface: text, start: count, end: count });
const example = row({
  exampleId: uuid, sentence: text, surface: text, wordStart: count, wordEnd: count, bookTitle: maybe(text),
  translation: maybe(row({ text, provider: maybe(text), translatedAt: maybe(time) })),
});
const prompt = row({ ...common, state: choice('UNANSWERED'), options: list(option), context: maybe(context) });
const revealed = row({
  ...common, state: choice('REVEALED'), provisionalResult: result,
  feedback: row({ kind: choice('CHOICE', 'RECALL'), selectedText: maybe(text), correctText: maybe(text) }),
  senses: list(sense), examples: list(example), canCorrect: bool,
});
const matchesRange = (sentence: string, surface: string, start: number, end: number) =>
  surface.length > 0 && start < end && sentence.slice(start, end) === surface;

export function decodeExercise(value: unknown): Exercise {
  if (!object(value)) return invalid();
  if (value.state === 'UNANSWERED') {
    const q = prompt(value);
    const optionCount = q.questionType === 'CHOICE' ? 4 : 0;
    if (q.options.length !== optionCount || new Set(q.options.map(item => item.id)).size !== optionCount
      || (q.questionType === 'CONTEXT_RECALL') !== Boolean(q.context)
      || (q.context ? !matchesRange(q.context.sentence, q.context.surface, q.context.start, q.context.end) : !q.headword)
      || q.answerRevision !== '0' || ['correctOptionId', 'senses', 'examples', 'feedback'].some(key => key in value)) return invalid();
    return q;
  }
  const answer = revealed(value);
  const isChoice = answer.questionType === 'CHOICE';
  if (!answer.headword || !answer.senses.length || answer.examples.length > 3 || answer.answerRevision === '0'
    || (answer.feedback.kind === 'CHOICE') !== isChoice || !!answer.feedback.correctText !== isChoice
    || answer.canCorrect !== (!isChoice && answer.provisionalResult === 'PASS')
    || answer.examples.some(ex => !matchesRange(ex.sentence, ex.surface, ex.wordStart, ex.wordEnd))) return invalid();
  return answer;
}
const groupRow = row({
  ...stamp, groupId: uuid, kind, sourceKeys, status, groupRevision: version, progress,
  slot: maybe(slot), exercise: maybe(decodeExercise), settlement: maybe(settlement), nextAction,
});
export function decodeGroup(value: unknown): Group {
  const group = groupRow(value);
  const { slot, exercise, settlement, progress } = group;
  if (group.status === 'TERMINAL' ? slot || exercise || !settlement : !slot || settlement) return invalid();
  if (progress.R > progress.N || progress.C > progress.N - progress.R || BigInt(progress.E) > BigInt(progress.P)) return invalid();
  if (exercise && (exercise.groupId !== group.groupId || exercise.exerciseId !== slot?.exerciseId
    || exercise.taskId !== slot.taskId || exercise.slotRevision !== slot.slotRevision)) return invalid();
  return group;
}

export const operation = choice('PUT_PREFERENCES', 'START', 'RESUME', 'PAUSE', 'RETRY', 'SELECT', 'PUBLISH', 'REVEAL', 'CORRECT', 'REOPEN', 'SUBMIT');
const confirmation = row({
  requestId: uuid, operation, result: choice('APPLIED', 'REUSED_GROUP', 'REUSED_SLOT', 'REUSED_EXERCISE', 'ALREADY_TERMINAL', 'NO_DUE_WORK', 'BLOCKED_ONLY'),
  confirmedAt: time, userVersion: version, groupId: maybe(uuid), taskId: maybe(uuid), exerciseId: maybe(uuid),
  eventId: maybe(uuid), groupSeq: maybe(version), formalResult: maybe(result), taskCompleted: maybe(bool),
});
function decodeConfirmation(value: unknown) {
  const decoded = confirmation(value);
  const formal = [decoded.eventId, decoded.groupSeq, decoded.formalResult, decoded.taskCompleted];
  if (decoded.operation === 'SUBMIT' ? formal.some(v => v === null) : formal.some(v => v !== null)) return invalid();
  return decoded;
}
const lookup = row({ status: choice('CONFIRMED', 'NOT_FOUND_YET'), confirmation: maybe(decodeConfirmation) });
const issued = row({ confirmation: decodeConfirmation, replayed: bool, current: maybe(v => object(v) && 'groupId' in v ? decodeGroup(v) : preferences(v)), currentUnavailable: bool });
const scanned = row({ confirmation: (value: unknown): null => value === null ? null : invalid(), result: choice('SCAN_MORE'), nextAction: choice('CONTINUE_SCAN'), scanToken: uuid });

export type Kind = ReturnType<typeof kind>;
export type Operation = ReturnType<typeof operation>;
export type Home = ReturnType<typeof decodeHome>;
export type Settings = ReturnType<typeof preferences>;
export type Group = ReturnType<typeof groupRow>;
export type Prompt = ReturnType<typeof prompt>;
export type Revealed = ReturnType<typeof revealed>;
export type Exercise = Prompt | Revealed;
export type Confirmation = ReturnType<typeof confirmation>;
export type Command = {
  requestId: string; operation: Operation; target: string | null; groupId: string | null;
  body: Record<string, string | boolean | null>; scanToken?: string;
};
export type CommandResult = ReturnType<typeof issued> | ReturnType<typeof scanned>;

const path = (command: Command) => {
  const id = command.target;
  switch (command.operation) {
    case 'PUT_PREFERENCES': return '/preferences';
    case 'START': return '/groups/start';
    case 'RESUME': case 'PAUSE': case 'RETRY': case 'SELECT': case 'PUBLISH':
      return '/groups/' + uuid(id) + '/' + command.operation.toLowerCase();
    default:
      return '/exercises/' + uuid(id) + '/' + command.operation.toLowerCase();
  }
};
function within(signal?: AbortSignal, extended = false) {
  const timeout = AbortSignal.timeout(extended ? 75_000 : 20_000);
  return signal ? AbortSignal.any([signal, timeout]) : timeout;
}

export const reviewApi = {
  home: (signal?: AbortSignal, keys = '') => request('/review/home' + (keys ? '?sourceKeys=' + sourceKeys(keys) : ''),
    decodeHome, { signal: within(signal) }),
  settings: (signal?: AbortSignal) => request('/review/preferences', preferences, { signal: within(signal) }),
  group: (groupId: string, signal?: AbortSignal) => request('/review/groups/' + uuid(groupId), decodeGroup, { signal: within(signal) }),
  lookup: (requestId: string, signal?: AbortSignal) => request('/review/requests/' + uuid(requestId), value => {
    const outcome = lookup(value);
    if ((outcome.status === 'CONFIRMED') !== !!outcome.confirmation) return invalid();
    return outcome;
  }, { signal: within(signal) }),
  write: (command: Command, signal?: AbortSignal) => request('/review' + path(command), (value): CommandResult => {
    if (command.operation === 'START' && object(value) && value.result === 'SCAN_MORE') {
      const result = scanned(value);
      if (result.confirmation !== null) return invalid();
      return result;
    }
    return issued(value);
  }, {
    method: command.operation === 'PUT_PREFERENCES' ? 'PUT' : 'POST',
    signal: within(signal, command.operation === 'PUBLISH' || command.operation === 'START'),
    headers: { 'Idempotency-Key': command.requestId },
    body: command.scanToken ? { ...command.body, scanToken: command.scanToken } : command.body,
  }),
};
