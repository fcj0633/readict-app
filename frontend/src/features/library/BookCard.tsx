import { useState } from 'react';
import { Menu } from '@base-ui/react/menu';
import { BookOpen, Ellipsis, LibraryBig, Trash2 } from 'lucide-react';
import { bookStatusLabel, canOpen, canRetry, type Book } from './model';
import { coverPath, coverTone, progressPercent } from './shelf-model';

export function BookCover({ book }: { book: Book }) {
  const [failedUrl, setFailedUrl] = useState<string>();
  const src = coverPath(book);
  if (src && src !== failedUrl) {
    return <img src={src} alt={book.title + ' 封面'} onError={() => setFailedUrl(src)} />;
  }
  return <span className={'ql-edition ' + coverTone(book.id)} role="img" aria-label={book.title + ' 暂无封面'}>
    <LibraryBig size={22} strokeWidth={1.4} />
    <span className="ql-edition-title">{book.title}</span>
    <span className="ql-edition-author">{book.author || 'Readict'}</span>
  </span>;
}

interface BookCardProps {
  book: Book;
  onOpen: (book: Book) => void;
  onDelete: (book: Book) => void;
  onRetry: () => void;
}

export default function BookCard({ book, onOpen, onDelete, onRetry }: BookCardProps) {
  const ready = canOpen(book.status);
  const percent = ready ? progressPercent(book.progressRatio) : null;
  const status = !ready ? bookStatusLabel(book.status)
    : book.progressRatio === null ? '未开始'
    : percent === null ? '阅读进度未知' : percent + '%';

  return <article className="ql-book">
    <button type="button" className="ql-open" disabled={!ready} onClick={() => onOpen(book)}
      title={book.title} aria-label={(ready ? '阅读 ' : '') + book.title}>
      <span className="ql-cover">
        <BookCover book={book} />
        {ready && <span className="ql-cover-action"><BookOpen size={22} />翻开这本书</span>}
      </span>
      <span className="ql-book-title">{book.title}</span>
    </button>
    <p className="ql-book-author" title={book.author || undefined}>{book.author || '作者未知'}</p>
    <div className="ql-book-meta">
      <span>{status}</span>
      {canRetry(book.status) && <button type="button" className="link-button" onClick={onRetry}>重新导入</button>}
      <Menu.Root>
        <Menu.Trigger className="ql-more" aria-label={'更多操作 ' + book.title}>
          <Ellipsis size={19} />
        </Menu.Trigger>
        <Menu.Portal>
          <Menu.Positioner align="end" sideOffset={4} className="menu-positioner">
            <Menu.Popup className="app-menu app-surface ql-book-menu">
              <Menu.Item onClick={() => onDelete(book)}><Trash2 size={16} />删除书籍</Menu.Item>
            </Menu.Popup>
          </Menu.Positioner>
        </Menu.Portal>
      </Menu.Root>
    </div>
    {percent !== null && <progress value={percent} max={100} aria-label={book.title + ' 阅读进度'} />}
  </article>;
}
