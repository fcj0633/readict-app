import { TranslationPanel } from '../translation/TranslationPanel';
import { useTranslation } from '../translation/useTranslation';
import type { WordExample } from './model';

function Original({ example }: { example: WordExample }) {
  return <p className="translation-source" lang="en">{example.sentence.slice(0, example.wordStart)}<mark>{example.surface}</mark>{example.sentence.slice(example.wordEnd)}</p>;
}
export function FavoriteExample({ favoriteId, example, onRefresh }: { favoriteId: string; example: WordExample; onRefresh: () => void }) {
  if (example.translation?.text.trim()) return <article className="favorite-example saved-example">
    <span className="favorite-example-book">{example.bookTitle}</span><Original example={example} />
    <div className="translation-result"><p className="translation-text" lang="zh-CN">{example.translation.text}</p><small>{example.translation.provider === 'qwen' ? '千问翻译 · 已保存译文' : example.translation.provider ? `${example.translation.provider} · 已保存译文` : '已保存译文'}</small></div>
  </article>;
  return <TranslatableExample favoriteId={favoriteId} example={example} onRefresh={onRefresh} />;
}
function TranslatableExample({ favoriteId, example, onRefresh }: { favoriteId: string; example: WordExample; onRefresh: () => void }) {
  const translation = useTranslation({ kind: 'FAVORITE_EXAMPLE', favoriteSource: { favoriteId, exampleId: example.id }, expectedText: example.sentence });
  return <article className="favorite-example"><TranslationPanel caption={example.bookTitle} label="翻译原文" translation={translation}><Original example={example} /></TranslationPanel>
    {translation.phase === 'error' && translation.code === 'FAVORITE_EXAMPLE_ALREADY_TRANSLATED' && <button className="favorite-refresh" type="button" onClick={onRefresh}>刷新详情读取已有译文</button>}
  </article>;
}
