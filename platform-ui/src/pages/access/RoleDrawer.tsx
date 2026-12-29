import { sensitive, useResourceLabel } from './labels';
import { useState } from 'react';
import { ChevronDown, ChevronRight, ShieldAlert } from 'lucide-react';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import { useI18n } from '../../i18n/I18nContext';
import { descendants, diff, toggleGrant, type Policy, type Role } from './model';

/** 顯示操作前後的精確權限差集，新增 API 一律警示，避免漏標新能力。 */
export function Changes({added, removed}: ReturnType<typeof diff>) {
  const { t } = useI18n();
  const risky = [...added,...removed].filter(sensitive);
  const label=useResourceLabel();
  return <div className="space-y-1 text-xs">
    {risky.length>0 && <div role="alert" className="bd-row text-amber-700 dark:text-amber-300"><ShieldAlert size={16}/>{t('perm.warn')} · {risky.map(label).join(' · ')}</div>}
    <div className="text-emerald-700 dark:text-emerald-300">+ {t('perm.grant')} ({added.length}) {added.join(' · ')}</div>
    <div className="text-rose-700 dark:text-rose-300">− {t('perm.revoke')} ({removed.length}) {removed.join(' · ')}</div>
  </div>;
}

export function RoleDrawer({policy, initial, close, save, editable, busy, error}: {
  policy: Policy; initial: Role; close: () => void; save: (role: Role) => void;
  editable: boolean; busy: boolean; error: string;
}) {
  const { t } = useI18n();
  const [role, setRole] = useState(initial);
  const [filter, setFilter] = useState('');
  const [open, setOpen] = useState<string[]>([]);
  const label=useResourceLabel();
  const tree = policy.permissions;
  const working = role.permissions;
  const original = policy.roles.find(r => r.code === initial.code);
  const duplicate = !original && policy.roles.some(r => r.code === role.code);
  const update = (code: string | null, checked: boolean) => setRole({
    ...role, permissions: toggleGrant(tree, working, code, checked),
  });
  const query = filter.toLowerCase().trim();
  const changes = diff(original?.permissions ?? [], working);
  const dirty = changes.added.length || changes.removed.length || original?.enabled !== role.enabled;

  /** 半選只計算 UI 子樹；API 必須明確勾選，已授權 API 數另行列出。 */
  function branch(parent: string | null, depth = 0): React.ReactNode {
    if (depth > 3) return null;
    return tree.filter(item => item.parentCode === parent).map(item => {
      const code = item.code;
      const children = descendants(tree, code);
      if (!children.some(p => (p.code+" "+label(p.code)).toLowerCase().includes(query))) return null;
      const ui = children.filter(child => child.kind !== 'API' || child.code === code);
      const selected = ui.filter(child => working.includes(child.code)).length;
      const expanded = !!query || open.includes(code);
      const api = children.filter(p => p.kind === 'API' && working.includes(p.code)).length;
      return <div key={code} className={depth ? 'pl-2 sm:pl-5 border-l border-slate-200 dark:border-slate-800' : ''}>
        <div className="flex items-center gap-2 py-1 hover:bg-slate-100 dark:hover:bg-slate-900 rounded">
          {children.length > 1 && <button className="p-1" disabled={!!query} aria-expanded={expanded} aria-label={code}
            onClick={() => setOpen(expanded ? open.filter(o => o !== code) : [...open, code])}>
            {expanded ? <ChevronDown size={16}/> : <ChevronRight size={16}/>}
          </button>}
          <label className="flex items-center gap-2 cursor-pointer min-h-8">
            <input type="checkbox" disabled={!editable || !item.enabled || busy}
              ref={ref => { if (ref) ref.indeterminate = selected > 0 && selected < ui.length; }}
              checked={selected === ui.length} onChange={event => update(code, event.target.checked)}/>
            <span className={'bd-badge ' + (item.kind === 'API' ? 'active' : '')}>{item.kind}</span>
            <span>{label(code)}<code className="block bd-muted">{code}</code></span>
          </label>
          {!!api && item.kind !== 'API' && <span className="ml-auto bd-muted">{api} API</span>}
        </div>
        {expanded && branch(code, depth + 1)}
      </div>;
    });
  }
  return <WorkbenchDrawer title={t('perm.tree') + ' · ' + (role.code || t('perm.add'))} close={close}>
    <div className="bd-grid">
      <label className="bd-label">{t('perm.code')}<input required value={role.code} maxLength={64} disabled={!!original || !editable}
        onChange={e => setRole({...role, code: e.target.value.toUpperCase()})}/></label>
      <label className="bd-row"><input type="checkbox" checked={role.enabled} disabled={!editable}
        onChange={e => setRole({...role, enabled: e.target.checked})}/>{t('perm.active')}</label>
    </div>
    <p className="bd-muted">{t('perm.hint')}</p>
    <input type="search" value={filter} placeholder={t('perm.search')} onChange={e => setFilter(e.target.value)}/>
    <div className="bd-row">
      <button className="bd-btn" onClick={() => setOpen(tree.map(x => x.code))}>{t('common.expand')}</button>
      <button className="bd-btn" onClick={() => setOpen([])}>{t('common.collapse')}</button>
      {editable && <>
        <button className="bd-btn" onClick={() => update(null,true)}>{t('perm.all')}</button>
        <button className="bd-btn" onClick={() => update(null,false)}>{t('perm.clear')}</button>
      </>}
    </div>
    <div className="bd-scroll p-2">{branch(null)}</div>
    {editable && <div className="sticky bottom-0 py-3 bg-white dark:bg-slate-950 space-y-2 max-h-[35vh] overflow-auto">
      <Changes {...changes}/>
      {error && <p className="bd-error" role="alert">{error}</p>}
      <button className="bd-btn primary" disabled={busy || !dirty || duplicate || !/^[A-Z][A-Z0-9_]{1,63}$/.test(role.code)}
        onClick={() => save(role)}>{t('common.save')}</button>
    </div>}
  </WorkbenchDrawer>;
}
