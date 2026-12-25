import { useCallback, useEffect, useRef, useState } from 'react';
import { Bookmark, ChevronRight, Loader2, Square, Volume2 } from 'lucide-react';
import { Link, useLocation, useSearchParams } from 'react-router-dom';
import { Dialog } from '../../components/ui/Dialog';
import { ApiError } from '../../lib/api';
import { useAuth } from '../auth/AuthProvider';
import { useReadingPreferences } from '../settings/PreferencesProvider';
import { favoriteApi } from './api';
import { returnPath, type FavoriteDetail, type FavoriteSource, type FavoriteWord } from './model';
import { useFavoriteAudio } from './useFavoriteAudio';
import { FavoriteMeaningSummary } from './FavoriteMeaningSummary';
import { FavoriteDetailContent } from './FavoriteDetailContent';
import './favorites.css';

const message = (error: unknown) => error instanceof Error ? error.message : '收藏暂不可用，请重试';
export default function FavoritesPage() {
  const auth = useAuth();
  return <FavoriteLibrary key={auth.user?.id ?? 'anonymous'} />;
}
function FavoriteLibrary() {
  const navigation = useLocation();
  const [params] = useSearchParams();
  const back = params.getAll('from').length === 1 ? returnPath(params.get('from')) : null;
  const preferenceState = useReadingPreferences().state;
  const audio = useFavoriteAudio((preferenceState.committed?.preferences ?? preferenceState.draft)?.pronunciation ?? 'en-GB');
  const latestAudio = useRef(audio); latestAudio.current = audio;
  const [source, setSource] = useState('');
  const sourceRef = useRef(source); sourceRef.current = source;
  const [sort, setSort] = useState('recent');
  const [items, setItems] = useState<FavoriteWord[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [sources, setSources] = useState<FavoriteSource[]>([]);
  const [stats, setStats] = useState<{ words: number } | null>(null);
  const [metaError, setMetaError] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [mutationError, setMutationError] = useState('');
  const [reload, setReload] = useState(0);
  const [metaReload, setMetaReload] = useState(0);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const selected = useRef<string | null>(null);
  const [detail, setDetail] = useState<FavoriteDetail | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState('');
  const [removing, setRemoving] = useState<string | null>(null);
  const removeLock = useRef<string | null>(null);
  const [wide, setWide] = useState(false);
  const container = useRef<HTMLElement | null>(null);
  const aside = useRef<HTMLElement | null>(null);
  const generation = useRef(0);
  const detailGeneration = useRef(0);
  const detailRequest = useRef<AbortController | null>(null);
  const moreRequest = useRef<AbortController | null>(null);
  const pageEnd = useRef<HTMLDivElement>(null);
  const alive = useRef(true);

  useEffect(() => {
    alive.current = true;
    const observer = new ResizeObserver(entries => setWide(entries[0]!.contentRect.width >= 1080));
    observer.observe(container.current!);
    return () => { alive.current = false; observer.disconnect(); detailGeneration.current++; detailRequest.current?.abort(); moreRequest.current?.abort(); latestAudio.current.stop(); };
  }, []);
  function closeDetail() {
    selected.current = null; setSelectedId(null); detailGeneration.current++;
    detailRequest.current?.abort(); setDetail(null); setDetailError(''); setDetailLoading(false); latestAudio.current.stop();
  }
  useEffect(() => {
    const controller = new AbortController();
    moreRequest.current?.abort(); moreRequest.current = null;
    closeDetail(); setLoading(true); setError(''); setItems([]); setCursor(null);
    const current = ++generation.current;
    void favoriteApi.list(source, sort, '', controller.signal)
      .then(page => { if (current === generation.current && !controller.signal.aborted) { setItems(page.items); setCursor(page.nextCursor); } })
      .catch(caught => { if (!controller.signal.aborted && current === generation.current) setError(message(caught)); })
      .finally(() => { if (!controller.signal.aborted && current === generation.current) setLoading(false); });
    return () => controller.abort();
  }, [source, sort, reload]);
  useEffect(() => {
    const controller = new AbortController(); setMetaError(false);
    void favoriteApi.stats(controller.signal).then(value => { if (!controller.signal.aborted) setStats(value); })
      .catch(() => { if (!controller.signal.aborted) { setStats(null); setMetaError(true); } });
    void favoriteApi.sources(controller.signal).then(value => {
      if (controller.signal.aborted) return;
      setSources(value);
      if (sourceRef.current && !value.some(item => item.bookTitle === sourceRef.current)) setSource('');
    }).catch(() => { if (!controller.signal.aborted) setMetaError(true); });
    return () => controller.abort();
  }, [metaReload]);
  useEffect(() => { if (aside.current) aside.current.scrollTop = 0; }, [selectedId, wide]);
  useEffect(() => {
    if (!wide || !selectedId) return;
    const escape = (event: KeyboardEvent) => { if (event.key === 'Escape') closeDetail(); };
    window.addEventListener('keydown', escape); return () => window.removeEventListener('keydown', escape);
  }, [wide, selectedId]);
  const more = useCallback(async () => {
    if (!cursor || loading || moreRequest.current) return;
    const controller = new AbortController(); moreRequest.current = controller;
    const current = generation.current; setLoading(true); setError('');
    try {
      const page = await favoriteApi.list(source, sort, cursor, controller.signal);
      if (current === generation.current && !controller.signal.aborted) {
        setItems(value => { const ids = new Set(value.map(item => item.id)); return [...value, ...page.items.filter(item => !ids.has(item.id) && Boolean(ids.add(item.id)))]; });
        setCursor(page.nextCursor === cursor ? null : page.nextCursor);
        if (page.nextCursor === cursor) setError('分页位置未前进，请刷新列表');
      }
    } catch (caught) { if (current === generation.current && !controller.signal.aborted) setError(message(caught)); }
    finally { if (moreRequest.current === controller) moreRequest.current = null; if (current === generation.current && !controller.signal.aborted) setLoading(false); }
  }, [cursor, loading, sort, source]);
  useEffect(() => {
    const end = pageEnd.current;
    if (!end || !cursor || loading || error) return;
    let observing = true;
    const observer = new IntersectionObserver(entries => {
      if (observing && entries.some(entry => entry.isIntersecting)) void more();
    });
    observer.observe(end);
    return () => { observing = false; observer.disconnect(); };
  }, [cursor, error, loading, more]);
  async function open(id: string, retry = false) {
    if (selected.current === id && !retry) return;
    selected.current = id; setSelectedId(id); latestAudio.current.stop(); detailRequest.current?.abort();
    const controller = new AbortController(); detailRequest.current = controller;
    const current = ++detailGeneration.current;
    setDetail(null); setDetailLoading(true); setDetailError('');
    const valid = () => alive.current && !controller.signal.aborted && current === detailGeneration.current && selected.current === id;
    try { const value = await favoriteApi.detail(id, controller.signal); if (valid()) setDetail(value); }
    catch (caught) { if (valid()) setDetailError(message(caught)); }
    finally { if (valid()) setDetailLoading(false); }
  }
  async function remove(word: FavoriteWord) {
    if (removeLock.current) return;
    removeLock.current = word.id; setRemoving(word.id); setMutationError('');
    try {
      try { await favoriteApi.remove(word.id); }
      catch (caught) { if (!(caught instanceof ApiError && caught.code === 'FAVORITE_NOT_FOUND')) throw caught; }
      if (!alive.current) return;
      setItems(value => value.filter(item => item.id !== word.id));
      if (selected.current === word.id) closeDetail();
      else if (latestAudio.current.activeWord === word.id) latestAudio.current.stop();
      setMetaReload(value => value + 1);
    } catch (caught) { if (alive.current) setMutationError(`取消 ${word.lemma} 失败：${message(caught)}`); }
    finally { removeLock.current = null; if (alive.current) setRemoving(null); }
  }
  const content = <FavoriteDetailContent detail={detail} loading={detailLoading} error={detailError} removing={removing === selectedId} deletionBusy={removing !== null} audio={audio}
    onClose={closeDetail} onRemove={() => { if (detail) void remove(detail.favorite); }} onRetry={() => { if (selected.current) void open(selected.current, true); }} />;
  return <section className="favorites-page" ref={container}>
    {back && <Link className="favorite-back" to={back} state={navigation.state}>返回阅读</Link>}
    <header className="favorites-heading"><div className="favorites-title"><h1>我的收藏</h1><span>{stats ? `${stats.words} 个单词` : metaError ? '总数暂不可用' : '正在读取总数…'}</span></div>
      <div className="favorites-controls"><select aria-label="来源筛选" value={source} onChange={event => setSource(event.target.value)}><option value="">全部来源</option>{sources.map(item => <option key={item.bookTitle} value={item.bookTitle}>{item.bookTitle}</option>)}</select>
        <select aria-label="收藏排序" value={sort} onChange={event => setSort(event.target.value)}><option value="recent">最近收藏</option><option value="old">最早收藏</option></select></div>
    </header>
    {metaError && <p className="favorite-error" role="alert">收藏统计或来源暂不可用<button type="button" onClick={() => setMetaReload(value => value + 1)}>重试</button></p>}
    {mutationError && <p className="favorite-error" role="alert">{mutationError}</p>}
    <div className={`favorites-layout${wide && selectedId ? ' has-detail' : ''}`}>
      <div className="favorites-list-region">
        {loading && items.length === 0 && <p role="status">正在读取收藏…</p>}
        {!loading && !error && items.length === 0 && !cursor && <div className="favorites-empty"><Bookmark size={30} strokeWidth={1.2} /><h2>{source ? '当前来源暂无收藏' : '把值得记住的词留在这里'}</h2>
          {source ? <button type="button" onClick={() => setSource('')}>查看全部来源</button> : <><p>阅读时收藏单词，原句会一起保存。</p><Link to="/books">去书架阅读</Link></>}</div>}
        <div className="favorite-words">{items.map(word => {
          const active = audio.activeWord === word.id && ['loading', 'playing'].includes(audio.playback.status);
          const busy = audio.loadingWord === word.id || active && audio.playback.status === 'loading';
          return <article className={`favorite-word-row${selectedId === word.id ? ' selected' : ''}`} key={word.id}>
            <button type="button" className="favorite-word-main" aria-expanded={selectedId === word.id} aria-controls={selectedId === word.id ? 'favorite-detail' : undefined} onClick={() => void open(word.id)}>
              <strong lang="en">{word.lemma}</strong><span className="favorite-summary-wrap"><FavoriteMeaningSummary groups={word.groups} />
                {word.definitionStatus === 'snapshot' && <small className="favorite-snapshot-note">已保存释义</small>}</span><ChevronRight size={17} className="favorite-chevron" aria-hidden="true" />
            </button>
            <button type="button" className={`favorite-icon${active ? ' active' : ''}`} title={active ? '停止发音' : '播放发音'} aria-label={`${active ? '停止' : '播放'} ${word.lemma} 发音`} onClick={() => void audio.play(word.id)}>
              {busy ? <Loader2 size={18} className="dictionary-spin" /> : active ? <Square size={16} /> : <Volume2 size={19} />}</button>
            {audio.errors[word.id] && <small className="favorite-audio-error" role="alert">{audio.errors[word.id]}</small>}
          </article>;
        })}</div>
        {error && <div className="favorite-error" role="alert">{error}
          <button type="button" onClick={() => cursor ? void more() : setReload(value => value + 1)}>重试</button></div>}
        {cursor && <div className="favorite-page-end" ref={pageEnd}>
          {loading && items.length > 0 && <p role="status">正在加载更多收藏…</p>}
        </div>}
      </div>
      {wide && selectedId && <aside id="favorite-detail" className="favorite-detail-panel" aria-label="单词详情" ref={aside}>{content}</aside>}
    </div>
    {!wide && <Dialog open={selectedId !== null} onClose={closeDetail} title="单词详情" className="favorite-detail-dialog"><div id="favorite-detail">{content}</div></Dialog>}
  </section>;
}
