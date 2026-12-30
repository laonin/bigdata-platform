import { sensitive, useResourceLabel } from './labels';
import { Check, Copy, Plus, RefreshCw, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useRef, useState } from 'react';
import { accessApi } from '../../api/access';
import { bdpApi, isAbortError } from '../../api/client';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { useI18n } from '../../i18n/I18nContext';
import { usePermission } from '../../security/PermissionGate';
import type { EnvironmentItem, UserItem } from '../../types/api';
import { inspectGrants, type Permission, diff, preview, type Audit, type Binding, type Policy, type Role } from './model';
import { Changes, RoleDrawer } from './RoleDrawer';

type View = 'role' | 'matrix' | 'bind' | 'audit';
const fresh: Role = { code: '', permissions: [], builtin: false, enabled: true };

/** 切換帳戶或範圍時丟棄舊的權限預覽，所有儲存必須以讀入時的世代做條件更新。 */
function Assignments({policy, users, environments, editable, save}: {
  policy: Policy; users: UserItem[]; environments: EnvironmentItem[]; editable: boolean; save: (id:number, items:Binding[]) => void;
}) {
  const { t } = useI18n();
  const label=useResourceLabel();
  const [user, setUser] = useState(users[0]?.id);
  const granted = policy.bindings.filter(x => x.userId === user);
  const [selected, setSelected] = useState(granted);
  const [scope, setScope] = useState('ALL');
  const [actual, setActual] = useState<string[]>();
  const [error, setError] = useState('');
  useEffect(() => {
    let disposed = false;
    setError('');
    setActual(undefined);
    if (!user) return;
    accessApi.effective(user, scope).then(data => {
      if (!disposed) setActual(data);
    }).catch(e => { if (!disposed && !isAbortError(e)) setError(String(e)); });
    return () => { disposed = true; };
  }, [scope, user]);
  const keys = (items: Binding[]) => items.map(x => x.envScope + '/' + x.roleCode);
  const changes = diff(keys(granted), keys(selected));
  const scopes = [{id:'ALL', label:t('perm.global')}, ...environments.map(e => ({id:String(e.id),label:e.envCode}))];
  if (!users.length) return <p>{t('common.none')}</p>;
  return <div className="space-y-4">
    <div className="bd-grid">
      <label className="bd-label">{t('perm.user')}
        <select value={user} onChange={e => {
          const id = Number(e.target.value);
          setUser(id);
          setSelected(policy.bindings.filter(x => x.userId === id));
        }}>{users.map(u => <option key={u.id} value={u.id}>{u.displayName} · {u.username} ({u.status})</option>)}</select>
      </label>
      <label className="bd-label">{t('perm.actual')}
        <select value={scope} onChange={e => setScope(e.target.value)}>
          {scopes.map(x => <option key={x.id} value={x.id}>{x.label}</option>)}
        </select>
      </label>
    </div>
    {error ? <p role="alert" className="bd-error">{error}</p> : <details>
      <summary className="cursor-pointer">{t('perm.actual')} · {actual ? actual.length : t('common.loading')}</summary>
      <pre>{actual?.map(code=>label(code)+' · '+code).join('\n')}</pre>
    </details>}
    <div className="bd-scroll"><table>
      <thead><tr><th>{t('perm.scope')}</th>{policy.roles.map(r => <th key={r.code}>{r.code}</th>)}</tr></thead>
      <tbody>{scopes.map(env => <tr key={env.id}>
        <td className="font-semibold">{env.label}</td>
        {policy.roles.map(role => {
          const match = (item: Binding) => item.roleCode === role.code && item.envScope === env.id;
          const assigned = selected.some(match);
          return <td key={role.code}><input aria-label={env.label + ' ' + role.code} type="checkbox" checked={assigned}
            disabled={!editable || (!assigned && (!role.enabled || (role.code === 'SUPER_ADMIN' && env.id !== 'ALL')))}
            onChange={() => setSelected(assigned ? selected.filter(item => !match(item)) :
              [...selected, {userId:user, roleCode: role.code, envScope: env.id}])}/></td>;
        })}
      </tr>)}</tbody>
    </table></div>
    {selected.length>0 && !preview(policy,selected,'ALL').includes('admin:environment:view') &&
      <p className="bd-error" role="alert">{t('ux.envAccess')}</p>}
    {scopes.map(env => {
      const active = users.find(u => u.id === user)?.status === 'ACTIVE';
      const before = active ? preview(policy, granted, env.id) : [];
      const after = active ? preview(policy, selected, env.id) : [];
      const delta = diff(before, after);
      return <details key={env.id} className="bd-panel p-3" open={!!(delta.added.length || delta.removed.length)}>
        <summary className="cursor-pointer">{env.label} · {before.length} → {after.length}</summary>
        <Changes {...delta}/><p className="bd-muted">{after.join(' · ')}</p>
      </details>;
    })}
    {editable && <>
      <Changes {...changes}/>
      <button className="bd-btn primary" disabled={!changes.added.length && !changes.removed.length}
        onClick={() => save(user, selected)}>{t('common.save')}</button>
    </>}
  </div>;
}

/** 顯示伺服器實際授權字典；內建角色和使用者狀態皆從同一環境重新整理。 */
export function AccessPanel({environments}: {environments: EnvironmentItem[]}) {
  const { t, formatDateTime } = useI18n();
  const { has, act } = usePermission();
  const editable = act('admin:rbac:manage');
  const [view, setView] = useState<View>('role');
  const [policy, setPolicy] = useState<Policy>();
  const [users, setUsers] = useState<UserItem[]>([]);
  const label=useResourceLabel();
  const [risk,setRisk]=useState(false);
  const [historyQuery,searchHistory]=useState('');
  const [audit, setAudit] = useState<Audit[]>([]);
  const [busy, setBusy] = useState(false);
  const [role, setRole] = useState<Role>();
  const [error,setError] = useState('');
  const [saved,setSaved] = useState(false);
  const [confirm, setConfirm] = useState<{description:React.ReactNode; action?:string; change:()=>Promise<void>}>();
  const [query,setQuery] = useState('');
  const [roleCode,setRoleCode]=useState('');
  const searchBox=useRef<HTMLInputElement>(null);
  const selectedRole=policy?.roles.find(r=>r.code===roleCode)??policy?.roles[0];
  const sequence = useRef(0);
  const reload = useCallback(async () => {
    const id = ++sequence.current;
    setError('');
    setBusy(true);
    try {
      const [snapshot, accounts, history] = await Promise.all([
        accessApi.get(), view === 'bind' ? bdpApi.listUsers() : [], view === 'audit' ? accessApi.audit() : [],
      ]);
      if (sequence.current !== id) return;
      setPolicy(snapshot);
      setUsers(accounts);
      setAudit(history);
    } catch (e) {
      if (sequence.current === id && !isAbortError(e)) setError(String(e));
    } finally {
      if (sequence.current === id) setBusy(false);
    }
  }, [view]);
  useEffect(() => {
    void reload();
    return () => { sequence.current++; };
  }, [reload]);
  async function submit() {
    if (!confirm || !editable || busy) return;
    setBusy(true);
    setSaved(false);
    try {
      await confirm.change();
      setRole(undefined);
      setSaved(true);
      window.dispatchEvent(new Event('bdp-policy-changed'));
      await reload();
    } catch (e) {
      if (!isAbortError(e)) setError(String(e) + ' · ' + t('perm.lock'));
    } finally { setBusy(false); setConfirm(undefined); }
  }
  const visible=policy?.permissions.filter(p=>(!risk || sensitive(p.code)) &&
    (p.code+' '+label(p.code)).toLowerCase().includes(query.trim().toLowerCase())) ?? [];
  const globalAction=(p:Permission)=>policy && editable && !p.protectedResource && (
    <button type="button" className="ops-link"
              aria-label={t('ux.globalResource')+' · '+p.code+' · '+t(p.enabled?'perm.inactive':'perm.active')}
              onClick={() => {
                const affected=policy.roles.filter(r=>r.permissions.includes(p.code));
                setConfirm({
                  action:t(p.enabled?'ux.globalOff':'ux.globalOn'),
                  description:<span className="grant-impact">
                    <strong>{label(p.code)}</strong>
                    <code>{p.kind} · {p.code}</code>
                    <span>{t(p.enabled?'perm.active':'perm.inactive')} → {t(p.enabled?'perm.inactive':'perm.active')}</span>
                    <span>{t('ux.globalImpact')}</span>
                    <span>{t('ux.directRoles')} ({affected.length})</span>
                    <span>{affected.map(r=><span key={r.code} className={r.code==='SUPER_ADMIN'?'grant-admin':''}>{r.code} </span>)}</span>
                  </span>,
                  change: async () => { await accessApi.togglePermission(p.code,!p.enabled,policy.revision); },
                });
              }}>{t(p.enabled?'perm.inactive':'perm.active')}</button>
  );
  const records=audit.filter(x=>[x.actor,x.action,x.outcome,x.detail].join(' ').toLowerCase().includes(historyQuery.trim().toLowerCase()));
  const views: View[] = ['role','matrix'];
  if (has('admin:user:view')) views.push('bind');
  if (has('admin:audit:view')) views.push('audit');

  return <div className="bd-work access-view space-y-3">
    <div className="bd-row access-nav">
      {views.map(v => <button key={v} className="bd-btn" aria-pressed={v === view} onClick={() => {
        setView(v); setSaved(false);
      }}>{t(`perm.${v}`)}</button>)}
      <button className="bd-btn ml-auto" disabled={busy} onClick={reload}><RefreshCw size={14}/>{t('common.refresh')}</button>
      {editable && <button className="bd-btn primary" disabled={!policy || busy} onClick={() => setRole(fresh)}><Plus size={15}/>{t('perm.add')}</button>}
    </div>
    {error && <p role="alert" className="bd-error">{error}</p>}
    {saved && <p className="bd-badge ok" role="status">{t('perm.saved')}</p>}
    {busy && <p role="status">{t('common.loading')}</p>}
    {policy && !busy && view === 'role' && <div className="bd-scroll"><table>
      <thead><tr><th>{t('perm.role')}</th><th>{t('perm.active')}</th><th>{t('perm.tree')}</th><th>{t('perm.choose')}</th></tr></thead>
      <tbody>{policy.roles.map(r => <tr key={r.code}>
        <td className="font-mono font-semibold">{r.code}</td>
        <td><span className={r.enabled ? 'bd-badge ok' : 'bd-badge'}>{t(r.enabled ? 'perm.active':'perm.inactive')}</span></td>
        <td>{r.permissions.length} / {policy.permissions.length}</td>
        <td><div className="bd-row">
          <button className="bd-btn" onClick={() => setRole(r)}>{t('perm.tree')}</button>
          {editable && <button className="bd-btn" onClick={() => setRole({...fresh, permissions:r.permissions})}><Copy size={13}/>{t('common.copy')}</button>}
          {editable && !r.builtin && <button className="bd-btn danger" onClick={() => {
            const linked = policy.bindings.filter(b => b.roleCode === r.code);
            if (linked.length) setError(t('perm.remove') + ' ' + linked.map(b => b.userId).join(', '));
            else setConfirm({description: t('common.delete') + ' ' + r.code, change: () => accessApi.remove(r.code,policy.revision)});
          }}><Trash2 size={13}/>{t('common.delete')}</button>}
        </div></td>
      </tr>)}</tbody>
    </table></div>}
    {policy && !busy && view === 'matrix' && <>
      <div className="matrix-explain"><p className="bd-muted">{t('ux.meaning')}</p><p>{t('ux.authLayers')}</p></div>
      <div className="bd-row matrix-filter"><label className="flex-1"><input ref={searchBox} type="search" aria-label={t('perm.search')} value={query} placeholder={t('perm.search')} onChange={e => setQuery(e.target.value)}/></label>
      <button className="bd-btn" aria-pressed={risk} onClick={()=>setRisk(!risk)}>{t("ux.sensitiveApi")}</button><span role="status">{visible.length}</span>
      {(query||risk)&&<button className="ops-link" data-testid="clear-matrix" onClick={()=>{setQuery('');setRisk(false);searchBox.current?.focus()}}>{t('ux.clearFilter')}</button>}</div>
      <section className="matrix-inspect" aria-label={t('perm.matrix')}>
        {selectedRole && <>
          <label>{t('perm.role')}
            <select data-testid="check-role" value={selectedRole.code} onChange={e=>setRoleCode(e.target.value)}>
              {policy.roles.map(r=><option key={r.code} value={r.code}>{r.code}</option>)}
            </select>
          </label>
          <p><strong>{selectedRole.code}</strong> · {t(selectedRole.enabled?'perm.active':'perm.inactive')}</p>
          <p className="bd-muted">{t('ux.roleScope')}</p>
          {inspectGrants(policy.permissions,visible,selectedRole).map(({code,both,rows})=>
            <article key={selectedRole.code+'/'+code} data-resource={code}>
              <h3>{label(code)}</h3>
              {both!==undefined && <p data-paired={both}>BUTTON + API · {t(both?'ux.pairYes':'ux.pairNo')}</p>}
              {both!==undefined && rows.length===1 && <p className="bd-muted">{t('ux.pairExplanation')}</p>}
              {rows.map(({resource:p,assigned})=><div className="grant-row" key={p.code}>
                <div><strong>{p.kind}</strong> · {t(assigned?'ux.assignedYes':'ux.assignedNo')}</div>
                <span>{t('ux.globalResource')} · {t(p.enabled?'perm.active':'perm.inactive')}</span>
                <code>{p.code}</code>
              </div>)}
              {editable && rows.some(({resource})=>!resource.protectedResource) &&
                <details><summary>{t('ux.globalManage')}</summary><p>{t('ux.globalImpact')}</p>
                  {rows.map(({resource:p})=>!p.protectedResource&&<div key={p.code}>{p.kind} · {globalAction(p)}</div>)}
                </details>}
            </article>
          )}
        </>}
        {(!visible.length||!selectedRole)&&<p role="status">{t('common.none')}</p>}
      </section>
      <div className="bd-scroll bd-matrix"><table>
        <thead><tr><th>{t('perm.tree')}</th><th className="global-resource">{t('ux.globalResource')}</th>{policy.roles.map(r => <th key={r.code}>{r.code}</th>)}</tr></thead>
        <tbody>{visible.map(p => <tr key={p.code}>
          <td className="min-w-44"><span className={'bd-badge '+(sensitive(p.code)?'fail':'')}>{p.kind}</span> {label(p.code)}<code className="block bd-muted">{p.code}</code></td>
          <td className="global-resource">
            <span>{t(p.enabled?'perm.active':'perm.inactive')}</span>
            {globalAction(p)}
          </td>
          {policy.roles.map(r => <td key={r.code}>{r.enabled && p.enabled && r.permissions.includes(p.code)
            ? <Check size={16} aria-label={t('perm.active')} className="text-emerald-600"/> : '—'}</td>)}
        </tr>)}</tbody>
      </table>{!visible.length && <p className="p-3">{t("common.none")}</p>}</div>
    </>}
    {policy && !busy && view === 'bind' && <Assignments policy={policy} editable={editable} users={users} environments={environments}
      save={(id,items) => setConfirm({description: t('perm.user') + ' #' + id + ' · ' + items.map(b => b.roleCode+' @ '+b.envScope).join(', '),
        change: () => accessApi.assign(id, items, policy.revision)})}/>}
    {view === 'audit' && !busy && <><input type="search" placeholder={t('perm.actor')+' / '+t('perm.action')+' / '+t('perm.outcome')} value={historyQuery} onChange={e=>searchHistory(e.target.value)}/><div className="bd-scroll"><table>
      <thead><tr><th>{t('perm.time')}</th><th>{t('perm.actor')}</th><th>{t('perm.action')}</th><th>{t('perm.outcome')}</th><th>{t('common.details')}</th></tr></thead>
      <tbody>{records.map((entry,i) => <tr key={i}><td>{formatDateTime(entry.createdAt)}</td><td>{entry.actor}</td><td>{entry.action}</td><td>{entry.outcome}</td><td>{entry.detail}</td></tr>)}</tbody>
    </table>{!records.length && <p className="p-4">{t('common.none')}</p>}</div></>}
    {policy && role && <RoleDrawer initial={role} policy={policy} editable={editable && role.code !== 'SUPER_ADMIN'}
      busy={busy} close={() => setRole(undefined)} error={error}
      save={next => setConfirm({description:next.code + ' · ' + next.permissions.length + ' · ' + t(next.enabled ? 'perm.active' : 'perm.inactive'),
        change:() => accessApi.saveRole(next,policy.revision)})}/>}
    <ConfirmDialog open={!!confirm} title={t('perm.review')} description={confirm?.description ?? ''}
      confirmLabel={confirm?.action??t('common.confirm')} cancelLabel={t('common.cancel')} busy={busy} onCancel={() => setConfirm(undefined)} onConfirm={submit}/>
  </div>;
}
