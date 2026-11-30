import { Languages, Loader2 } from 'lucide-react';
import { useEffect, useState, type ReactNode } from 'react';
import type { useTranslation } from './useTranslation';
import { useAuth } from '../auth/AuthProvider';
import './translation.css';
const agreed = new WeakSet<object>();
export function TranslationPanel({ translation, label = '翻译', caption, children }: { translation: ReturnType<typeof useTranslation>; label?: string; caption?: string; children?: ReactNode }) {
  const auth = useAuth(); const [accepted, setAccepted] = useState(() => Boolean(auth.user && agreed.has(auth.user)));
  const [now, setNow] = useState(Date.now());
  useEffect(() => { if (!translation.until) return; const timer = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(timer); }, [translation.until]);
  const remaining = Math.max(0, Math.ceil(((translation.until ?? 0) - now) / 1000));
  const start = (fresh = false) => { if (auth.user) agreed.add(auth.user); setAccepted(true); void translation.run(fresh); };
  const action = <>
    {translation.phase === 'idle' && <button type="button" className="translation-trigger" onClick={() => start()}><Languages size={15} aria-hidden="true" />{label}</button>}
    {translation.phase === 'pending' && <span className="translation-pending" role="status"><Loader2 size={15} className="dictionary-spin" aria-hidden="true" />正在翻译…</span>}
  </>;
  return <div className={`translation-panel${caption ? ' translation-panel-context' : ''}`} aria-busy={translation.phase === 'pending'}>
    {caption && <div className="translation-heading"><span>{caption}</span>{action}</div>}
    {children}
    {!caption && <div className="translation-action-row">{action}</div>}
    {!accepted && <p className="translation-notice">所选英文将发送至阿里云百炼用于翻译。点击翻译即同意本次外部处理。</p>}
    {translation.phase === 'ready' && <div className="translation-result"><p className="translation-text" lang="zh-CN" role="status">{translation.result?.text}</p><small>千问翻译</small></div>}
    {translation.phase === 'error' && <div className="translation-error" role="alert"><p>{translation.message}</p>
      {translation.mode === 'confirm' && <p>上次结果未确认或已过期，重新翻译可能再次计费。</p>}
      {translation.mode !== 'none' && <button type="button" className="translation-trigger" disabled={remaining > 0} onClick={() => start(translation.mode === 'new' || translation.mode === 'confirm')}>
        {remaining > 0 ? `${remaining} 秒后重试` : translation.mode === 'same' ? '查询上次结果' : translation.mode === 'confirm' ? '确认重新翻译' : '重试翻译'}
      </button>}
    </div>}
  </div>;
}
