import { BookOpen, ChevronDown, Search, X } from 'lucide-react';
import { useRef, useState } from 'react';

import type { Home } from './api';

export function sourceLabel(keys: string, sources: Home['sources']) {
  if (!keys) return '全部书籍';
  const selected = keys.split(',');
  if (selected.length > 1) return `已选 ${selected.length} 本书`;
  return sources.find(item => item.key === keys)?.title ?? '原来源已移除';
}

export function missingSources(home: Home) {
  return !!home.sourceKeys && home.sourceKeys.split(',').some(key => !home.sources.some(item => item.key === key));
}

export function SourcePicker({ home, disabled, onApply, switching }: {
  home: Pick<Home, 'sources' | 'sourceKeys' | 'allInitialPending'>;
  disabled: boolean; onApply: (keys: string) => void; switching?: boolean;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [selection, setSelection] = useState<string[]>([]);
  const [search, setSearch] = useState('');
  const label = sourceLabel(home.sourceKeys, home.sources);
  const visible = home.sources.filter(item => item.title.toLowerCase().includes(search.trim().toLowerCase()));
  function open() {
    const saved = home.sourceKeys.split(',');
    setSelection(home.sources.filter(item => saved.includes(item.key)).map(item => item.key));
    setSearch('');
    dialog.current?.showModal();
  }
  function toggle(key: string) {
    setSelection(previous => previous.includes(key) ? previous.filter(item => item !== key) : [...previous, key]);
  }
  return <>
    <button type="button" className="source-trigger" onClick={open} aria-haspopup="dialog" disabled={disabled}
      title={label} aria-label={'选择新词来源，当前' + label}>
      <BookOpen size={16} aria-hidden /><span>{label}</span><ChevronDown size={16} aria-hidden />
    </button>
    <dialog ref={dialog} className="source-dialog" aria-labelledby="source-title">
      <div className="source-body">
        <div className="source-heading">
          <h2 id="source-title">选择新词来源</h2>
          <button type="button" className="icon-button" aria-label="关闭" onClick={() => dialog.current?.close()}><X size={18} /></button>
        </div>
        <p>{switching ? '可同时选择多本书。切换后，已提交的进度会保留，当前未提交的答案会清除。'
          : '按收藏时的书名筛选，可多选。旧词仍复习全部到期单词。'}</p>
        <label className="source-search"><Search size={17} aria-hidden />
          <input type="search" aria-label="搜索书名" placeholder="搜索书名" value={search} onChange={event => setSearch(event.target.value)} />
        </label>
        <label className="source-row">
          <input type="checkbox" checked={!selection.length} onChange={() => setSelection([])} />
          <span>全部书籍</span><small>{home.allInitialPending ?? '—'} 词待学</small>
        </label>
        <div className="source-list">
          {visible.map(item => <label key={item.key} className="source-row">
            <input type="checkbox" checked={selection.includes(item.key)} onChange={() => toggle(item.key)}
              disabled={selection.length >= 64 && !selection.includes(item.key)} />
            <span>{item.title}</span><small>{item.pending ?? '—'} 词待学</small>
          </label>)}
          {!visible.length && <p>没有匹配的书籍</p>}
        </div>
        <div className="source-footer">
          <span aria-live="polite">{selection.length ? `已选 ${selection.length} 本` : '全部书籍'}{selection.length === 64 && '（上限）'}</span>
          <button type="button" className="text-button" onClick={() => dialog.current?.close()}>取消</button>
          <button type="button" className="button primary" disabled={disabled} onClick={() => {
            dialog.current?.close();
            onApply([...selection].sort().join(','));
          }}>{switching ? '切换书籍' : '确认选择'}</button>
        </div>
      </div>
    </dialog>
  </>;
}
