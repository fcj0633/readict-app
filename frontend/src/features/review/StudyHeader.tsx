import { ArrowLeft, SlidersHorizontal } from 'lucide-react';
import { useEffect, useId, useRef, useState } from 'react';
import type { Kind } from './api';

export const studyTitle = { INITIAL: '新词学习', DUE: '旧词复习' };

export function StudyHeader({ kind, source, onExit, exitDisabled, audio, audioDisabled, onAudio, progress }: {
  kind?: Kind;
  source?: string;
  onExit: () => void;
  exitDisabled?: boolean;
  audio?: boolean;
  audioDisabled?: boolean;
  onAudio?: (enabled: boolean) => void;
  progress?: { completed: number; size: number; blocked: number | null };
}) {
  const [settings, setSettings] = useState(false);
  const popover = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const settingsId = useId();
  useEffect(() => {
    if (!settings) return;
    function closeOutside(event: PointerEvent) {
      if (!popover.current?.contains(event.target as Node) && event.target !== trigger.current && !trigger.current?.contains(event.target as Node)) {
        setSettings(false);
      }
    }
    function onEscape(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setSettings(false);
        trigger.current?.focus();
      }
    }
    document.addEventListener('pointerdown', closeOutside);
    document.addEventListener('keydown', onEscape);
    return () => {
      document.removeEventListener('pointerdown', closeOutside);
      document.removeEventListener('keydown', onEscape);
    };
  }, [settings]);

  return <header className="study-header">
    <div className="study-top">
      <button className="text-button exit-button" disabled={exitDisabled} onClick={onExit}><ArrowLeft size={18} aria-hidden />{kind ? '退出学习' : '学习首页'}</button>
      <span className="study-title" title={source}>{kind ? studyTitle[kind] : '学习结算'}{source && ' · ' + source}</span>
      {onAudio && <div className="settings">
        <button ref={trigger} className="icon-button" aria-label="发音设置" aria-expanded={settings} aria-controls={settings ? settingsId : undefined} onClick={() => setSettings(!settings)}>
          <SlidersHorizontal size={20} aria-hidden />
        </button>
        {settings && <div ref={popover} id={settingsId} className="settings-popover">
          <label className="settings-label">
            <span><strong>自动发音</strong><small>每道新题尝试播放一次</small></span>
            <input type="checkbox" role="switch" checked={audio} disabled={audioDisabled} onChange={event => onAudio(event.target.checked)} />
          </label>
        </div>}
      </div>}
    </div>
    {progress && progress.size > 0 && <div className="progress-row">
      <progress value={progress.completed} max={progress.size} aria-label={'已完成 ' + progress.completed + ' 词，共 ' + progress.size + ' 词'} />
      <span>{progress.completed} / {progress.size}</span>
      {progress.blocked !== null && progress.blocked > 0 && <span className="warn-text">暂缓 {progress.blocked} 词</span>}
    </div>}
  </header>;
}
