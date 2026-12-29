import { usePermission } from '../../security/PermissionGate';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Compass, Radio, HardDrive, TerminalSquare, Database, RefreshCw, AlertTriangle } from 'lucide-react';
import { bdpApi, isAbortError } from '../../api/client';
import type {
  ExplorerClusterDoris,
  ExplorerClusterHBase,
  ExplorerClusterKafka,
  UserRole,
} from '../../types/api';
import { useI18n } from '../../i18n/I18nContext';
import { KafkaExplorer } from './KafkaExplorer';
import { HBaseExplorer } from './HBaseExplorer';
import { HBaseSqlConsole } from './HBaseSqlConsole';
import { DorisSqlExplorer } from './DorisSqlExplorer';

type ExplorerTab = 'kafka' | 'hbase' | 'sql' | 'doris';

interface DataExplorerPageProps {
  userRole?: UserRole;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const DataExplorerPage: React.FC<DataExplorerPageProps> = ({ userRole = 'ADMIN', onNotify }) => {
  const { t } = useI18n();
  const { has, act } = usePermission();
  const canOpen = (tab: ExplorerTab) => tab === 'sql'
    ? has('tab:explorer:hbase') && act('explorer:hbase:sql')
    : has('tab:explorer:' + tab) && has('explorer:' + tab + ':view');
  const [tab, setTab] = useState(() => (['kafka', 'hbase', 'sql', 'doris'] as const).find(canOpen));
  const [kafkaClusters, setKafkaClusters] = useState<ExplorerClusterKafka[]>([]);
  const [hbaseClusters, setHBaseClusters] = useState<ExplorerClusterHBase[]>([]);
  const [dorisClusters, setDorisClusters] = useState<ExplorerClusterDoris[]>([]);
  const [selectedKafkaId, setSelectedKafkaId] = useState<string>('');
  const [selectedHBaseId, setSelectedHBaseId] = useState<string>('');
  const [selectedDorisId, setSelectedDorisId] = useState<string>('');
  const [sqlSeed, setSqlSeed] = useState<{ sql: string; nonce: number } | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const loadClusters = useCallback(async () => {
    setLoading(true);
    try {
      const res = await bdpApi.explorerClusters();
      const dorisList = res.doris ?? [];
      setKafkaClusters(res.kafka);
      setHBaseClusters(res.hbase);
      setDorisClusters(dorisList);
      setSelectedKafkaId((prev) => (prev && res.kafka.some((c) => c.id === prev) ? prev : res.kafka[0]?.id || ''));
      setSelectedHBaseId((prev) => (prev && res.hbase.some((c) => c.id === prev) ? prev : res.hbase[0]?.id || ''));
      setSelectedDorisId((prev) => (prev && dorisList.some((c) => c.id === prev) ? prev : dorisList[0]?.id || ''));
      setError(null);
    } catch (err) {
      if (!isAbortError(err)) {
        setError(err instanceof Error ? err.message : String(err));
      }
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadClusters();
  }, [loadClusters]);

  const handleOpenInSql = (tableName: string) => {
    if (!canOpen('sql')) return;
    const quoted = tableName.includes(':') ? `\`${tableName}\`` : tableName;
    setSqlSeed({ sql: `SELECT * FROM ${quoted} LIMIT 50`, nonce: Date.now() });
    setTab('sql');
  };

  const tabs: Array<{
    id: ExplorerTab;
    label: string;
    icon: React.FC<{ className?: string }>;
    accent: string;
  }> = [
    { id: 'kafka', label: t('exp.tabKafka'), icon: Radio, accent: 'from-sky-500 to-cyan-400' },
    { id: 'hbase', label: t('exp.tabHBase'), icon: HardDrive, accent: 'from-emerald-500 to-teal-400' },
    { id: 'sql', label: t('exp.tabSql'), icon: TerminalSquare, accent: 'from-indigo-500 to-violet-400' },
    { id: 'doris', label: t('exp.tabDoris'), icon: Database, accent: 'from-amber-500 to-orange-500' },
  ];

  const isKafka = tab === 'kafka';
  const isDoris = tab === 'doris';

  const selectedDorisCluster = useMemo(
    () => dorisClusters.find((c) => c.id === selectedDorisId),
    [dorisClusters, selectedDorisId],
  );

  const activeClusterId = isKafka ? selectedKafkaId : isDoris ? selectedDorisId : selectedHBaseId;

  return (
    <div className="space-y-4 md:space-y-5" data-testid="data-explorer-page">
      {/* Header & Controls */}
      <div className="rounded-3xl border border-slate-200/80 dark:border-slate-800/80 bg-white/85 dark:bg-slate-900/75 backdrop-blur-xl p-4 sm:p-5 shadow-sm">
        <div className="flex flex-col lg:flex-row lg:items-center justify-between gap-4">
          <div className="flex items-start gap-3 min-w-0">
            <span className="w-10 h-10 rounded-2xl bg-gradient-to-br from-cyan-500 via-sky-500 to-indigo-500 text-white flex items-center justify-center shadow-md shadow-sky-500/20 shrink-0">
              <Compass className="w-5 h-5" />
            </span>
            <div className="min-w-0">
              <h1 className="text-lg sm:text-xl font-bold text-slate-900 dark:text-white tracking-tight">
                {t('exp.title')}
              </h1>
              <p className="text-xs sm:text-sm text-slate-500 dark:text-slate-400 mt-0.5">{t('exp.subtitle')}</p>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2 min-w-0 max-w-full">
            {/* Cluster Selector */}
            <label className="inline-flex items-center gap-2 min-w-0 max-w-full text-xs text-slate-500 dark:text-slate-400">
              <span className="hidden sm:inline whitespace-nowrap shrink-0">{t('exp.cluster')}</span>
              {isKafka ? (
                <select
                  aria-label={t('exp.cluster')}
                  value={selectedKafkaId}
                  onChange={(e) => setSelectedKafkaId(e.target.value)}
                  data-testid="explorer-kafka-cluster-select"
                  className="min-h-[38px] max-w-full px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500/30"
                >
                  {kafkaClusters.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name} ({c.bootstrapServers})
                    </option>
                  ))}
                </select>
              ) : isDoris ? (
                <select
                  aria-label={t('exp.cluster')}
                  value={selectedDorisId}
                  onChange={(e) => setSelectedDorisId(e.target.value)}
                  data-testid="explorer-doris-cluster-select"
                  className="min-h-[38px] max-w-full px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-amber-500/30"
                >
                  {dorisClusters.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name} ({c.feHost}:{c.queryPort})
                    </option>
                  ))}
                </select>
              ) : (
                <select
                  aria-label={t('exp.cluster')}
                  value={selectedHBaseId}
                  onChange={(e) => setSelectedHBaseId(e.target.value)}
                  data-testid="explorer-hbase-cluster-select"
                  className="min-h-[38px] max-w-full px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-emerald-500/30"
                >
                  {hbaseClusters.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name} ({c.zkQuorum}:{c.zkPort})
                    </option>
                  ))}
                </select>
              )}
            </label>

            <button
              type="button"
              onClick={loadClusters}
              disabled={loading}
              className="min-h-[38px] px-3 rounded-xl bg-white dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-slate-600 dark:text-slate-300 hover:bg-slate-50 dark:hover:bg-slate-700 inline-flex items-center gap-1.5 text-xs font-medium transition shrink-0"
            >
              <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
              <span className="hidden sm:inline">{t('exp.refresh')}</span>
            </button>
          </div>
        </div>

        {/* Mode Tabs */}
        <div className="mt-4 pt-3 border-t border-slate-200/70 dark:border-slate-800/70 flex flex-wrap gap-2" role="tablist">
          {tabs.filter(item => canOpen(item.id)).map((item) => {
            const Icon = item.icon;
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                role="tab"
                aria-selected={active}
                data-testid={`explorer-tab-${item.id}`}
                onClick={() => setTab(item.id)}
                className={`min-h-[40px] px-4 rounded-xl inline-flex items-center gap-2 text-sm font-medium transition-all ${
                  active
                    ? `bg-gradient-to-r ${item.accent} text-white shadow-sm`
                    : 'bg-slate-100/80 dark:bg-slate-800/70 text-slate-600 dark:text-slate-300 hover:bg-slate-200/70 dark:hover:bg-slate-800'
                }`}
              >
                <Icon className="w-4 h-4" />
                <span>{item.label}</span>
              </button>
            );
          })}
        </div>
      </div>

      {error && (
        <div className="rounded-2xl border border-amber-300 dark:border-amber-500/40 bg-amber-50 dark:bg-amber-500/10 p-4 flex items-center gap-3 text-sm text-amber-800 dark:text-amber-200">
          <AlertTriangle className="w-4 h-4 shrink-0" />
          <span className="flex-1">{error}</span>
          <button
            type="button"
            onClick={loadClusters}
            className="px-3 py-1 rounded-lg bg-amber-200/70 dark:bg-amber-500/20 text-xs font-semibold hover:opacity-90"
          >
            {t('common.retry')}
          </button>
        </div>
      )}

      {!loading && !activeClusterId && (
        <div className="rounded-2xl border border-dashed border-slate-300 dark:border-slate-700 p-10 text-center text-sm text-slate-500">
          {t('exp.noCluster')}
        </div>
      )}

      {tab === 'kafka' && selectedKafkaId && (
        <KafkaExplorer clusterId={selectedKafkaId} userRole={userRole} onNotify={onNotify} />
      )}
      {tab === 'hbase' && selectedHBaseId && (
        <HBaseExplorer clusterId={selectedHBaseId} onOpenInSql={handleOpenInSql} onNotify={onNotify} />
      )}
      {tab === 'sql' && selectedHBaseId && (
        <HBaseSqlConsole clusterId={selectedHBaseId} seed={sqlSeed} onNotify={onNotify} />
      )}
      {tab === 'doris' && selectedDorisId && (
        <DorisSqlExplorer
          key={selectedDorisId}
          clusterId={selectedDorisId}
          defaultDatabase={selectedDorisCluster?.defaultDatabase}
          onNotify={onNotify}
        />
      )}
    </div>
  );
};
