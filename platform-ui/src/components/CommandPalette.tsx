import React, { useEffect, useMemo, useRef, useState } from 'react';
import { usePermission } from '../security/PermissionGate';
import { mayOpen } from '../security/policy';
import { createPortal } from 'react-dom';
import {
  Search,
  LayoutGrid,
  Database,
  Activity,
  SlidersHorizontal,
  Sun,
  Moon,
  RefreshCw,
  Globe,
  Clock,
  Sparkles,
  CornerDownLeft,
  X,
  Compass,
  Shield,
  Layers,
} from 'lucide-react';
import { useModalBehavior } from '../hooks/useModalBehavior';
import { LOCALE_OPTIONS, useI18n, type Locale } from '../i18n/I18nContext';
import { useTheme } from '../theme/ThemeContext';
import type { EnvironmentItem, DatasourceAsset, FeatureMeta } from '../types/api';
import { offlineApi } from '../api/offline';
import type { NavModule } from '../App';

interface CommandItem {
  id: string;
  group: 'nav' | 'actions' | 'features' | 'tasks';
  label: string;
  hint?: string;
  keywords: string;
  icon: React.FC<{ className?: string }>;
  action: () => void;
}

interface CommandPaletteProps {
  open: boolean;
  onClose: () => void;
  isAdmin?: boolean;
  environments?: EnvironmentItem[];
  activeEnvCode?: string;
  features: FeatureMeta[];
  autoRefresh: boolean;
  assets?:DatasourceAsset[];
  onAsset?:(code:string)=>void;
  onDesign?:()=>void;
  onTask?: (id:number) => void;
  onNavigate: (target: NavModule) => void;
  onSwitchEnvironment?: (envCode: string) => void;
  onRefreshAll: () => void;
  onToggleAutoRefresh: () => void;
}

export const CommandPalette: React.FC<CommandPaletteProps> = ({
  open,
  onClose,
  isAdmin = false,
  environments = [],
  activeEnvCode = '',
  features,
  autoRefresh,
  onNavigate,
  onDesign,onTask,assets=[],onAsset,
  onSwitchEnvironment,
  onRefreshAll,
  onToggleAutoRefresh,
}) => {
  const { locale, setLocale, t } = useI18n();
  const { grants } = usePermission();
  const { isDark, toggleTheme } = useTheme();
  const inputRef = useRef<HTMLInputElement | null>(null);
  const [query, setQuery] = useState('');
  const [activeIndex, setActiveIndex] = useState(0);

  const containerRef = useModalBehavior(open, onClose, { initialFocusRef: inputRef });

  useEffect(() => {
    if (open) {
      setQuery('');
      setActiveIndex(0);
    }
  }, [open]);

  // 搜尋只保留識別碼和名稱。對話框關閉、撤權或環境切換時丟棄延遲的清單。
  const [tasks,setTasks]=useState<{id:number;name:string;code:string}[]>([]);
  const canSearch=mayOpen(grants,'scheduler') && grants.has('scheduler:task:view') && grants.has('tab:scheduler:task');
  useEffect(()=>{
    let live=true;
    setTasks([]);
    if(open && canSearch && activeEnvCode) void offlineApi.tasks().then(list=>{
      if(live) setTasks(list.map(({id,code,draft})=>({id,code,name:draft.name})));
    }).catch(()=>{ if(live) setTasks([]); });
    return ()=>{live=false;};
  },[open,canSearch,activeEnvCode]);
  const allItems = useMemo<CommandItem[]>(() => {
    const items: CommandItem[] = [
      {
        id: 'nav-ops',
        group: 'nav',
        label: t('nav.opsFull'),
        hint: '/ops',
        keywords: `ops overview cluster health 概覽 總覽 監控 運維 doris kafka flink hbase`,
        icon: LayoutGrid,
        action: () => onNavigate('ops'),
      },
      {
        id: 'nav-datasources',
        group: 'nav',
        label: t('nav.datasourcesFull'),
        hint: '/datasources',
        keywords: `datasources sources kafka doris hbase 數據源 維表 資產`,
        icon: Database,
        action: () => onNavigate('datasources'),
      },
      {
        id: 'nav-jobs',
        group: 'nav',
        label: t('nav.jobsFull'),
        hint: '/jobs',
        keywords: `jobs compute flink kafka 作業 任務`,
        icon: Activity,
        action: () => onNavigate('jobs'),
      },
      {
        id: 'nav-features',
        group: 'nav',
        label: t('nav.featuresFull'),
        hint: '/features',
        keywords: `features ai studio 特徵 工作台`,
        icon: SlidersHorizontal,
        action: () => onNavigate('features'),
      },
      {
        id: 'nav-explorer',
        group: 'nav',
        label: t('nav.explorerFull'),
        hint: '/explorer',
        keywords: `explorer kafka hbase sql topic table 瀏覽 瀏覽器 浏览 查數據`,
        icon: Compass,
        action: () => onNavigate('explorer'),
      },
      {
        id: 'nav-scheduler', group: 'nav', label: t('nav.schedulerFull'),
        hint: '/offline-tasks', keywords: 'DataStudio SQL DAG 離線任務 离线任务 Offline tasks バッチ処理 数據開發 數據開發 数据开发 Data development データ開発', icon: Layers,
        action: () => onNavigate('scheduler'),
      },
      ...(onDesign?[{id:'nav-integration',group:'nav' as const,label:t('ux.integrate'),
        hint:'/offline-tasks?view=integration',icon:Layers,action:onDesign,
        keywords:'Kafka Flink 實時集成 实时集成 實時數據集成 实时数据集成 streaming integration リアルタイム連携'}]:[]),
      ...(isAdmin
        ? [
            {
              id: 'nav-admin',
              group: 'nav' as const,
              label: t('nav.adminFull'),
              hint: '/admin',
              keywords: `admin environments clusters users audit plugins 管理 環境 集群 用戶 審計`,
              icon: Shield,
              action: () => onNavigate('admin'),
            },
          ]
        : []),
      ...environments
        .filter((env) => env.status === 'ACTIVE' && onSwitchEnvironment)
        .map((env) => ({
          id: `env-${env.envCode}`,
          group: 'actions' as const,
          label: `${t('env.label')}: ${env.envName}`,
          hint: env.envCode === activeEnvCode ? `${env.envCode} ✓` : env.envCode,
          keywords: `env environment ${env.envCode} ${env.envName} 環境 环境`,
          icon: Layers,
          action: () => onSwitchEnvironment?.(env.envCode),
        })),
      {
        id: 'act-theme',
        group: 'actions',
        label: t('cmd.toggleTheme'),
        hint: isDark ? `${t('theme.night')} → ${t('theme.day')}` : `${t('theme.day')} → ${t('theme.night')}`,
        keywords: `theme dark light day night 主題 日間 夜間 暗色 亮色 夜 日 ライト ダーク`,
        icon: isDark ? Sun : Moon,
        action: () => toggleTheme(),
      },
      {
        id: 'act-sync',
        group: 'actions',
        label: t('app.sync'),
        keywords: `sync refresh reload 同步 刷新 重新整理`,
        icon: RefreshCw,
        action: () => onRefreshAll(),
      },
      {
        id: 'act-autorefresh',
        group: 'actions',
        label: t('cmd.toggleAutoRefresh'),
        hint: autoRefresh ? 'ON → OFF' : 'OFF → ON',
        keywords: `auto refresh poll 自動 巡檢`,
        icon: Clock,
        action: () => onToggleAutoRefresh(),
      },
      ...LOCALE_OPTIONS.map((opt) => ({
        id: `lang-${opt.code}`,
        group: 'actions' as const,
        label: t('cmd.switchLanguage', { lang: opt.label }),
        hint: opt.code === locale ? '✓' : opt.shortLabel,
        keywords: `language locale ${opt.code} ${opt.label} ${opt.shortLabel} 語言 语言 言語`,
        icon: Globe,
        action: () => setLocale(opt.code as Locale),
      })),
      ...(canSearch ? tasks.map(({id,code,name})=>({
        id:'task-'+id,group:'tasks' as const,label:name,hint:code,keywords:code+' '+name,icon:Layers,
        action:()=>onTask?.(id),
      })):[]),
      ...(mayOpen(grants,'datasources') && onAsset ? assets.map(d=>({
        id:'asset-'+d.id, group:'actions' as const, label:d.datasourceName, hint:d.datasourceCode,
        keywords:[d.datasourceCode,d.datasourceName,d.tableName,d.datasourceType].join(' '), icon:Database,
        action:()=>onAsset(d.datasourceCode),
      })):[]),
      ...features.map((f) => ({
        id: `feat-${f.id}`,
        group: 'features' as const,
        label: f.featureName || f.featureCode,
        hint: f.featureCode,
        keywords: `${f.featureCode} ${f.featureName} ${f.metricType} ${f.windowType}`,
        icon: Sparkles,
        action: () => onNavigate('features'),
      })),
    ];
    return items.filter(item => item.group === 'nav'
      ? mayOpen(grants, item.id==='nav-integration'?'scheduler':item.id.slice(4))
      : item.group !== 'features' || mayOpen(grants, 'features'));
  }, [
    grants,onDesign,tasks,canSearch,onTask,assets,onAsset,
    t,
    isAdmin,
    environments,
    activeEnvCode,
    isDark,
    autoRefresh,
    locale,
    features,
    onNavigate,
    onSwitchEnvironment,
    toggleTheme,
    onRefreshAll,
    onToggleAutoRefresh,
    setLocale,
  ]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return allItems;
    return allItems.filter(
      (item) =>
        item.label.toLowerCase().includes(q) ||
        (item.hint && item.hint.toLowerCase().includes(q)) ||
        item.keywords.toLowerCase().includes(q),
    );
  }, [allItems, query]);

  useEffect(() => {
    setActiveIndex(0);
  }, [query]);

  const runItem = (item: CommandItem) => {
    item.action();
    onClose();
  };

  const handleInputKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setActiveIndex((prev) => (filtered.length === 0 ? 0 : (prev + 1) % filtered.length));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActiveIndex((prev) => (filtered.length === 0 ? 0 : (prev - 1 + filtered.length) % filtered.length));
    } else if (e.key === 'Enter' && filtered[activeIndex]) {
      e.preventDefault();
      runItem(filtered[activeIndex]);
    }
  };

  if (!open) return null;

  const groupLabels: Record<CommandItem['group'], string> = {
    nav: t('cmd.groupNav'),
    actions: t('cmd.groupActions'),
    tasks: t('off.studio'),
    features: t('cmd.groupFeatures'),
  };

  const groups: CommandItem['group'][] = ['nav', 'actions', 'tasks', 'features'];
  let runningIdx = -1;

  return createPortal(
    <div
      className="fixed inset-0 !mt-0 z-[60] bg-slate-900/50 dark:bg-black/70 backdrop-blur-sm flex items-end sm:items-start sm:justify-center sm:pt-[14vh] p-0 sm:p-4"
      role="dialog"
      aria-modal="true"
      aria-label={t('cmd.open')}
      data-testid="command-palette-overlay"
      onClick={onClose}
    >
      <div
        ref={containerRef}
        className="w-full sm:max-w-xl max-h-[82dvh] sm:max-h-[70vh] bg-white dark:bg-slate-900 border-t sm:border border-slate-200 dark:border-slate-700/80 rounded-t-3xl sm:rounded-2xl shadow-2xl overflow-hidden flex flex-col safe-bottom"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="flex items-center gap-3 px-4 py-3.5 border-b border-slate-200 dark:border-slate-800 shrink-0">
          <Search className="w-4.5 h-4.5 text-slate-400 shrink-0" />
          <input
            ref={inputRef}
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            onKeyDown={handleInputKeyDown}
            placeholder={t('cmd.placeholder')}
            data-testid="command-palette-input"
            className="flex-1 bg-transparent text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none"
          />
          <kbd className="hidden sm:inline-flex items-center px-1.5 py-0.5 rounded-md text-[10px] font-mono bg-slate-100 text-slate-500 border border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700">
            Esc
          </kbd>
          <button
            type="button"
            onClick={onClose}
            aria-label={t('common.close')}
            className="sm:hidden p-1.5 rounded-lg text-slate-400 hover:text-slate-700 dark:hover:text-white hover:bg-slate-100 dark:hover:bg-slate-800"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <div className="flex-1 overflow-y-auto p-2 space-y-2" role="listbox">
          {filtered.length === 0 ? (
            <div className="py-10 text-center text-sm text-slate-500 dark:text-slate-400">
              {t('cmd.noResults')}
            </div>
          ) : (
            groups.map((grp) => {
              const items = filtered.filter((i) => i.group === grp);
              if (items.length === 0) return null;
              return (
                <div key={grp}>
                  <div className="px-3 py-1 text-[11px] font-semibold uppercase tracking-wider text-slate-400 dark:text-slate-500">
                    {groupLabels[grp]}
                  </div>
                  <div className="space-y-0.5">
                    {items.map((item) => {
                      runningIdx += 1;
                      const currentIdx = runningIdx;
                      const Icon = item.icon;
                      const isActive = currentIdx === activeIndex;
                      return (
                        <button
                          key={item.id}
                          type="button"
                          role="option"
                          aria-selected={isActive}
                          onMouseEnter={() => setActiveIndex(currentIdx)}
                          onClick={() => runItem(item)}
                          data-testid={`cmd-item-${item.id}`}
                          className={`w-full flex items-center gap-3 px-3 py-2.5 rounded-xl text-left text-sm transition ${
                            isActive
                              ? 'bg-sky-50 text-sky-700 dark:bg-sky-500/15 dark:text-cyan-300'
                              : 'text-slate-700 hover:bg-slate-100/80 dark:text-slate-200 dark:hover:bg-slate-800/70'
                          }`}
                        >
                          <Icon className="w-4 h-4 shrink-0 opacity-80" />
                          <span className="flex-1 min-w-0 truncate font-medium">{item.label}</span>
                          {item.hint && (
                            <span className="text-[11px] font-mono text-slate-400 dark:text-slate-500 truncate max-w-[160px]">
                              {item.hint}
                            </span>
                          )}
                          {isActive && <CornerDownLeft className="w-3.5 h-3.5 shrink-0 opacity-70" />}
                        </button>
                      );
                    })}
                  </div>
                </div>
              );
            })
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
};
