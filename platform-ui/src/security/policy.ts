/** UI 查詢僅供呈現。缺少後端授權快照時，所有能力均關閉。 */
export type Grants = ReadonlySet<string>;
export const hasPermission = (grants: Grants, code: string) => grants.has(code);
export const hasAnyPermission = (grants: Grants, codes: readonly string[]) => codes.some(code => grants.has(code));
export const hasAllPermissions = (grants: Grants, codes: readonly string[]) => codes.every(code => grants.has(code));

/** 顯示操作需同時取得按鈕與 API 權限。API 授權不擴張菜單可見性。 */
export const canAct = (grants: Grants, code: string) => hasAllPermissions(grants, [code, 'button:' + code]);

/** 以實際授權篩選深連結與導覽。沒有頁籤的業務模組也必須能讀取基本資料。 */
export function mayOpen(grants: Grants, module: string): boolean {
  if (!grants.has('menu:' + module)) return false;
  const base: Record<string, string> = { ops: 'components', datasources: 'datasource', jobs: 'job', features: 'feature' };
  const entity = base[module];
  if (entity) return hasAllPermissions(grants, ['tab:' + module + ':' + entity, module + ':' + entity + ':view']);
  return [...grants].some(item => item.startsWith('tab:' + module + ':') &&
    grants.has(item.slice(4) + ':view'));
}

/** 傳入已授權的順序。切頁不會改動入口位置，保留末格供更多與帳戶設定使用。 */
export function mobileItems<T extends {id:string}>(menus:readonly T[]) {
  return {primary:menus.slice(0,4),more:menus.slice(4)};
}

/** Deep links are intentional. Expired sessions may resume only for the same identity. */
export function loginDestination(path:string, priorId:number|undefined, nextId:number) {
  if (!path || path==='/login' || (priorId!==undefined && priorId!==nextId)) return undefined;
  return path;
}
