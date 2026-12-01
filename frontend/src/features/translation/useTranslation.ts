import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../lib/api';
import { translate } from './api';
import { retryMode, type TranslationResult, type TranslationTarget } from './model';
export function useTranslation(target: TranslationTarget) {
  const targetKey = JSON.stringify(target);
  const [state, setState] = useState<{ phase: 'idle' | 'pending' | 'ready' | 'error'; result?: TranslationResult; message?: string; code?: string; mode?: ReturnType<typeof retryMode>; until?: number }>({ phase: 'idle' });
  const current = useRef({ key: '', targetKey, generation: 0, controller: null as AbortController | null, busy: false });
  useEffect(() => {
    const value = current.current; value.controller?.abort(); value.generation++; value.key = ''; value.busy = false; value.targetKey = targetKey; setState({ phase: 'idle' });
    return () => { value.controller?.abort(); value.generation++; value.busy = false; };
  }, [targetKey]);
  async function run(newAttempt = false) {
    const value = current.current;
    if (value.busy || value.targetKey !== targetKey || (state.until && Date.now() < state.until)) return;
    if (newAttempt || !value.key) value.key = crypto.randomUUID();
    const generation = ++value.generation; const controller = new AbortController(); value.controller = controller; value.busy = true;
    setState({ phase: 'pending' });
    try { const result = await translate(target, value.key, controller.signal); if (!controller.signal.aborted && generation === value.generation) setState({ phase: 'ready', result }); }
    catch (caught) {
      if (controller.signal.aborted || generation !== value.generation) return;
      const error = caught instanceof ApiError ? caught : new ApiError(0, 'NETWORK_ERROR', '翻译连接中断');
      setState({ phase: 'error', message: error.message, code: error.code, mode: retryMode(error.code), until: error.retryAfter ? Date.now() + error.retryAfter * 1000 : undefined });
    } finally { if (generation === value.generation) value.busy = false; }
  }
  return { ...(current.current.targetKey === targetKey ? state : { phase: 'idle' as const }), run };
}
