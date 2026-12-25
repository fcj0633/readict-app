import { useEffect, type ReactNode } from 'react';
import { NavLink, Outlet, useLocation } from 'react-router-dom';
import { Brand } from '../components/ui/Brand';
import { UserMenu } from './UserMenu';
import { useReviewBadge } from '../features/review/ReviewSession';
export function RouteEffects() {
  const { pathname } = useLocation();
  useEffect(() => {
    const title = ({ '/books':'我的书架', '/favorites':'我的收藏', '/review':'单词学习', '/review/new':'新词学习', '/review/due':'旧词复习', '/account':'个人账户', '/login':'登录', '/register':'注册', '/forgot-password':'找回密码', '/reset-password':'设置新密码', '/status':'服务状态' } as Record<string,string>)[pathname] ?? (pathname.startsWith('/review/summary/') ? '学习结算' : '阅读');
    document.title = 'Readict · ' + title;
    if (!pathname.startsWith('/reader/')) window.scrollTo(0,0);
  }, [pathname]);
  return null;
}
function AppHeader() {
  const { count } = useReviewBadge();
  return <header className="app-header">
    <div className="app-header-inner">
      <Brand />
      <nav aria-label="主导航">
        <NavLink to="/books">我的书架</NavLink>
        <NavLink to="/favorites">我的收藏</NavLink>
        <NavLink to="/review">单词学习{count !== null && count > 0 &&
          <span className="review-nav-count" aria-label={'待复习 ' + count + ' 词'}>{count > 99 ? '99+' : count}</span>}
        </NavLink>
      </nav>
      <UserMenu />
    </div>
  </header>;
}
export function PageHeading({ title, titleId, description, children }: {
  title: string; titleId?: string; description?: string; children?: ReactNode;
}) {
  return <header className="app-page-heading">
    <div><h1 id={titleId}>{title}</h1>{description && <p>{description}</p>}</div>
    {children}
  </header>;
}
export function AppLayout() {
  return <div className="app-shell app-surface"><AppHeader /><main className="app-content"><Outlet /></main><footer className="app-footer"><span>Readict</span><span>读原文，也读懂每一个词。</span><NavLink to="/account">账户与设置</NavLink></footer></div>;
}
export function AuthLayout() {
  return <div className="auth-shell app-surface"><header className="auth-header"><Brand /></header><main className="auth-content"><Outlet /></main><footer className="app-footer"><span>Readict</span><span>把阅读的时间留给自己。</span></footer></div>;
}
