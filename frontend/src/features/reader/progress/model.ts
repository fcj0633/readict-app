import { ApiError } from '../../../lib/api';
import { loadProgress, saveProgress, type ProgressConflict } from '../api';
import type { ReadingAnchor, ReadingProgress } from '../engine/types';

export type ProgressStatus = 'idle' | 'saving' | 'saved' | 'unsynced' | 'conflict';
export interface ProgressState {
  status: ProgressStatus; version: number; anchor: ReadingAnchor | null; ratio: number; dirty: boolean;
  error?: string; conflict?: { currentVersion: number; serverProgress: ReadingProgress | null };
}
export interface ProgressApi {
  load(bookId: string, signal?: AbortSignal): Promise<{ progress: ReadingProgress | null }>;
  save(bookId: string, body: { expectedVersion: number; requestId: string; anchor: ReadingAnchor },
    signal?: AbortSignal, options?: { keepalive?: boolean }): Promise<ReadingProgress>;
}
interface Pending { anchor: ReadingAnchor; expectedVersion: number; requestId: string }
interface LocalPosition { version: number; latest: ReadingAnchor; pending: Pending | null }
const DEBOUNCE_MS = 1000;
const MIN_INTERVAL_MS = 5000;
const samePosition = (a: ReadingAnchor, b: ReadingAnchor) => a.cfi === b.cfi && a.spineHref === b.spineHref
  && a.artifactId === b.artifactId && a.artifactHash === b.artifactHash && a.pipelineVersion === b.pipelineVersion;

export class ProgressSaver {
  state: ProgressState = { status: 'idle', version: 0, anchor: null, ratio: 0, dirty: false };
  private timer: ReturnType<typeof setTimeout> | undefined;
  private lastSentAt = 0;
  private pending: Pending | null = null;
  private latest: ReadingAnchor | null = null;
  private flight: Promise<void> | null = null;
  private disposed = false;
  private readonly key: string;

  constructor(private readonly bookId: string, private readonly artifactId: string, userId: string,
    private readonly emit: (state: ProgressState) => void,
    private readonly api: ProgressApi = { load: loadProgress, save: saveProgress }) {
    this.key = `readict:progress:v1:${userId}:${bookId}:${artifactId}`;
  }
  private commit(state: ProgressState): void { this.state = state; if (!this.disposed) this.emit(state); }

  initialize(progress: ReadingProgress | null): void {
    const version = progress?.version ?? 0;
    this.state = { status: progress ? 'saved' : 'idle', version, anchor: progress?.anchor ?? null,
      ratio: progress?.progressRatio ?? 0, dirty: false };
    this.latest = progress?.anchor ?? null;
    const local = this.readLocal();
    if (local && (!progress || (local.latest.artifactHash === progress.anchor.artifactHash
      && local.latest.pipelineVersion === progress.anchor.pipelineVersion))) {
      this.latest = local.latest; this.pending = local.pending;
      this.state = { ...this.state, anchor: local.latest, dirty: true, status: 'unsynced' };
      // An immutable pending request can be replayed to resolve a lost acknowledgement.
      // Without one, a newer server version must be resolved explicitly by the reader.
      if (!local.pending && local.version < version && progress && !samePosition(local.latest, progress.anchor)) {
        this.state = { ...this.state, status: 'conflict', error: '阅读位置已在其他窗口更新',
          conflict: { currentVersion: version, serverProgress: progress } };
      }
    }
    this.commit(this.state);
    if (this.state.dirty) this.persist();
  }
  get currentVersion(): number { return this.state.version; }
  get currentAnchor(): ReadingAnchor | null { return this.state.anchor; }

  update(anchor: ReadingAnchor): void {
    if (this.disposed) return;
    if (this.latest && samePosition(this.latest, anchor)) return;
    this.latest = anchor;
    this.commit({ ...this.state, anchor, dirty: true,
      status: this.state.status === 'conflict' ? 'conflict' : 'saving' });
    this.persist();
    if (this.state.status === 'conflict') return;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => { void this.flush(); }, Math.max(DEBOUNCE_MS, MIN_INTERVAL_MS - (Date.now() - this.lastSentAt)));
  }

  /** All callers join the same drain, including navigation while an earlier save is in flight. */
  flush(keepalive = false): Promise<void> {
    clearTimeout(this.timer);
    if (this.flight) return this.flight;
    if (this.disposed || this.state.status === 'conflict' || !this.state.dirty) return Promise.resolve();
    this.flight = this.drain(keepalive).finally(() => { this.flight = null; });
    return this.flight;
  }
  private async drain(keepalive: boolean): Promise<void> {
    while (!this.disposed && this.state.dirty && this.state.status !== 'conflict') {
      const anchor = this.latest ?? this.state.anchor;
      if (!anchor) return;
      this.pending ??= { anchor, expectedVersion: this.state.version, requestId: crypto.randomUUID() };
      const request = this.pending;
      this.persist();
      this.commit({ ...this.state, status: 'saving', error: undefined });
      try {
        const value = await this.api.save(this.bookId, request, undefined, { keepalive });
        this.pending = null;
        this.lastSentAt = Date.now();
        const latest = this.latest ?? anchor;
        const dirty = !samePosition(latest, value.anchor);
        this.commit({ status: dirty ? 'saving' : 'saved', version: value.version,
          anchor: latest, ratio: value.progressRatio, dirty });
        this.persist();
      } catch (error) {
        if (isConflict(error)) {
          this.commit({ ...this.state, status: 'conflict', error: '阅读位置已在其他窗口更新',
            conflict: { currentVersion: error.currentVersion, serverProgress: error.serverProgress } });
        } else {
          this.commit({ ...this.state, status: 'unsynced', error: error instanceof ApiError && error.code === 'IDEMPOTENCY_KEY_REUSED'
            ? '保存请求冲突，请刷新页面后重试' : '尚未同步，请检查连接后重试' });
        }
        this.persist();
        return;
      }
    }
  }
  retry(): void { void this.flush(); }
  resolveServer(): void {
    const server = this.state.conflict?.serverProgress ?? null;
    this.pending = null; this.latest = server?.anchor ?? null;
    this.commit({ status: 'saved', version: server?.version ?? this.state.version,
      anchor: server?.anchor ?? null, ratio: server?.progressRatio ?? 0, dirty: false });
    this.persist();
  }
  async resolveKeepLocal(): Promise<void> {
    const conflict = this.state.conflict;
    if (!conflict || !this.state.anchor) return;
    this.latest = this.state.anchor;
    this.pending = { anchor: this.latest, expectedVersion: conflict.currentVersion, requestId: crypto.randomUUID() };
    this.commit({ ...this.state, status: 'unsynced', version: conflict.currentVersion, conflict: undefined, dirty: true });
    this.persist();
    await this.flush();
  }
  dispose(): void {
    this.persist(); this.disposed = true; clearTimeout(this.timer);
    // Let submitted writes finish; their immutable request remains replayable after unmount.
  }
  private readLocal(): LocalPosition | null {
    try {
      const raw = globalThis.localStorage?.getItem(this.key);
      if (!raw) return null;
      const value = JSON.parse(raw) as Partial<LocalPosition & Pending>;
      const latest = value.latest ?? value.anchor;
      const pending = value.latest ? value.pending ?? null : value.anchor ? value as Pending : null;
      const version = value.version ?? value.expectedVersion;
      const valid = (a: ReadingAnchor | undefined) => a && a.artifactId === this.artifactId
        && typeof a.cfi === 'string' && a.cfi.length > 0 && typeof a.spineHref === 'string'
        && typeof a.artifactHash === 'string' && typeof a.pipelineVersion === 'string';
      if (!valid(latest) || typeof version !== 'number' || !Number.isSafeInteger(version) || version < 0) return null;
      if (pending && (!valid(pending.anchor) || !Number.isSafeInteger(pending.expectedVersion)
        || pending.expectedVersion < 0 || typeof pending.requestId !== 'string')) return null;
      return { latest: latest!, pending, version };
    } catch { return null; }
  }
  private persist(): void {
    if (this.disposed) return;
    try {
      if (this.state.dirty && this.latest) globalThis.localStorage?.setItem(this.key,
        JSON.stringify({ version: this.state.version, latest: this.latest, pending: this.pending } satisfies LocalPosition));
      else globalThis.localStorage?.removeItem(this.key);
    } catch { /* Keep server saving available when local storage is unavailable. */ }
  }
}
function isConflict(error: unknown): error is ProgressConflict {
  return error instanceof Error && typeof (error as ProgressConflict).currentVersion === 'number';
}
