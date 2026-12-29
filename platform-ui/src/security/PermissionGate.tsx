import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { bdpApi, isAbortError } from '../api/client';
import { canAct, hasPermission, type Grants } from './policy';

const denied: Grants = new Set();
export const PermissionContext = createContext<Grants>(denied);

/** 切換環境或帳戶時，渲染階段即拒絕舊世代的快照，避免等到 effect 執行才隱藏。 */
export function useScopedPermissions(scope: string, invalidate: () => void) {
  const [snapshot, setSnapshot] = useState<{scope: string; grants: Grants; error?: string}>();
  useEffect(() => {
    if (!scope) {
      setSnapshot(undefined);
      return;
    }
    let stale = false;
    let sequence = 0;
    let previous: string | undefined;
    async function refresh() {
      const request = ++sequence;
      try {
        const me = await bdpApi.getMe();
        if (stale || request !== sequence) return;
        if(/^\d+\//.test(scope) && String(me.id)!==scope.split('/')[0]) throw new Error('Identity changed');
        const fingerprint = JSON.stringify([me.id, ...(me.permissions ?? []).slice().sort()]);
        if (previous === fingerprint) return;
        // 撤權時一併清除上層持有的資料，子樹以快照重新掛載，避免舊查詢洩漏。
        if (previous) invalidate();
        previous = fingerprint;
        setSnapshot({scope, grants: new Set(me.permissions ?? [])});
      } catch (error) {
        if (stale || request !== sequence || isAbortError(error)) return;
        if (previous) invalidate();
        previous = undefined;
        setSnapshot({scope, grants: denied, error: String(error)});
      }
    }
    const refreshVisible = () => { if (!document.hidden) void refresh(); };
    void refresh();
    const timer = window.setInterval(refreshVisible, 15000);
    window.addEventListener('focus', refreshVisible);
    window.addEventListener('bdp-policy-changed', refreshVisible);
    return () => {
      stale = true;
      window.clearInterval(timer);
      window.removeEventListener('focus', refreshVisible);
      window.removeEventListener('bdp-policy-changed', refreshVisible);
    };
  }, [scope, invalidate]);
  return snapshot?.scope === scope ? snapshot : { grants: denied, pending: true };
}

/** 子元件從同一棵 Provider 取得環境權限，禁止從儲存空間還原。 */
export function usePermission() {
  const grants = useContext(PermissionContext);
  return { grants, has: (code: string) => hasPermission(grants, code), act: (code: string) => canAct(grants, code) };
}

/** 操作按鈕以語義 API 碼傳入，必須通過雙重授權。 */
export function PermissionGate({perm, children}: {perm: string; children: ReactNode}) {
  return usePermission().act(perm) ? <>{children}</> : null;
}
