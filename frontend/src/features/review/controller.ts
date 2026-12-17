import { UUID } from '../../app/routes';
import { ApiError } from '../../lib/api';
import { invalid, object } from '../../lib/http';
import { operation, reviewApi, sourceKeys, type Command, type Confirmation, type Group, type Kind, type Settings } from './api';

export type Scope = Kind | 'preferences';
type StoragePort = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;
type Transport = Pick<typeof reviewApi, 'lookup' | 'write'>;
export type Resolution =
  | { state: 'confirmed'; original: Confirmation; current: Group | Settings | null }
  | { state: 'scan' }
  | { state: 'unknown' }
  | { state: 'idle' };

const explicitRejections = new Set([
  'INVALID_REQUEST', 'UNSUPPORTED_MEDIA_TYPE', 'REVIEW_RESOURCE_NOT_FOUND', 'REVIEW_STATE_STALE',
  'EXERCISE_ALREADY_CONFIRMED', 'IDEMPOTENCY_KEY_REUSED', 'REVIEW_GROUP_PAUSED', 'REVIEW_SCAN_EXPIRED',
  'REVIEW_SCOPE_CONFLICT', 'REVIEW_SOURCE_UNAVAILABLE', 'REVIEW_ZONE_REQUIRED', 'REVIEW_MATERIAL_CHANGED',
]);

export function rejected(error: unknown): boolean {
  return error instanceof ApiError && error.status >= 400 && error.status < 500 && explicitRejections.has(error.code);
}

const knownFields = new Set(['kind', 'expectedUserVersion', 'expectedGroupRevision', 'autoAudio', 'zoneId',
  'slotRevision', 'attemptRevision', 'answerRevision', 'action', 'optionId']);
const isId = (id: unknown): id is string => typeof id === 'string' && UUID.test(id);

function readCommand(raw: string, scope: Scope): Command | null {
  try {
    const value: unknown = JSON.parse(raw);
    if (!object(value) || !isId(value.requestId) || !object(value.body)) return null;
    const op = operation(value.operation);
    if ((op === 'PUT_PREFERENCES') !== (scope === 'preferences')
      || (op === 'START' && value.body.kind !== scope)
      || (op === 'START' || op === 'PUT_PREFERENCES' ? value.target !== null : !isId(value.target))
      || (value.groupId !== null && !isId(value.groupId))
      || (value.scanToken !== undefined && (op !== 'START' || !isId(value.scanToken)))) return null;
    const body: Command['body'] = {};
    for (const [key, field] of Object.entries(value.body)) {
      if (key === 'replaceGroupId' && (op !== 'START' || scope !== 'INITIAL' || !isId(field))) return null;
      if (key === 'sourceKeys') {
        if (op !== 'START' || scope !== 'INITIAL' || !sourceKeys(field)) return null;
        body[key] = sourceKeys(field);
        continue;
      }
      if ((key !== 'replaceGroupId' && !knownFields.has(key)) || (field !== null && typeof field !== 'string' && typeof field !== 'boolean')
        || (typeof field === 'string' && field.length > 100)) return null;
      body[key] = field;
    }
    return { requestId: value.requestId, operation: op, target: value.target as string | null,
      groupId: value.groupId, body, ...(typeof value.scanToken === 'string' ? { scanToken: value.scanToken } : {}) };
  } catch {
    return null;
  }
}

export class ReviewController {
  private readonly memory = new Map<string, string | null>();

  constructor(private readonly account: string, private readonly storage: StoragePort | null,
              private readonly api: Transport = reviewApi, private readonly newKey = () => crypto.randomUUID()) {}

  private key(name: string) { return 'readict:review:' + this.account + ':' + name; }

  private read(name: string) {
    const key = this.key(name);
    if (this.memory.has(key)) return this.memory.get(key) ?? null;
    try { return this.storage?.getItem(key) ?? null; } catch { return null; }
  }

  private put(name: string, value: string | null) {
    const key = this.key(name);
    this.memory.set(key, value);
    try {
      if (value === null) this.storage?.removeItem(key);
      else this.storage?.setItem(key, value);
    } catch { /* The mounted session still retains its pending identity. */ }
  }

  private selection?: string;

  initialSources() {
    if (this.selection !== undefined) return this.selection;
    try { return sourceKeys(localStorage.getItem(this.key('sources')) ?? ''); }
    catch { return ''; }
  }

  rememberSources(keys: string) {
    this.selection = sourceKeys(keys);
    try { localStorage.setItem(this.key('sources'), keys); } catch { /* Keep the in-memory selection. */ }
  }

  pending(scope: Scope) {
    const raw = this.read(scope);
    return raw ? readCommand(raw, scope) : null;
  }

  savedGroup(kind: Kind) {
    const value = this.read('saved:' + kind);
    return isId(value) ? value : null;
  }

  clearSaved(kind: Kind) { this.put('saved:' + kind, null); }

  firstAudio(exerciseId: string) {
    const raw = this.read('audio') ?? '';
    const attempts = raw.split(',').filter(isId);
    if (attempts.includes(exerciseId)) return false;
    this.put('audio', [...attempts.slice(-199), exerciseId].join(','));
    return true;
  }

  async execute(scope: Scope, draft: Omit<Command, 'requestId'>, signal: AbortSignal): Promise<Resolution> {
    signal.throwIfAborted();
    if (this.pending(scope)) return { state: 'unknown' };
    const command = { ...draft, requestId: this.newKey() };
    this.put(scope, JSON.stringify(command));
    return this.send(scope, command, signal);
  }

  async recover(scope: Scope, retry: boolean, signal: AbortSignal): Promise<Resolution> {
    const command = this.pending(scope);
    if (!command) return { state: 'idle' };
    const reply = await this.api.lookup(command.requestId, signal);
    signal.throwIfAborted();
    if (reply.confirmation) return this.confirm(scope, command, reply.confirmation, null);
    if (retry) return this.send(scope, command, signal);
    return { state: command.scanToken ? 'scan' : 'unknown' };
  }

  private async send(scope: Scope, command: Command, signal: AbortSignal): Promise<Resolution> {
    try {
      const reply = await this.api.write(command, signal);
      signal.throwIfAborted();
      if (reply.confirmation === null) {
        this.put(scope, JSON.stringify({ ...command, scanToken: reply.scanToken }));
        return { state: 'scan' };
      }
      return this.confirm(scope, command, reply.confirmation, reply.current);
    } catch (error) {
      if (!signal.aborted && rejected(error) && this.pending(scope)?.requestId === command.requestId) this.put(scope, null);
      throw error;
    }
  }

  private confirm(scope: Scope, command: Command, original: Confirmation, current: Group | Settings | null): Resolution {
    if (original.requestId !== command.requestId || original.operation !== command.operation
      || (command.groupId !== null && command.groupId !== original.groupId)
      || (['REVEAL', 'CORRECT', 'REOPEN', 'SUBMIT'].includes(command.operation) && original.exerciseId !== command.target)
      || (current && 'groupId' in current && current.groupId !== original.groupId)) return invalid();
    if (this.pending(scope)?.requestId === command.requestId) {
      if (scope === 'INITIAL' && command.operation === 'START' && command.body.replaceGroupId && original.groupId) {
        this.rememberSources(sourceKeys(command.body.sourceKeys));
        this.clearSaved(scope);
      }
      if (scope !== 'preferences' && command.operation === 'SUBMIT' && original.groupId) this.put('saved:' + scope, original.groupId);
      this.put(scope, null);
    }
    return { state: 'confirmed', original, current };
  }
}

export const studyPath = (kind: Kind) => kind === 'INITIAL' ? '/review/new' : '/review/due';
export const homeKind = (home: import('./api').Home, kind: Kind) => kind === 'INITIAL' ? home.initial : home.due;
