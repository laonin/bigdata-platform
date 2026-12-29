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

/** 手機最多五格；從抽屜切入其他模組時保留前四格與當前模組。 */
export function mobileItems<T extends {id: string}>(menus: T[], active: string): T[] {
  const selected = menus.findIndex(menu => menu.id === active);
  return selected >= 5 ? [...menus.slice(0, 4), menus[selected]] : menus.slice(0, 5);
}
