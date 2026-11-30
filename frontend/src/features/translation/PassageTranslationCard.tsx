import { useLayoutEffect, useRef, useState, type CSSProperties } from 'react';
import { X } from 'lucide-react';
import type { PassageSelection } from '../reader/engine/selection';
import { placeCard } from '../reader/preview/position';
import { useTranslation } from './useTranslation';
import { TranslationPanel } from './TranslationPanel';
export function PassageTranslationCard({ bookId, selection, onClose }: { bookId: string; selection: PassageSelection; onClose: () => void }) {
  const ref = useRef<HTMLElement>(null); const [style, setStyle] = useState<CSSProperties>({ visibility: 'hidden' });
  const translation = useTranslation({ kind: 'PASSAGE', bookId, passageSource: selection.source });
  useLayoutEffect(() => { const rect = ref.current?.getBoundingClientRect(); if (!rect) return; const p = placeCard(selection.rect, rect, { width: window.innerWidth, height: window.innerHeight }, 14, 16, 72, 360); setStyle({ left: p.left, top: p.top, maxHeight: p.maxHeight, visibility: 'visible' }); }, [selection]);
  return <section ref={ref} className="dictionary-preview dictionary-card translation-selection-card" style={style} aria-label="选区翻译">
    <header className="dictionary-preview-head"><strong>选区翻译</strong><button type="button" className="reader-icon-button" aria-label="关闭翻译" onClick={onClose}><X size={18} /></button></header>
    <TranslationPanel translation={translation}><p className="translation-source" lang="en">{selection.source.text}</p></TranslationPanel>
  </section>;
}
