import { Volume2, Square, Loader2, X } from 'lucide-react';
import { SenseGroups } from '../dictionary/SenseGroups';
import { FavoriteExample } from './FavoriteExample';
import type { FavoriteDetail } from './model';
import type { useFavoriteAudio } from './useFavoriteAudio';

export function FavoriteDetailContent({ detail, loading, error, removing, deletionBusy, audio, onClose, onRemove, onRetry }: {
  detail: FavoriteDetail | null; loading: boolean; error: string; removing: boolean; deletionBusy: boolean; audio: ReturnType<typeof useFavoriteAudio>;
  onClose: () => void; onRemove: () => void; onRetry: () => void;
}) {
  const word = detail?.favorite;
  const active = word && audio.activeWord === word.id && ['loading', 'playing'].includes(audio.playback.status);
  const busy = word && (audio.loadingWord === word.id || active && audio.playback.status === 'loading');
  return <>
    <header className="favorite-detail-top"><span>单词详情</span><button type="button" className="favorite-icon" aria-label="关闭收藏详情" onClick={onClose}><X size={20} /></button></header>
    {loading && <p role="status">正在读取详情…</p>}
    {error && <div className="favorite-error" role="alert">{error}<button type="button" onClick={onRetry}>重试详情</button></div>}
    {word && <>
      <div className="favorite-detail-head"><div><h2 lang="en">{word.lemma}</h2>{word.ipa && <span>{word.ipa}</span>}</div>
        <div className="favorite-detail-actions"><button type="button" className="favorite-icon" aria-label={active ? `停止 ${word.lemma} 发音` : `播放 ${word.lemma} 发音`} onClick={() => void audio.play(word.id)}>
          {busy ? <Loader2 size={19} className="dictionary-spin" /> : active ? <Square size={17} /> : <Volume2 size={20} />}</button>
          <button type="button" className="favorite-remove" disabled={deletionBusy} onClick={onRemove}>{removing ? '取消中…' : '取消收藏'}</button></div>
      </div>
      {audio.errors[word.id] && <p className="favorite-audio-error" role="alert">{audio.errors[word.id]}</p>}
      <SenseGroups groups={word.groups} />
      {word.definitionStatus === 'snapshot' && <p className="favorite-snapshot-note">当前词典不可用，显示已保存释义</p>}
      {word.dictionaryChanged && <p className="favorite-snapshot-note">词典版本已更新，释义按当前可用词典展示</p>}
      <h3 className="favorite-example-heading">原文例句</h3>
      {detail!.examples.length ? detail!.examples.map(example => <FavoriteExample key={`${word.id}:${example.id}`} favoriteId={word.id} example={example} onRefresh={onRetry} />) : <p className="favorite-empty-example">这条收藏暂时没有保存原文例句。</p>}
    </>}
  </>;
}
