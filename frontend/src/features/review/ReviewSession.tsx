import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Outlet } from 'react-router-dom';

import { useAuth } from '../auth/AuthProvider';
import { ReviewController } from './controller';

const ReviewContext = createContext<ReviewController | null>(null);
const BadgeContext = createContext<{ count: number | null; setCount: (value: number | null) => void }>({
  count: null, setCount: () => {},
});
export function useReviewBadge() { return useContext(BadgeContext); }

export function ReviewSession() {
  const { user } = useAuth();
  return user ? <AccountReview key={user.id} account={user.id}><Outlet /></AccountReview> : null;
}

function AccountReview({ account, children }: { account: string; children: ReactNode }) {
  const controller = useMemo(() => {
    let storage: Storage | null = null;
    try { storage = window.sessionStorage; } catch { /* Protected storage can be disabled. */ }
    return new ReviewController(account, storage);
  }, [account]);
  const [count, setCount] = useState<number | null>(null);
  return <ReviewContext.Provider value={controller}><BadgeContext.Provider value={{ count, setCount }}>
    {children}
  </BadgeContext.Provider></ReviewContext.Provider>;
}

export function useReview() {
  const value = useContext(ReviewContext);
  if (!value) throw new Error('Review session is missing');
  return value;
}

/** Serializes actions in the mounted page and fences callbacks at navigation or account changes. */
export function useReviewWork() {
  const active = useRef<AbortController | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  useEffect(() => () => {
    const running = active.current;
    active.current = null;
    running?.abort();
  }, []);

  const run = useCallback(async (action: (signal: AbortSignal) => Promise<void>) => {
    if (active.current) return;
    const owner = new AbortController();
    const { signal } = owner;
    active.current = owner;
    setBusy(true);
    setError(undefined);
    try {
      await action(signal);
    } catch (failure) {
      if (!signal.aborted) setError(failure);
    } finally {
      if (active.current === owner) {
        active.current = null;
        setBusy(false);
      }
    }
  }, []);

  return { run, busy, error };
}
