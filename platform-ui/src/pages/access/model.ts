/** 政策版本與整套權限必須來自同一快照；提交時由後端核對版本。 */
export interface Permission {
  kind: 'MENU' | 'TAB' | 'BUTTON' | 'API';
  code: string;
  parentCode: string | null;
  enabled: boolean;
  protectedResource: boolean;
}
export interface Role { code: string; enabled: boolean; builtin: boolean; permissions: string[] }
export interface Binding { roleCode: string; envScope: string; userId: number }
export interface Policy { revision: number; permissions: Permission[]; roles: Role[]; bindings: Binding[] }
export interface Audit {actor: string; action: string; detail: string; outcome: string; createdAt: string}

/** 勾父節點只改畫面資源，不會授予 API。明確勾 API 才補齊上層可見性，撤銷父節點則撤銷其子樹。 */
export function toggleGrant(tree: Permission[], previous: string[], root: string | null, checked: boolean): string[] {
  const result = new Set(previous);
  const branch = descendants(tree, root);
  for (const item of branch) {
    if (!checked) result.delete(item.code);
    else if (item.enabled && (item.kind !== 'API' || item.code === root)) result.add(item.code);
  }
  if (checked) {
    let cursor = tree.find(item => item.code === root);
    const visited = new Set<string>();
    while (cursor?.parentCode && !visited.has(cursor.code)) {
      visited.add(cursor.code);
      const parent = cursor.parentCode;
      result.add(parent);
      cursor = tree.find(item => item.code === parent);
    }
  }
  return [...result].sort();
}

/** 分支層數由伺服器權限目錄定義，同時防止錯誤父級導致無窮走訪。 */
export function descendants(tree: Permission[], root: string | null) {
  const seen = new Set<string | null>([root]);
  const pending = [root];
  for (let index = 0; index < pending.length; index++) {
    for (const item of tree) if (item.parentCode === pending[index] && !seen.has(item.code)) {
      pending.push(item.code);
      seen.add(item.code);
    }
  }
  return tree.filter(item => seen.has(item.code));
}

export function diff(before: string[], after: string[]) {
  return { added: after.filter(x => !before.includes(x)), removed: before.filter(x => !after.includes(x)) };
}

/** 全域管理權只從 ALL 合併。此預覽不作鑑權依據，提交後重新查詢伺服器。 */
export function preview(policy: Policy, bindings: Binding[], scope: string): string[] {
  const grants = new Set<string>();
  for (const grant of bindings) {
    if (grant.envScope !== 'ALL' && grant.envScope !== scope) continue;
    const role = policy.roles.find(r => r.code === grant.roleCode && r.enabled);
    for (const key of role?.permissions ?? []) {
      if (grant.envScope !== 'ALL' && /^(button:)?(admin:(rbac|user|audit|ai):|admin:environment:manage$|features:ai:archive$)/.test(key)) continue;
      if (policy.permissions.some(p => p.code === key && p.enabled)) grants.add(key);
    }
  }
  return [...grants].sort();
}


// Match the same resource code at both layers. A filtered-out row is still
// considered for the joint check, but does not become a management target.
export function inspectGrants(all:Permission[], visible:Permission[], role:Role){
  const catalog=new Map(all.map(p=>[p.code,p]));
  const granted=new Set(role.permissions);
  const groups=new Map<string,Permission[]>();
  for(const p of visible){
    const key=p.kind==='BUTTON'?p.code.replace(/^button:/,''):p.code;
    if(!groups.has(key))groups.set(key,[]);
    groups.get(key)!.push(p);
  }
  return Array.from(groups,([code,rows])=>{
    const api=catalog.get(code),button=catalog.get('button:'+code);
    const both=api?.kind==='API' && button?.kind==='BUTTON'
      ? role.enabled && api.enabled && button.enabled && granted.has(code) && granted.has(button.code)
      : undefined;
    return {code,both,rows:rows.map(resource=>({resource,assigned:granted.has(resource.code)}))};
  });
}
