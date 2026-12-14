import { AppHeader } from '../../app/AppLayout';
import ReadingPanel from './ReadingPanel';
import {useCallback,useEffect,useRef,useState} from 'react';
import {useNavigate} from 'react-router-dom';
import {Plus,Search,BookOpen,X,FileUp} from 'lucide-react';
import {Dialog} from '../../components/ui/Dialog';
import {readerPath} from '../../app/routes';
import BookCard from './BookCard';
import {createImport,fetchImport,listBooks,newRequestId,removeBook} from './api';
import {localFileError,isTerminal,pollDelay,stageLabel,uploadProgress,errorMessage,type Book,type ImportTask} from './model';
import {appendPage,findContinue} from './shelf-model';
import {loadManifest,loadProgress} from '../reader/api';
import './library.css';
const message=(e:unknown)=>e instanceof Error?e.message:'操作未完成，请重试';
const pause=(ms:number,signal:AbortSignal)=>new Promise<void>((resolve,reject)=>{const timer=setTimeout(resolve,ms);signal.addEventListener('abort',()=>{clearTimeout(timer);reject(new DOMException('Aborted','AbortError'));},{once:true});});
export default function BookshelfPage(){
 const navigate=useNavigate(),[query,setQuery]=useState(''),[revision,setRevision]=useState(0);
 const[items,setItems]=useState<Book[]>([]),[cursor,setCursor]=useState<string|null>(null),[loading,setLoading]=useState(true),[error,setError]=useState('');
 const list=useRef<AbortController|null>(null),generation=useRef(0),moreLock=useRef(false);
 const[recent,setRecent]=useState<{book:Book;chapter?:string}|null>(null),[recentLoading,setRecentLoading]=useState(true),[recentError,setRecentError]=useState('');
 const[open,setOpen]=useState(false),[file,setFile]=useState<File|null>(null),[task,setTask]=useState<ImportTask|null>(null);
 const[phase,setPhase]=useState<'idle'|'uploading'|'polling'|'failed'|'done'>('idle'),[progress,setProgress]=useState(0),[importError,setImportError]=useState('');
 const importController=useRef<AbortController|null>(null),importKey=useRef<string|null>(null),importLock=useRef(false);
 const[target,setTarget]=useState<{book:Book;key:string}|null>(null),[deleting,setDeleting]=useState(false),[deleteError,setDeleteError]=useState(''),[notice,setNotice]=useState('');
 const deleteLock=useRef(false),alive=useRef(true),refresh=useCallback(()=>setRevision(n=>n+1),[]);
 useEffect(()=>{alive.current=true;return()=>{alive.current=false;importController.current?.abort();};},[]);
 useEffect(()=>{const current=++generation.current;list.current?.abort();const controller=new AbortController();list.current=controller;moreLock.current=false;setLoading(true);setError('');setItems([]);setCursor(null);
 const timer=setTimeout(()=>{void listBooks(query.trim(),null,controller.signal).then(page=>{if(current!==generation.current||controller.signal.aborted)return;setItems(appendPage([],page,null));setCursor(page.nextCursor);}).catch(e=>{if(!controller.signal.aborted&&current===generation.current)setError(message(e));}).finally(()=>{if(!controller.signal.aborted&&current===generation.current)setLoading(false);});},250);
 return()=>{clearTimeout(timer);controller.abort();};},[query,revision]);
 useEffect(()=>{const controller=new AbortController();setRecentLoading(true);setRecentError('');
 void(async()=>{try{const book=await findContinue(c=>listBooks('',c,controller.signal),controller.signal);if(controller.signal.aborted)return;setRecent(book?{book}:null);
 if(book&&book.progressRatio!==null){try{const[p,m]=await Promise.all([loadProgress(book.id,controller.signal),loadManifest(book.id,controller.signal)]);const a=p.progress?.anchor;const chapter=a&&a.artifactId===m.artifactId&&a.artifactHash===m.artifactHash&&a.pipelineVersion===m.pipelineVersion?m.spine.find(s=>s.href===a.spineHref)?.title:undefined;if(!controller.signal.aborted)setRecent({book,chapter});}catch{/* Optional chapter details do not block reading. */}}
 }catch(e){if(!controller.signal.aborted)setRecentError(message(e));}finally{if(!controller.signal.aborted)setRecentLoading(false);}})();return()=>controller.abort();},[revision]);
 useEffect(()=>{window.addEventListener('focus',refresh);return()=>window.removeEventListener('focus',refresh);},[refresh]);
 async function more(){if(!cursor||moreLock.current||loading)return;moreLock.current=true;setLoading(true);setError('');const current=generation.current;
 try{const page=await listBooks(query.trim(),cursor,list.current?.signal);if(current!==generation.current)return;setItems(appendPage(items,page,cursor));setCursor(page.nextCursor);}catch(e){if(current===generation.current&&!list.current?.signal.aborted)setError(message(e));}finally{if(current===generation.current){moreLock.current=false;setLoading(false);}}}
 function choose(next:File|null){if(importLock.current)return;const problem=next?localFileError(next):null;setImportError(problem||'');if(problem)return;setFile(next);setTask(null);importKey.current=next?newRequestId():null;setPhase('idle');setProgress(0);}
 async function start(){if(!file||!importKey.current||importLock.current)return;const controller=new AbortController();importController.current=controller;importLock.current=true;setImportError('');
 try{let current=task;if(current?.state==='FAILED'){importKey.current=newRequestId();current=null;}if(!current){setPhase('uploading');current=await createImport(file,importKey.current!, (loaded,total)=>{if(!controller.signal.aborted)setProgress(uploadProgress(loaded,total));},controller.signal);if(controller.signal.aborted)return;setTask(current);}
 const began=Date.now();while(!isTerminal(current.state)){setPhase('polling');if(!current.importId)throw Error('导入任务不可用，请重试');await pause(pollDelay(Date.now()-began),controller.signal);current=await fetchImport(current.importId,controller.signal);if(controller.signal.aborted)return;setTask(current);}
 if(current.state==='SUCCEEDED'){setPhase('done');setNotice(current.reused?'这本书已在书架中':'导入完成');setFile(null);importKey.current=null;refresh();}else{setPhase('failed');setImportError(errorMessage(current.error?.code));}
 }catch(e){if(!controller.signal.aborted&&alive.current){setPhase('failed');setImportError(message(e));}}finally{if(importController.current===controller)importLock.current=false;}}
 function closeImport(){importController.current?.abort();importLock.current=false;if(phase==='uploading'){setNotice('已停止本次客户端等待，服务端可能已收到文件；可再次打开窗口重试。');setPhase('failed');}else if(phase==='polling'){setNotice('导入任务在后台继续，可再次打开窗口查看。');setPhase('idle');refresh();}setOpen(false);}
 async function confirmDelete(){if(!target||deleteLock.current)return;deleteLock.current=true;setDeleting(true);setDeleteError('');
 try{await removeBook(target.book.id,target.key);if(!alive.current)return;setTarget(null);setNotice('已从书架移除，收藏快照保留；文件将在后台清理。');refresh();}catch(e){if(alive.current)setDeleteError(message(e));}finally{deleteLock.current=false;if(alive.current)setDeleting(false);}}
 const searching = query.trim().length > 0;
 const empty = !searching && !loading && !error && !items.length;
 const read = (book: Book) => navigate(readerPath(book.id));
 const importButton = <button type="button" className="secondary-button ql-import" onClick={() => setOpen(true)}>
   <Plus size={18} />{file ? '查看导入' : '导入 EPUB'}
 </button>;

 return <div className="app-shell app-surface twilight">
   <AppHeader>{!empty && importButton}</AppHeader>
   <main className="quiet-library">
     <ReadingPanel recent={recent} loading={recentLoading} error={recentError} onRetry={refresh} onRead={read} />
     <section className="ql-shelf" aria-label="藏书">
       {notice && <p role="status" className="form-notice">{notice}</p>}
       {empty ? <div className="ql-empty">
         <BookOpen size={40} strokeWidth={1.2} />
         <h1>你的书架，始于一本好书</h1>
         <p>导入一本 EPUB，开始阅读原著。</p>
         {importButton}
       </div> : <>
         <div className="ql-shelf-heading">
           <h1>全部书籍
             <span>{cursor ? '已加载 ' : searching ? '找到 ' : ''}{items.length} 本</span>
           </h1>
           <div className="ql-search">
             <Search size={18} aria-hidden="true" />
             <input aria-label="搜索书籍" placeholder="搜索书名或作者" maxLength={100}
               value={query} onChange={e => setQuery(e.target.value)} />
             {query && <button type="button" aria-label="清除搜索" onClick={() => setQuery('')}>
               <X size={17} />
             </button>}
           </div>
         </div>
         {error && <p role="alert" className="form-error">
           {error}<button className="link-button" onClick={() => cursor ? void more() : refresh()}>重试书架</button>
         </p>}
         {loading && !items.length && <p role="status">正在加载书架…</p>}
         {!loading && !error && !items.length && <div className="ql-empty">
           <Search size={34} strokeWidth={1.4} />
           <h2>没有找到这本书</h2>
           <p>试试其他书名，或搜索作者的名字。</p>
           <button className="secondary-button" onClick={() => setQuery('')}>清除搜索</button>
         </div>}
         {!!items.length && <div className="ql-book-grid">
           {items.map(book => <BookCard key={book.id} book={book} onOpen={read}
             onDelete={book => { setDeleteError(''); setTarget({ book, key: newRequestId() }); }}
             onRetry={() => setOpen(true)} />)}
         </div>}
         {cursor && <button className="secondary-button ql-load-more" disabled={loading} onClick={() => void more()}>
           {loading ? '正在加载…' : '加载更多'}
         </button>}
       </>}
     </section>
   </main>

 <Dialog open={open} onClose={closeImport} title="导入 EPUB" description="支持可重排 EPUB 2 / EPUB 3，单个文件不超过 25 MiB。"><div className="import-drop" onDragOver={e=>e.preventDefault()} onDrop={e=>{e.preventDefault();if(e.dataTransfer.files.length!==1){setImportError('请一次选择一本 EPUB');return;}choose(e.dataTransfer.files[0]||null);}}><FileUp size={32}/><label>选择文件或拖放到这里<input type="file" accept=".epub,application/epub+zip" disabled={phase==='uploading'||phase==='polling'} onChange={e=>{choose(e.target.files?.[0]||null);e.target.value='';}}/></label></div>{file&&<p className="dialog-file">{file.name} · {(file.size/1024).toFixed(1)} KiB</p>}
 {phase==='uploading'&&<p role="status">正在上传 {progress}%<progress max={100} value={progress}/></p>}{phase==='polling'&&<p role="status">{task?stageLabel(task.stage):'正在排队'}<progress/></p>}{phase==='done'&&<p role="status" className="form-success">导入完成，已加入书架。</p>}{importError&&<p role="alert" className="form-error">{importError}</p>}<p className="field-hint">关闭窗口只停止客户端等待，已接收的任务可能在后台继续。</p><div className="dialog-actions"><button className="secondary-button" onClick={closeImport}>关闭</button>{file&&phase!=='uploading'&&phase!=='polling'&&<><button className="secondary-button" onClick={()=>choose(null)}>放弃本次尝试</button><button className="primary-button" onClick={()=>void start()}>{task?.state==='FAILED'?'重新导入':task?.importId?'查看进度':phase==='failed'?'重试上传':'开始导入'}</button></>}</div></Dialog>
 <Dialog open={!!target} onClose={()=>setTarget(null)} busy={deleting} title={'删除《'+(target?.book.title||'')+'》？'} description="将移除书籍、原始文件和阅读进度，已收藏的单词与原文快照会保留。">{deleteError&&<p role="alert" className="form-error">{deleteError}</p>}<div className="dialog-actions"><button className="secondary-button" disabled={deleting} onClick={()=>setTarget(null)}>取消</button><button className="danger-button" disabled={deleting} onClick={()=>void confirmDelete()}>{deleting?'正在删除…':'确认删除'}</button></div></Dialog>
 </div>;
}
