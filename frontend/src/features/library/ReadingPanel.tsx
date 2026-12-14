import { ArrowRight, Bookmark, BookOpen } from 'lucide-react';
import { BookCover } from './BookCard';
import type { Book } from './model';
import { progressPercent } from './shelf-model';

interface ReadingPanelProps {
  recent: { book: Book; chapter?: string } | null;
  loading: boolean;
  error: string;
  onRetry: () => void;
  onRead: (book: Book) => void;
}

export default function ReadingPanel({ recent, loading, error, onRetry, onRead }: ReadingPanelProps) {
  const book = recent?.book;
  const started = book && book.progressRatio !== null;
  const percent = book ? progressPercent(book.progressRatio) : null;
  const action = started ? '继续阅读' : '开始阅读';
  const label = !book ? '我的书房' : started ? '正在读' : '待阅读';

  return <section className="ql-reading" aria-label="阅读区">
    <div className="ql-scene">
      {book && <button className="ql-current-cover" type="button"
        aria-label={action + ' ' + book.title} onClick={() => onRead(book)}>
        <BookCover key={book.id} book={book} />
      </button>}
    </div>
    <div className="ql-details">
      <p className="ql-reading-label"><Bookmark strokeWidth={1.8} />{label}</p>
      {book && <>
        <h2 title={book.title}>{book.title}</h2>
        <p className="ql-author" title={book.author || undefined}>{book.author || '作者未知'}</p>
        {recent.chapter && <p className="ql-location">
          <BookOpen size={18} />上次读到 <span title={recent.chapter}>{recent.chapter}</span>
        </p>}
        {percent !== null && <div className="ql-progress">
          <progress max={100} value={percent} aria-label="当前阅读进度" />
          <span>已读 {percent}%</span>
        </div>}
        <button type="button" className="ql-resume" onClick={() => onRead(book)}>
          {action}<ArrowRight size={21} strokeWidth={2.3} />
        </button>
      </>}
      {error && <p className="ql-reading-error" role="alert">
        {error}<button type="button" onClick={onRetry}>重试继续阅读</button>
      </p>}
      {!book && !error && (loading
        ? <p role="status">正在寻找上次阅读…</p>
        : <h2 className="ql-welcome">把时间留给阅读</h2>)}
    </div>
  </section>;
}
