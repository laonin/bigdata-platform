import { usePermission } from '../../security/PermissionGate';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  Plus,
  RefreshCw,
  Search,
  Send,
  ChevronDown,
  ChevronRight,
  Radio,
  Lock,
  Layers,
  Users,
  X,
  Play,
  Square,
  ShieldCheck,
} from 'lucide-react';
import { bdpApi, isAbortError } from '../../api/client';
import type {
  KafkaConsumerGroupDetail,
  KafkaConsumerGroupSummary,
  KafkaMessageItem,
  KafkaOverview,
  KafkaTopicDetail,
  KafkaTopicSummary,
  UserRole,
} from '../../types/api';
import { useI18n } from '../../i18n/I18nContext';
import { useModalBehavior } from '../../hooks/useModalBehavior';
import { ValueViewer } from '../../components/explorer/ValueViewer';

type KafkaSubView = 'overview' | 'topics' | 'groups';
type TopicDetailTab = 'messages' | 'partitions' | 'configs' | 'groups' | 'produce';

interface KafkaExplorerProps {
  clusterId: string;
  userRole?: UserRole;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const KafkaExplorer: React.FC<KafkaExplorerProps> = ({ clusterId, userRole = 'ADMIN', onNotify }) => {
  const { t } = useI18n();
  const { act } = usePermission();
  const canCreate = act('explorer:kafka:create');
  const canProduce = act('explorer:kafka:produce');
  const canMutate = canCreate || canProduce;
  const [subView, setSubView] = useState<KafkaSubView>('topics');
  const [overview, setOverview] = useState<KafkaOverview | null>(null);
  const [topics, setTopics] = useState<KafkaTopicSummary[]>([]);
  const [groups, setGroups] = useState<KafkaConsumerGroupSummary[]>([]);
  const [includeInternal, setIncludeInternal] = useState(false);
  const [topicFilter, setTopicFilter] = useState('');
  const [selectedTopic, setSelectedTopic] = useState<string>('');
  const [topicDetail, setTopicDetail] = useState<KafkaTopicDetail | null>(null);
  const [detailTab, setDetailTab] = useState<TopicDetailTab>('messages');
  const [loadingList, setLoadingList] = useState(false);

  // Messages state
  const [seekMode, setSeekMode] = useState<'LATEST' | 'EARLIEST' | 'OFFSET' | 'TIMESTAMP'>('LATEST');
  const [partition, setPartition] = useState(-1);
  const [seekOffset, setSeekOffset] = useState('');
  const [seekTs, setSeekTs] = useState('');
  const [limit, setLimit] = useState(50);
  const [keyword, setKeyword] = useState('');
  const [messages, setMessages] = useState<KafkaMessageItem[]>([]);
  const [msgMeta, setMsgMeta] = useState<{ scanned: number; truncated: boolean; elapsedMs: number } | null>(null);
  const [loadingMsgs, setLoadingMsgs] = useState(false);
  const [expandedMsg, setExpandedMsg] = useState<Set<string>>(new Set());
  const [liveTail, setLiveTail] = useState(false);

  // Produce state
  const [prodKey, setProdKey] = useState('');
  const [prodVal, setProdVal] = useState('{\n  "event": "explorer_test"\n}');
  const [prodPartition, setProdPartition] = useState('');
  const [prodHeaders, setProdHeaders] = useState('');
  const [sending, setSending] = useState(false);

  // Create topic modal
  const [createOpen, setCreateOpen] = useState(false);
  const [newTopicName, setNewTopicName] = useState('');
  const [newPartitions, setNewPartitions] = useState(1);
  const [newRf, setNewRf] = useState(1);
  const [creating, setCreating] = useState(false);
  const createInputRef = useRef<HTMLInputElement | null>(null);
  const createModalRef = useModalBehavior(createOpen, () => setCreateOpen(false), { initialFocusRef: createInputRef });

  // Consumer group detail
  const [selectedGroupId, setSelectedGroupId] = useState<string | null>(null);
  const [groupDetail, setGroupDetail] = useState<KafkaConsumerGroupDetail | null>(null);

  const [topicsFailed,setTopicsFailed]=useState(false);
  const loadTopics = useCallback(async () => {
    setLoadingList(true);
    try {
      const [ov, ts] = await Promise.all([
        bdpApi.kafkaOverview(clusterId),
        bdpApi.kafkaTopics(clusterId, includeInternal),
      ]);
      setTopicsFailed(false);
      setOverview(ov);
      setTopics(ts);
      setSelectedTopic((prev) => {
        if (prev && ts.some((item) => item.name === prev)) return prev;
        return ts[0]?.name || '';
      });
    } catch (err) {
      if (!isAbortError(err)) {
        setTopicsFailed(true);
      }
    } finally {
      setLoadingList(false);
    }
  }, [clusterId, includeInternal]);

  const loadGroups = useCallback(async () => {
    try {
      setGroups(await bdpApi.kafkaConsumerGroups(clusterId));
    } catch (err) {
      onNotify('error', 'Kafka Groups', err instanceof Error ? err.message : String(err));
    }
  }, [clusterId, onNotify]);

  useEffect(() => {
    loadTopics();
  }, [loadTopics]);

  useEffect(() => {
    if (subView === 'groups') {
      loadGroups();
    }
  }, [subView, loadGroups]);

  const loadTopicDetail = useCallback(
    async (name: string) => {
      if (!name) {
        setTopicDetail(null);
        return;
      }
      try {
        setTopicDetail(await bdpApi.kafkaTopicDetail(clusterId, name));
      } catch (err) {
        onNotify('error', name, err instanceof Error ? err.message : String(err));
      }
    },
    [clusterId, onNotify],
  );

  const fetchMessages = useCallback(
    async (silent = false) => {
      if (!selectedTopic) return;
      if (!silent) setLoadingMsgs(true);
      try {
        const res = await bdpApi.kafkaBrowseMessages(clusterId, selectedTopic, {
          partition,
          seek: seekMode,
          offset: seekMode === 'OFFSET' && seekOffset !== '' ? Number(seekOffset) : undefined,
          timestamp: seekMode === 'TIMESTAMP' && seekTs !== '' ? Number(seekTs) : undefined,
          limit,
          keyword,
        });
        setMessages(res.messages);
        setMsgMeta({ scanned: res.scannedCount, truncated: res.truncated, elapsedMs: res.elapsedMs });
      } catch (err) {
        if (!silent) onNotify('error', selectedTopic, err instanceof Error ? err.message : String(err));
      } finally {
        if (!silent) setLoadingMsgs(false);
      }
    },
    [clusterId, selectedTopic, partition, seekMode, seekOffset, seekTs, limit, keyword, onNotify],
  );

  useEffect(() => {
    setLiveTail(false);
    setExpandedMsg(new Set());
    if (selectedTopic) {
      loadTopicDetail(selectedTopic);
      fetchMessages();
    }
  }, [selectedTopic, clusterId]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!liveTail || !selectedTopic || detailTab !== 'messages') return;
    const id = setInterval(() => {
      if (document.visibilityState === 'visible') {
        fetchMessages(true);
      }
    }, 3000);
    return () => clearInterval(id);
  }, [liveTail, selectedTopic, detailTab, fetchMessages]);

  const handleProduce = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedTopic) return;
    let headers: Record<string, string> | undefined;
    if (prodHeaders.trim()) {
      try {
        headers = JSON.parse(prodHeaders) as Record<string, string>;
      } catch {
        onNotify('error', t('exp.k.headers'), 'Invalid JSON');
        return;
      }
    }
    setSending(true);
    try {
      const res = await bdpApi.kafkaProduceMessage(clusterId, selectedTopic, {
        key: prodKey === '' ? undefined : prodKey,
        value: prodVal,
        partition: prodPartition === '' ? undefined : Number(prodPartition),
        headers,
      });
      onNotify(
        'success',
        t('exp.k.produced', { topic: res.topic, partition: res.partition, offset: res.offset }),
      );
      loadTopicDetail(selectedTopic);
      fetchMessages();
      setDetailTab('messages');
    } catch (err) {
      onNotify('error', t('exp.k.produce'), err instanceof Error ? err.message : String(err));
    } finally {
      setSending(false);
    }
  };

  const handleCreateTopic = async (e: React.FormEvent) => {
    e.preventDefault();
    setCreating(true);
    try {
      const created = await bdpApi.kafkaCreateTopic(clusterId, {
        name: newTopicName.trim(),
        partitions: newPartitions,
        replicationFactor: newRf,
      });
      onNotify('success', t('exp.k.topicCreated', { name: created.name }));
      setCreateOpen(false);
      setNewTopicName('');
      await loadTopics();
      setSelectedTopic(created.name);
      setSubView('topics');
    } catch (err) {
      onNotify('error', t('exp.k.createTopic'), err instanceof Error ? err.message : String(err));
    } finally {
      setCreating(false);
    }
  };

  const handleToggleGroup = async (gid: string) => {
    if (selectedGroupId === gid) {
      setSelectedGroupId(null);
      setGroupDetail(null);
      return;
    }
    setSelectedGroupId(gid);
    try {
      setGroupDetail(await bdpApi.kafkaConsumerGroupDetail(clusterId, gid));
    } catch (err) {
      onNotify('error', gid, err instanceof Error ? err.message : String(err));
    }
  };

  const filteredTopics = useMemo(() => {
    const q = topicFilter.trim().toLowerCase();
    return q ? topics.filter((item) => item.name.toLowerCase().includes(q)) : topics;
  }, [topics, topicFilter]);

  const toggleExpandMsg = (k: string) => {
    setExpandedMsg((prev) => {
      const next = new Set(prev);
      if (next.has(k)) next.delete(k);
      else next.add(k);
      return next;
    });
  };

  return (
    <div className="space-y-4">
      {topicsFailed && <div role="alert" className="explorer-warning">
        <span>{t('ux.kafkaTopicsFailed')}</span><button type="button" className="bd-btn" aria-busy={loadingList} onClick={()=>{if(!loadingList)void loadTopics();}}>{t('common.retry')}</button>
      </div>}
      {/* Sub-navigation & safety badge */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="inline-flex rounded-xl bg-white/80 dark:bg-slate-900/80 border border-slate-200 dark:border-slate-800 p-1 gap-1">
          {([
            ['overview', t('exp.k.overview'), Radio],
            ['topics', `${t('exp.k.topics')} (${topics.length})`, Layers],
            ['groups', t('exp.k.groups'), Users],
          ] as Array<[KafkaSubView, string, React.FC<{ className?: string }>]>).map(([id, label, Icon]) => (
            <button
              key={id}
              type="button"
              onClick={() => setSubView(id)}
              data-testid={`kafka-sub-${id}`}
              className={`min-h-[34px] px-3 rounded-lg inline-flex items-center gap-1.5 text-xs font-medium transition ${
                subView === id
                  ? 'bg-sky-500/15 text-sky-700 dark:text-cyan-300'
                  : 'text-slate-600 dark:text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800'
              }`}
            >
              <Icon className="w-3.5 h-3.5" />
              <span>{label}</span>
            </button>
          ))}
        </div>

        <div className="flex items-center gap-2">
          <span className="hidden lg:inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full text-[11px] bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/10 dark:text-emerald-300 dark:border-emerald-500/25">
            <ShieldCheck className="w-3.5 h-3.5" />
            {canMutate ? t('exp.k.readOnlyNotice') : t('rbac.viewerReadOnly')}
          </span>
          {canCreate && (
            <button
              type="button"
              onClick={() => setCreateOpen(true)}
              data-testid="kafka-create-topic-btn"
              className="min-h-[36px] px-3 rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold inline-flex items-center gap-1.5 shadow-sm transition"
            >
              <Plus className="w-3.5 h-3.5" />
              {t('exp.k.createTopic')}
            </button>
          )}
        </div>
      </div>

      {/* Overview */}
      {subView === 'overview' && overview && (
        <div className="space-y-4">
          <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
            {[
              [t('exp.k.brokers'), overview.brokerCount, `Controller #${overview.controllerId ?? '—'}`],
              [t('exp.k.topicCount'), overview.topicCount, `+${overview.internalTopicCount} internal`],
              [t('exp.k.partitions'), overview.totalPartitions, overview.bootstrapServers],
              [t('exp.k.consumerGroups'), overview.consumerGroupCount, overview.kafkaClusterId],
            ].map(([label, val, hint]) => (
              <div
                key={String(label)}
                className="rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 p-4"
              >
                <div className="text-xs text-slate-500 dark:text-slate-400">{label}</div>
                <div className="text-2xl font-bold font-mono tabular-nums text-slate-900 dark:text-white mt-1">
                  {val}
                </div>
                <div className="text-[11px] font-mono text-slate-400 truncate mt-1">{hint}</div>
              </div>
            ))}
          </div>
          <div className="rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 overflow-hidden">
            <div className="px-4 py-3 border-b border-slate-200/70 dark:border-slate-800 text-sm font-semibold">
              {t('exp.k.brokers')}
            </div>
            <div className="overflow-x-auto">
              <table className="w-full text-xs text-left">
                <thead className="bg-slate-50 dark:bg-slate-800/70 text-slate-500 dark:text-slate-400">
                  <tr>
                    <th className="px-4 py-2 font-mono">Broker ID</th>
                    <th className="px-4 py-2 font-mono">Host</th>
                    <th className="px-4 py-2 font-mono">Port</th>
                    <th className="px-4 py-2 font-mono">Rack</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100 dark:divide-slate-800">
                  {overview.brokers.map((b) => (
                    <tr key={b.id}>
                      <td className="px-4 py-2.5 font-mono font-semibold text-sky-600 dark:text-cyan-300">
                        #{b.id} {overview.controllerId === b.id ? '(Controller)' : ''}
                      </td>
                      <td className="px-4 py-2.5 font-mono">{b.host}</td>
                      <td className="px-4 py-2.5 font-mono">{b.port}</td>
                      <td className="px-4 py-2.5 font-mono text-slate-400">{b.rack || '—'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      )}

      {/* Topics Master-Detail */}
      {subView === 'topics' && (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 items-start">
          {/* Topic List */}
          <div className="lg:col-span-4 xl:col-span-3 rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 p-3 space-y-2.5">
            <div className="flex items-center gap-2">
              <div className="relative flex-1">
                <Search className="w-3.5 h-3.5 text-slate-400 absolute left-2.5 top-1/2 -translate-y-1/2" />
                <input
                  type="text"
                  value={topicFilter}
                  onChange={(e) => setTopicFilter(e.target.value)}
                  placeholder={t('exp.k.searchTopic')}
                  className="w-full min-h-[36px] pl-8 pr-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs focus:outline-none focus:ring-2 focus:ring-sky-500/30"
                />
              </div>
              <button
                type="button"
                onClick={loadTopics}
                className="min-h-[36px] min-w-[36px] rounded-xl bg-slate-100 dark:bg-slate-800 flex items-center justify-center text-slate-500 hover:text-slate-900 dark:hover:text-white"
              >
                <RefreshCw className={`w-3.5 h-3.5 ${loadingList ? 'animate-spin' : ''}`} />
              </button>
            </div>
            <label className="inline-flex items-center gap-2 text-xs text-slate-500 dark:text-slate-400 cursor-pointer select-none px-1">
              <input
                type="checkbox"
                checked={includeInternal}
                onChange={(e) => setIncludeInternal(e.target.checked)}
                className="rounded border-slate-300 text-sky-600"
              />
              <span>{t('exp.k.includeInternal')}</span>
            </label>
            <div className="max-h-[520px] overflow-y-auto space-y-1 pr-0.5">
              {filteredTopics.map((item) => {
                const active = item.name === selectedTopic;
                return (
                  <button
                    key={item.name}
                    type="button"
                    onClick={() => setSelectedTopic(item.name)}
                    data-testid={`kafka-topic-${item.name}`}
                    className={`w-full text-left px-3 py-2.5 rounded-xl border transition ${
                      active
                        ? 'bg-sky-50 border-sky-200 dark:bg-sky-500/15 dark:border-cyan-500/30'
                        : 'border-transparent hover:bg-slate-50 dark:hover:bg-slate-800/60'
                    }`}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-xs font-mono font-semibold text-slate-800 dark:text-slate-100 truncate">
                        {item.name}
                      </span>
                      {item.internal && (
                        <span className="text-[9px] px-1.5 py-0.5 rounded bg-slate-200 dark:bg-slate-700 text-slate-600 dark:text-slate-300">
                          INT
                        </span>
                      )}
                    </div>
                    <div className="mt-1 flex items-center gap-3 text-[10px] font-mono text-slate-500 dark:text-slate-400">
                      <span>P:{item.partitionCount}</span>
                      <span>RF:{item.replicationFactor}</span>
                      <span>{item.messageCount.toLocaleString()} msgs</span>
                    </div>
                  </button>
                );
              })}
            </div>
          </div>

          {/* Topic Detail */}
          <div className="lg:col-span-8 xl:col-span-9 rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 p-4 space-y-4 min-w-0">
            {!selectedTopic ? (
              <div className="py-16 text-center text-sm text-slate-500">{t('exp.k.selectTopic')}</div>
            ) : (
              <>
                <div className="flex flex-wrap items-center justify-between gap-2 pb-3 border-b border-slate-200/70 dark:border-slate-800">
                  <div className="min-w-0">
                    <h2 className="text-base font-bold font-mono text-slate-900 dark:text-white truncate">
                      {selectedTopic}
                    </h2>
                    {topicDetail && (
                      <div className="flex flex-wrap items-center gap-3 mt-1 text-xs font-mono text-slate-500 dark:text-slate-400">
                        <span>P: {topicDetail.partitionCount}</span>
                        <span>RF: {topicDetail.replicationFactor}</span>
                        <span>{topicDetail.messageCount.toLocaleString()} msgs</span>
                      </div>
                    )}
                  </div>
                  <div className="flex flex-wrap gap-1.5">
                    {(
                      [
                        ['messages', t('exp.k.messages')],
                        ['partitions', t('exp.k.partitions')],
                        ['configs', t('exp.k.configs')],
                        ['groups', t('exp.k.groups')],
                        ...(canProduce ? [['produce', t('exp.k.produce')] as [TopicDetailTab, string]] : []),
                      ] as Array<[TopicDetailTab, string]>
                    ).map(([id, label]) => (
                      <button
                        key={id}
                        type="button"
                        onClick={() => setDetailTab(id)}
                        data-testid={`kafka-detail-tab-${id}`}
                        className={`min-h-[34px] px-3 rounded-lg text-xs font-medium transition ${
                          detailTab === id
                            ? 'bg-sky-600 text-white shadow-sm'
                            : 'bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300 hover:bg-slate-200/80 dark:hover:bg-slate-700'
                        }`}
                      >
                        {label}
                      </button>
                    ))}
                  </div>
                </div>

                {/* Messages Tab */}
                {detailTab === 'messages' && (
                  <div className="space-y-3">
                    <div className="grid grid-cols-2 sm:grid-cols-4 xl:grid-cols-6 gap-2 items-end">
                      <label className="block text-[11px] text-slate-500">
                        {t('exp.k.seek')}
                        <select
                          value={seekMode}
                          onChange={(e) => setSeekMode(e.target.value as typeof seekMode)}
                          className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs"
                        >
                          <option value="LATEST">LATEST</option>
                          <option value="EARLIEST">EARLIEST</option>
                          <option value="OFFSET">OFFSET</option>
                          <option value="TIMESTAMP">TIMESTAMP</option>
                        </select>
                      </label>
                      <label className="block text-[11px] text-slate-500">
                        {t('exp.k.partitions')}
                        <select
                          value={partition}
                          onChange={(e) => setPartition(Number(e.target.value))}
                          className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs"
                        >
                          <option value={-1}>{t('exp.k.allPartitions')}</option>
                          {topicDetail?.partitions.map((p) => (
                            <option key={p.partition} value={p.partition}>
                              P{p.partition}
                            </option>
                          ))}
                        </select>
                      </label>
                      {seekMode === 'OFFSET' && (
                        <label className="block text-[11px] text-slate-500">
                          {t('exp.k.offset')}
                          <input
                            type="number"
                            value={seekOffset}
                            onChange={(e) => setSeekOffset(e.target.value)}
                            className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-mono"
                          />
                        </label>
                      )}
                      {seekMode === 'TIMESTAMP' && (
                        <label className="block text-[11px] text-slate-500">
                          {t('exp.k.timestampMs')}
                          <input
                            type="number"
                            value={seekTs}
                            onChange={(e) => setSeekTs(e.target.value)}
                            className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-mono"
                          />
                        </label>
                      )}
                      <label className="block text-[11px] text-slate-500">
                        {t('exp.k.limit')}
                        <input
                          type="number"
                          min={1}
                          max={200}
                          value={limit}
                          onChange={(e) => setLimit(Math.max(1, Math.min(200, Number(e.target.value) || 50)))}
                          className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-mono"
                        />
                      </label>
                      <label className="block text-[11px] text-slate-500 col-span-2 xl:col-span-2">
                        {t('exp.k.keyword')}
                        <input
                          type="text"
                          value={keyword}
                          onChange={(e) => setKeyword(e.target.value)}
                          onKeyDown={(e) => e.key === 'Enter' && fetchMessages()}
                          placeholder="user_id / event..."
                          className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs"
                        />
                      </label>
                    </div>

                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-2">
                        <button
                          type="button"
                          onClick={() => fetchMessages()}
                          disabled={loadingMsgs}
                          data-testid="kafka-fetch-messages-btn"
                          className="min-h-[36px] px-3.5 rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold inline-flex items-center gap-1.5 disabled:opacity-60"
                        >
                          <RefreshCw className={`w-3.5 h-3.5 ${loadingMsgs ? 'animate-spin' : ''}`} />
                          {t('exp.k.fetch')}
                        </button>
                        <button
                          type="button"
                          onClick={() => setLiveTail((v) => !v)}
                          className={`min-h-[36px] px-3 rounded-xl text-xs font-semibold inline-flex items-center gap-1.5 border transition ${
                            liveTail
                              ? 'bg-emerald-500/15 border-emerald-400 text-emerald-700 dark:text-emerald-300'
                              : 'bg-slate-100 dark:bg-slate-800 border-slate-200 dark:border-slate-700 text-slate-700 dark:text-slate-300'
                          }`}
                        >
                          {liveTail ? <Square className="w-3 h-3 fill-current" /> : <Play className="w-3 h-3" />}
                          {liveTail ? t('exp.k.liveTailStop') : t('exp.k.liveTail')}
                        </button>
                      </div>
                      {msgMeta && (
                        <div className="text-[11px] font-mono text-slate-500 dark:text-slate-400">
                          {messages.length} msgs · {t('exp.k.scanned', { count: msgMeta.scanned })} · {msgMeta.elapsedMs} ms
                          {msgMeta.truncated ? ` · ${t('exp.k.truncated')}` : ''}
                        </div>
                      )}
                    </div>

                    {messages.length === 0 ? (
                      <div className="rounded-xl border border-dashed border-slate-300 dark:border-slate-700 py-10 text-center text-sm text-slate-500">
                        {t('exp.k.noMessages')}
                      </div>
                    ) : (
                      <div className="space-y-2 max-h-[560px] overflow-y-auto pr-1" data-testid="kafka-messages-list">
                        {messages.map((m) => {
                          const rowKey = `${m.partition}:${m.offset}`;
                          const open = expandedMsg.has(rowKey);
                          return (
                            <div
                              key={rowKey}
                              className="rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50/70 dark:bg-slate-950/60 overflow-hidden"
                            >
                              <button
                                type="button"
                                onClick={() => toggleExpandMsg(rowKey)}
                                className="w-full px-3 py-2 flex items-center gap-2 text-left text-xs hover:bg-slate-100/80 dark:hover:bg-slate-800/50 transition"
                              >
                                {open ? <ChevronDown className="w-3.5 h-3.5 shrink-0" /> : <ChevronRight className="w-3.5 h-3.5 shrink-0" />}
                                <span className="font-mono font-semibold text-sky-600 dark:text-cyan-300 shrink-0">
                                  P{m.partition}@{m.offset}
                                </span>
                                <span className="text-[11px] font-mono text-slate-400 shrink-0">
                                  {new Date(m.timestamp).toLocaleTimeString()}
                                </span>
                                <span className="px-1.5 py-0.5 rounded text-[10px] font-mono bg-slate-200/80 dark:bg-slate-800 text-slate-600 dark:text-slate-300 shrink-0">
                                  {m.value.format}
                                </span>
                                {m.key.text && (
                                  <span className="font-mono text-[11px] text-emerald-700 dark:text-emerald-300 truncate max-w-[140px]">
                                    key={m.key.text}
                                  </span>
                                )}
                                <span className="flex-1 font-mono text-[11px] text-slate-600 dark:text-slate-300 truncate">
                                  {m.value.text || 'null'}
                                </span>
                              </button>
                              {open && (
                                <div className="p-3 pt-1 space-y-2.5 border-t border-slate-200/70 dark:border-slate-800">
                                  <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5">
                                    <div>
                                      <div className="text-[10px] font-semibold uppercase text-slate-400 mb-1">{t('exp.k.key')}</div>
                                      <ValueViewer
                                        text={m.key.text}
                                        format={m.key.format}
                                        truncated={m.key.truncated}
                                        originalBytes={m.key.originalBytes}
                                      />
                                    </div>
                                    <div>
                                      <div className="text-[10px] font-semibold uppercase text-slate-400 mb-1">{t('exp.k.headers')}</div>
                                      <ValueViewer
                                        text={Object.keys(m.headers).length ? JSON.stringify(m.headers) : null}
                                        format={Object.keys(m.headers).length ? 'JSON' : 'NULL'}
                                      />
                                    </div>
                                  </div>
                                  <div>
                                    <div className="text-[10px] font-semibold uppercase text-slate-400 mb-1">{t('exp.k.value')}</div>
                                    <ValueViewer
                                      text={m.value.text}
                                      format={m.value.format}
                                      truncated={m.value.truncated}
                                      originalBytes={m.value.originalBytes}
                                    />
                                  </div>
                                </div>
                              )}
                            </div>
                          );
                        })}
                      </div>
                    )}
                  </div>
                )}

                {/* Partitions Tab */}
                {detailTab === 'partitions' && topicDetail && (
                  <div className="overflow-x-auto">
                    <table className="w-full text-xs text-left font-mono">
                      <thead className="bg-slate-50 dark:bg-slate-800/70 text-slate-500">
                        <tr>
                          <th className="px-3 py-2">#</th>
                          <th className="px-3 py-2">{t('exp.k.leader')}</th>
                          <th className="px-3 py-2">{t('exp.k.replicas')}</th>
                          <th className="px-3 py-2">{t('exp.k.isr')}</th>
                          <th className="px-3 py-2">{t('exp.k.earliest')}</th>
                          <th className="px-3 py-2">{t('exp.k.latest')}</th>
                          <th className="px-3 py-2">{t('exp.k.count')}</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-slate-100 dark:divide-slate-800">
                        {topicDetail.partitions.map((p) => (
                          <tr key={p.partition}>
                            <td className="px-3 py-2 font-semibold">{p.partition}</td>
                            <td className="px-3 py-2">{p.leader}</td>
                            <td className="px-3 py-2">{p.replicas.join(', ')}</td>
                            <td className="px-3 py-2">{p.isr.join(', ')}</td>
                            <td className="px-3 py-2">{p.earliestOffset}</td>
                            <td className="px-3 py-2">{p.latestOffset}</td>
                            <td className="px-3 py-2 text-sky-600 dark:text-cyan-300">{p.messageCount}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                )}

                {/* Configs Tab */}
                {detailTab === 'configs' && topicDetail && (
                  <div className="overflow-x-auto max-h-[480px]">
                    <table className="w-full text-xs text-left font-mono">
                      <thead className="bg-slate-50 dark:bg-slate-800/70 text-slate-500 sticky top-0">
                        <tr>
                          <th className="px-3 py-2">Name</th>
                          <th className="px-3 py-2">Value</th>
                          <th className="px-3 py-2">Source</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-slate-100 dark:divide-slate-800">
                        {topicDetail.configs.map((c) => (
                          <tr key={c.name}>
                            <td className="px-3 py-2 font-semibold">{c.name}</td>
                            <td className="px-3 py-2">
                              {c.sensitive ? (
                                <span className="inline-flex items-center gap-1 text-amber-600 dark:text-amber-300">
                                  <Lock className="w-3 h-3" /> ****** ({t('exp.k.masked')})
                                </span>
                              ) : (
                                c.value ?? 'null'
                              )}
                            </td>
                            <td className="px-3 py-2 text-slate-400">{c.source}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                )}

                {/* Topic Consumer Groups Tab */}
                {detailTab === 'groups' && topicDetail && (
                  topicDetail.consumerGroups.length === 0 ? (
                    <div className="py-10 text-center text-sm text-slate-500">{t('exp.k.noGroups')}</div>
                  ) : (
                    <div className="overflow-x-auto">
                      <table className="w-full text-xs text-left font-mono">
                        <thead className="bg-slate-50 dark:bg-slate-800/70 text-slate-500">
                          <tr>
                            <th className="px-3 py-2">Group ID</th>
                            <th className="px-3 py-2">{t('exp.k.state')}</th>
                            <th className="px-3 py-2">{t('exp.k.members')}</th>
                            <th className="px-3 py-2">{t('exp.k.lag')}</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-100 dark:divide-slate-800">
                          {topicDetail.consumerGroups.map((g) => (
                            <tr key={g.groupId}>
                              <td className="px-3 py-2 font-semibold">{g.groupId}</td>
                              <td className="px-3 py-2">{g.state}</td>
                              <td className="px-3 py-2">{g.memberCount}</td>
                              <td className={`px-3 py-2 font-semibold ${g.totalLag > 0 ? 'text-amber-600 dark:text-amber-300' : 'text-emerald-600 dark:text-emerald-400'}`}>
                                {g.totalLag.toLocaleString()}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )
                )}

                {/* Produce Tab */}
                {canProduce && detailTab === 'produce' && (
                  <form onSubmit={handleProduce} className="space-y-3" data-testid="kafka-produce-form">
                    <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                      <label className="block text-xs text-slate-600 dark:text-slate-300">
                        {t('exp.k.key')}
                        <input
                          type="text"
                          value={prodKey}
                          onChange={(e) => setProdKey(e.target.value)}
                          placeholder="optional-key"
                          data-testid="kafka-produce-key"
                          className="mt-1 w-full min-h-[38px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                        />
                      </label>
                      <label className="block text-xs text-slate-600 dark:text-slate-300">
                        Partition (optional)
                        <input
                          type="number"
                          min={0}
                          value={prodPartition}
                          onChange={(e) => setProdPartition(e.target.value)}
                          placeholder="auto"
                          className="mt-1 w-full min-h-[38px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                        />
                      </label>
                    </div>
                    <label className="block text-xs text-slate-600 dark:text-slate-300">
                      {t('exp.k.value')}
                      <textarea
                        rows={7}
                        required
                        value={prodVal}
                        onChange={(e) => setProdVal(e.target.value)}
                        data-testid="kafka-produce-value"
                        className="mt-1 w-full p-3 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 font-mono text-xs focus:outline-none focus:ring-2 focus:ring-sky-500/30"
                      />
                    </label>
                    <label className="block text-xs text-slate-600 dark:text-slate-300">
                      {t('exp.k.headers')}
                      <input
                        type="text"
                        value={prodHeaders}
                        onChange={(e) => setProdHeaders(e.target.value)}
                        placeholder='{"source":"explorer"}'
                        className="mt-1 w-full min-h-[38px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                      />
                    </label>
                    <button
                      type="submit"
                      disabled={sending}
                      data-testid="kafka-produce-submit"
                      className="min-h-[40px] px-5 rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold inline-flex items-center gap-2 disabled:opacity-60"
                    >
                      <Send className="w-3.5 h-3.5" />
                      {sending ? t('exp.k.sending') : t('exp.k.send')}
                    </button>
                  </form>
                )}
              </>
            )}
          </div>
        </div>
      )}

      {/* Consumer Groups Sub-view */}
      {subView === 'groups' && (
        <div className="rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 overflow-hidden">
          {groups.length === 0 ? (
            <div className="py-12 text-center text-sm text-slate-500">{t('exp.k.noGroups')}</div>
          ) : (
            <div className="divide-y divide-slate-100 dark:divide-slate-800">
              {groups.map((g) => (
                <div key={g.groupId}>
                  <button
                    type="button"
                    onClick={() => handleToggleGroup(g.groupId)}
                    className="w-full px-4 py-3 flex flex-wrap items-center justify-between gap-2 text-left text-xs hover:bg-slate-50 dark:hover:bg-slate-800/40"
                  >
                    <div className="flex items-center gap-2 font-mono font-semibold">
                      {selectedGroupId === g.groupId ? <ChevronDown className="w-4 h-4" /> : <ChevronRight className="w-4 h-4" />}
                      <span>{g.groupId}</span>
                      <span className="px-2 py-0.5 rounded-full text-[10px] bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300">
                        {g.state}
                      </span>
                    </div>
                    <div className="flex items-center gap-4 font-mono text-[11px] text-slate-500">
                      <span>{t('exp.k.members')}: {g.memberCount}</span>
                      <span>Topics: {g.topicCount}</span>
                      <span className={g.totalLag > 0 ? 'text-amber-600 dark:text-amber-300 font-semibold' : 'text-emerald-600 dark:text-emerald-400 font-semibold'}>
                        Lag: {g.totalLag.toLocaleString()}
                      </span>
                    </div>
                  </button>
                  {selectedGroupId === g.groupId && groupDetail && (
                    <div className="px-4 pb-4 overflow-x-auto bg-slate-50/70 dark:bg-slate-950/50">
                      <table className="w-full text-xs font-mono text-left mt-2">
                        <thead className="text-slate-500">
                          <tr>
                            <th className="py-1.5 pr-3">Topic</th>
                            <th className="py-1.5 pr-3">P</th>
                            <th className="py-1.5 pr-3">Committed</th>
                            <th className="py-1.5 pr-3">End</th>
                            <th className="py-1.5">Lag</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-200/60 dark:divide-slate-800">
                          {groupDetail.offsets.map((o) => (
                            <tr key={`${o.topic}:${o.partition}`}>
                              <td className="py-1.5 pr-3">{o.topic}</td>
                              <td className="py-1.5 pr-3">{o.partition}</td>
                              <td className="py-1.5 pr-3">{o.currentOffset ?? '—'}</td>
                              <td className="py-1.5 pr-3">{o.endOffset}</td>
                              <td className="py-1.5 font-semibold">{o.lag}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {/* Create Topic Modal */}
      {createOpen &&
        createPortal(
          <div
            className="fixed inset-0 z-50 bg-slate-900/50 dark:bg-black/70 backdrop-blur-sm flex items-center justify-center p-4"
            role="dialog"
            aria-modal="true"
            onClick={() => setCreateOpen(false)}
          >
            <div
              ref={createModalRef}
              onClick={(e) => e.stopPropagation()}
              className="w-full max-w-md rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-700 p-5 shadow-2xl"
            >
            <form onSubmit={handleCreateTopic} className="space-y-4">
              <div className="flex items-center justify-between">
                <h3 className="text-base font-bold text-slate-900 dark:text-white">{t('exp.k.createTopic')}</h3>
                <button type="button" onClick={() => setCreateOpen(false)} className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800">
                  <X className="w-4 h-4" />
                </button>
              </div>
              <label className="block text-xs text-slate-600 dark:text-slate-300">
                {t('exp.k.topicName')}
                <input
                  ref={createInputRef}
                  type="text"
                  required
                  pattern="^[a-zA-Z0-9._-]{1,249}$"
                  value={newTopicName}
                  onChange={(e) => setNewTopicName(e.target.value)}
                  placeholder="my_topic_v1"
                  className="mt-1 w-full min-h-[40px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-sm"
                />
              </label>
              <div className="grid grid-cols-2 gap-3">
                <label className="block text-xs text-slate-600 dark:text-slate-300">
                  {t('exp.k.partitions')}
                  <input
                    type="number"
                    min={1}
                    max={100}
                    value={newPartitions}
                    onChange={(e) => setNewPartitions(Number(e.target.value) || 1)}
                    className="mt-1 w-full min-h-[40px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-sm"
                  />
                </label>
                <label className="block text-xs text-slate-600 dark:text-slate-300">
                  {t('exp.k.replication')}
                  <input
                    type="number"
                    min={1}
                    max={10}
                    value={newRf}
                    onChange={(e) => setNewRf(Number(e.target.value) || 1)}
                    className="mt-1 w-full min-h-[40px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-sm"
                  />
                </label>
              </div>
              <div className="flex justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => setCreateOpen(false)}
                  className="min-h-[38px] px-4 rounded-xl bg-slate-100 dark:bg-slate-800 text-xs font-medium"
                >
                  {t('common.cancel')}
                </button>
                <button
                  type="submit"
                  disabled={creating}
                  className="min-h-[38px] px-4 rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold disabled:opacity-60"
                >
                  {creating ? t('common.saving') : t('exp.k.createTopic')}
                </button>
              </div>
            </form>
            </div>
          </div>,
          document.body,
        )}
    </div>
  );
};
