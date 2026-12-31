import { matchesKafkaPage, scopeCopy } from './resultScope';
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
import { destinationCopy, type useKafkaDrafts } from './useKafkaDrafts';
import { ApiError, bdpApi, getActiveEnvironment } from '../../api/client';
import type {
  ExplorerClusterKafka,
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
import {checkRange, kafkaCopy} from './kafkaRange';

type KafkaSubView = 'overview' | 'topics' | 'groups';
type TopicDetailTab = 'messages' | 'partitions' | 'configs' | 'groups' | 'produce';

const lagCopy = {
  'zh-TW': { unknown: '未知', topics: '已提交位移的主題', missing: '未提交', committed: '已提交位移', end: '末端', empty: '查無已分配或已提交位移的分區。',
    note: '積壓僅統計已分配或已提交位移的分區。缺少提交或無法核對末端時，總積壓未知。' },
  'zh-CN': { unknown: '未知', topics: '已提交位移的主题', missing: '未提交', committed: '已提交位移', end: '末端', empty: '未找到已分配或已提交位移的分区。',
    note: '积压仅统计已分配或已提交位移的分区。缺少提交或无法核对末端时，总积压未知。' },
  en: { unknown: 'Unknown', topics: 'Topics with commits', missing: 'No commit', committed: 'Committed', end: 'End', empty: 'No assignments or committed offsets found.',
    note: 'Lag covers assigned partitions and those with commits. The total is unknown if a commit is missing or an end offset cannot be verified.' },
  ja: { unknown: '不明', topics: 'コミット済みトピック', missing: '未コミット', committed: 'コミット位置', end: '末尾', empty: '割り当て済みまたはコミット済みのパーティションがありません。',
    note: '遅延は割り当て済みまたはコミット済みのパーティションを対象とします。未コミットの場合や末尾を確認できない場合、合計は不明です。' },
};

function Lag({ value, unknown }: { value: number | null; unknown: string }) {
  if (value == null) return <span className="text-slate-600 dark:text-slate-300">{unknown}</span>;
  return <span className={value > 0 ? 'text-amber-700 dark:text-amber-300' : 'text-emerald-700 dark:text-emerald-400'}>
    {value.toLocaleString()}
  </span>;
}

interface KafkaExplorerProps {
  clusterId: string;
  cluster: ExplorerClusterKafka;
  drafts: ReturnType<typeof useKafkaDrafts>;
  userRole?: UserRole;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const KafkaExplorer: React.FC<KafkaExplorerProps> = ({ clusterId, cluster, drafts, userRole = 'ADMIN', onNotify }) => {
  const { t, locale } = useI18n();
  const copy = kafkaCopy[locale];
  const lag = lagCopy[locale];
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
  const [loadingList, setLoadingList] = useState(true);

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

  // Read the destination and its draft in the same render. No effect can briefly bind
  // the previous message to a new topic. The endpoint is part of the key on registry refresh.
  const env = getActiveEnvironment();
  const destination = destinationCopy[locale];
  const clusterLabel = [env, cluster.name === clusterId ? clusterId : cluster.name + ' (' + clusterId + ')'].join(' / ');
  const draftKey = JSON.stringify([env, clusterId, cluster.bootstrapServers, selectedTopic]);
  const { key:prodKey, value:prodVal, partition:prodPartition, headers:prodHeaders } = drafts.read(draftKey);
  const sending = drafts.sending(draftKey);
  const currentSendView = useRef<string | null>(null);
  React.useLayoutEffect(() => {
    currentSendView.current = subView === 'topics' && detailTab === 'produce' ? draftKey : null;
    return () => { currentSendView.current = null; };
  }, [draftKey, subView, detailTab]);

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

  const [topicsFailed, setTopicsFailed] = useState(false);
  const [groupState, setGroupState] = useState<'loading' | 'failed' | 'denied' | 'ready'>('loading');
  const [messageError, setMessageError] = useState<false | 'read' | 'scope'>(false);
  const [detailFailed, setDetailFailed] = useState(false);
  const seq = useRef({ list: 0, messages: 0, detail: 0, groups: 0, group: 0 });
  const retry = useRef<HTMLButtonElement>(null);
  const filter = useRef<HTMLInputElement>(null);
  const restore = useRef(false);
  const ready = !loadingList && !topicsFailed && !!overview;
  const expected = topics.find(item=>item.name===selectedTopic)?.partitionCount ?? 0;
  const offsetInput = seekMode==='OFFSET' ? seekOffset : undefined;
  const bounds = checkRange(topicDetail,expected,partition,offsetInput);
  const missingSelection = partition!==-1 && !topicDetail?.partitions.some(p=>p.partition===partition);
  const jump = (target:number,offset:number) => {
    setLiveTail(false);
    setPartition(target);
    setSeekOffset(String(offset));
    requestAnimationFrame(()=>document.querySelector<HTMLInputElement>('[data-testid=kafka-offset]')?.focus());
  };
  const showingGroups = subView === 'groups';
  const pending = showingGroups ? groupState === 'loading' : loadingList;
  const failed = showingGroups ? groupState === 'failed' || groupState === 'denied' : topicsFailed;

  useEffect(() => {
    const ids = seq.current;
    return () => {
      ids.list++;
      ids.messages++;
      ids.detail++;
      ids.groups++;
      ids.group++;
    };
  }, []);

  const loadTopics = useCallback(async () => {
    const id = ++seq.current.list;
    setLoadingList(true);
    setTopicsFailed(false);
    try {
      const [ov, ts] = await Promise.all([
        bdpApi.kafkaOverview(clusterId),
        bdpApi.kafkaTopics(clusterId, includeInternal),
      ]);
      if (id !== seq.current.list) return;
      setOverview(ov);
      setTopics(ts);
      setSelectedTopic(prev => ts.some(item => item.name === prev) ? prev : ts[0]?.name || '');
      return ts;
    } catch {
      if (id !== seq.current.list) return;
      setTopicsFailed(true);
      setOverview(null);
      setTopics([]);
      setSelectedTopic('');
    } finally {
      if (id === seq.current.list) setLoadingList(false);
    }
  }, [clusterId, includeInternal]);

  const loadGroups = useCallback(async () => {
    const id = ++seq.current.groups;
    seq.current.group++;
    setGroupState('loading');
    setGroupDetail(null);
    setSelectedGroupId(null);
    try {
      const rows = await bdpApi.kafkaConsumerGroups(clusterId);
      if (id !== seq.current.groups) return;
      setGroups(rows);
      setGroupState('ready');
    } catch (err) {
      if (id === seq.current.groups) setGroupState(err instanceof ApiError && err.status === 403 ? 'denied' : 'failed');
    }
  }, [clusterId]);

  useEffect(() => { void loadTopics(); }, [loadTopics]);
  useEffect(() => {
    if (showingGroups) void loadGroups();
    return () => { seq.current.groups++; seq.current.group++; };
  }, [showingGroups, loadGroups]);

  useEffect(() => {
    if (!pending && restore.current) {
      restore.current = false;
      (failed ? retry.current : subView === 'topics' ? filter.current :
        document.querySelector<HTMLButtonElement>('[data-testid="kafka-sub-' + subView + '"]'))?.focus();
    }
  }, [pending, failed, subView]);

  const loadTopicDetail = useCallback(async (name: string) => {
    const id = ++seq.current.detail;
    setDetailFailed(false);
    try {
      const response = await bdpApi.kafkaTopicDetail(clusterId, name);
      if (id !== seq.current.detail) return;
      if (response.name !== name) throw new Error('Topic changed');
      const detail = {...response, partitions:response.partitions ?? []};
      setTopicDetail(detail);
      return detail;
    } catch {
      if (id === seq.current.detail) {
        setTopicDetail(null);
        setDetailFailed(true);
      }
    }
  }, [clusterId]);

  const inFlight = useRef(false);
  const fetchMessages = useCallback(
    async (silent = false, initial = false) => {
      if (!selectedTopic || !ready || (silent && inFlight.current)) return;
      const id = ++seq.current.messages;
      inFlight.current = true;
      setMessageError(false);
      if (!silent) {
        setLoadingMsgs(true);
        setMsgMeta(null);
        setMessages([]);
      }
      try {
        // Retention can move between opening the topic and submitting a seek.
        if (initial || partition!==-1 || offsetInput!==undefined) {
          const detail = await loadTopicDetail(selectedTopic);
          if (id !== seq.current.messages) return;
          if (!detail || checkRange(detail,expected,partition,offsetInput).blocked) {
            setLiveTail(false);
            setMessages([]);
            setMsgMeta(null);
            return;
          }
        }
        const res = await bdpApi.kafkaBrowseMessages(clusterId, selectedTopic, {
          partition, seek: seekMode,
          offset: seekMode === 'OFFSET' && seekOffset !== '' ? Number(seekOffset) : undefined,
          timestamp: seekMode === 'TIMESTAMP' && seekTs !== '' ? Number(seekTs) : undefined,
          limit, keyword,
        });
        if (id !== seq.current.messages) return;
        if(!matchesKafkaPage(res,selectedTopic,partition,seekMode)){
          setMessages([]);
          setMsgMeta(null);
          setMessageError('scope');
          setLiveTail(false);
          return;
        }
        setMessages(res.messages);
        setMsgMeta({ scanned: res.scannedCount, truncated: res.truncated, elapsedMs: res.elapsedMs });
      } catch {
        if (id !== seq.current.messages) return;
        setMessages([]);
        setMsgMeta(null);
        setMessageError('read');
        setLiveTail(false);
      } finally {
        if (id === seq.current.messages) {
          inFlight.current = false;
          setLoadingMsgs(false);
        }
      }
    },
    [ready, clusterId, selectedTopic, partition, seekMode, seekOffset, seekTs, limit, keyword,
      expected, offsetInput, loadTopicDetail],
  );

  useEffect(() => {
    seq.current.messages++;
    inFlight.current = false;
    setMessages([]);
    setMsgMeta(null);
    setMessageError(false);
    setLoadingMsgs(false);
    setExpandedMsg(new Set());
  }, [fetchMessages]);

  useEffect(() => {
    setLiveTail(false);
    setTopicDetail(null);
    if (ready && selectedTopic) {
      void fetchMessages(false,true);
    }
    return () => { seq.current.detail++; };
    // Query edits invalidate results but only the Query button or live mode should execute them.
  }, [selectedTopic, ready, loadTopicDetail]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!liveTail || !ready || !selectedTopic || subView !== 'topics' || detailTab !== 'messages') return;
    const id = setInterval(() => {
      if (document.visibilityState === 'visible') void fetchMessages(true);
    }, 3000);
    return () => clearInterval(id);
  }, [liveTail, ready, selectedTopic, subView, detailTab, fetchMessages]);

  const invalidPartition = prodPartition !== '' && topicDetail?.name === selectedTopic &&
    !topicDetail.partitions.some(p => p.partition === Number(prodPartition));
  const canSubmit = canProduce && !!env && ready && !!prodVal && !sending &&
    topicDetail?.name === selectedTopic && !detailFailed && !invalidPartition;
  const handleProduce = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!canSubmit || currentSendView.current !== draftKey || env !== getActiveEnvironment()) return;
    let headers: Record<string, string> | undefined;
    if (prodHeaders.trim()) {
      try {
        headers = JSON.parse(prodHeaders) as Record<string, string>;
      } catch {
        onNotify('error', t('exp.k.headers'), 'Invalid JSON');
        return;
      }
    }
    if (!drafts.start(draftKey)) return;
    let confirmed = false;
    try {
      const res = await bdpApi.kafkaProduceMessage(clusterId, selectedTopic, {
        key: prodKey === '' ? undefined : prodKey,
        value: prodVal,
        partition: prodPartition === '' ? undefined : Number(prodPartition),
        headers,
      });
      confirmed = res.topic === selectedTopic && Number.isInteger(res.partition) && res.partition >= 0 &&
        (prodPartition === '' || res.partition === Number(prodPartition)) && Number.isInteger(res.offset) && res.offset >= 0;
      if (currentSendView.current !== draftKey) return;
      if (!confirmed) {
        onNotify('error', selectedTopic, destination.verify);
        return;
      }
      onNotify('success', t('exp.k.produced', { topic: res.topic, partition: res.partition, offset: res.offset }));
      void fetchMessages(false, true);
      setDetailTab('messages');
    } catch (err) {
      if (currentSendView.current === draftKey)
        onNotify('error', selectedTopic, err instanceof ApiError && err.status === 403 ? destination.denied : destination.verify);
    } finally {
      drafts.finish(draftKey, confirmed);
    }
  };

  const handleCreateTopic = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!canCreate || !env || env !== getActiveEnvironment() || creating) return;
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
      const refreshed = await loadTopics();
      if (refreshed?.some(item => item.name === created.name)) setSelectedTopic(created.name);
      setSubView('topics');
    } catch (err) {
      onNotify('error', t('exp.k.createTopic'), err instanceof Error ? err.message : String(err));
    } finally {
      setCreating(false);
    }
  };

  const handleToggleGroup = async (gid: string) => {
    const id = ++seq.current.group;
    setGroupDetail(null);
    if (selectedGroupId === gid) {
      setSelectedGroupId(null);
      setGroupDetail(null);
      return;
    }
    setSelectedGroupId(gid);
    try {
      const result = await bdpApi.kafkaConsumerGroupDetail(clusterId, gid);
      if(id!==seq.current.group)return;
      if(result?.groupId!==gid){
        setSelectedGroupId(null);
        onNotify('error',gid,scopeCopy[locale].group);
        return;
      }
      setGroupDetail(result);
      // The detail request may be newer than the list. Keep the expanded row on that snapshot.
      const topicCount = new Set(result.offsets.filter(row => row.currentOffset != null).map(row => row.topic)).size;
      setGroups(rows => rows.map(row => row.groupId === gid ? {
        ...row, topicCount, totalLag: result.totalLag, memberCount: result.memberCount, state: result.state,
      } : row));
    } catch (err) {
      if (id === seq.current.group) onNotify('error', gid, err instanceof Error ? err.message : String(err));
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
      {/* Sub-navigation & safety badge */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="inline-flex flex-wrap rounded-xl bg-white/80 dark:bg-slate-900/80 border border-slate-200 dark:border-slate-800 p-1 gap-1">
          {([
            ['overview', t('exp.k.overview'), Radio],
            ['topics', ready ? `${t('exp.k.topics')} (${topics.length})` : t('exp.k.topics'), Layers],
            ['groups', t('exp.k.groups'), Users],
          ] as Array<[KafkaSubView, string, React.FC<{ className?: string }>]>).map(([id, label, Icon]) => (
            <button
              key={id}
              type="button"
              aria-pressed={subView === id}
              onClick={() => {
                if (subView === id) return;
                restore.current = false;
                if (id === 'groups') setGroupState('loading');
                setLiveTail(false);
                setSubView(id);
              }}
              data-testid={`kafka-sub-${id}`}
              className={`min-h-[36px] px-2 sm:px-3 rounded-lg inline-flex items-center gap-1.5 text-xs font-medium transition ${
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
          {ready && subView === 'topics' && <span className="hidden lg:inline-flex items-center gap-1.5 text-xs text-slate-600 dark:text-slate-300">
            <ShieldCheck className="w-3.5 h-3.5" />
            {canMutate ? t('exp.k.readOnlyNotice') : t('rbac.viewerReadOnly')}
          </span>}
          {canCreate && ready && subView === 'topics' && (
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

      {pending ? <div role="status" className="p-3" data-testid="kafka-loading">{t('common.loading')}</div>
        : failed && <div role="alert" className="explorer-warning" data-testid="kafka-failure">
          <span>{showingGroups && groupState === 'denied' ? destination.groupsDenied : t(showingGroups ? 'ux.groupsFailed' : 'ux.kafkaTopicsFailed')}</span>
          <button type="button" ref={retry} className="bd-btn" onClick={() => {
            restore.current = true;
            if (showingGroups) void loadGroups();
            else void loadTopics();
          }}>{t('common.retry')}</button>
        </div>}

      {/* Overview */}
      {subView === 'overview' && ready && overview && (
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
      {subView === 'topics' && ready && (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 items-start">
          {/* Topic List */}
          <div className="lg:col-span-4 xl:col-span-3 rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 p-3 space-y-2.5">
            <div className="flex items-center gap-2">
              <div className="relative flex-1">
                <Search className="w-3.5 h-3.5 text-slate-400 absolute left-2.5 top-1/2 -translate-y-1/2" />
                <input
                  type="text"
                  ref={filter}
                  aria-label={t('exp.k.searchTopic')}
                  value={topicFilter}
                  onChange={(e) => setTopicFilter(e.target.value)}
                  placeholder={t('exp.k.searchTopic')}
                  className="w-full min-h-[36px] pl-8 pr-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs focus:outline-none focus:ring-2 focus:ring-sky-500/30"
                />
              </div>
              <button
                type="button"
                aria-label={t('common.refresh')}
                onClick={() => { restore.current = true; void loadTopics(); }}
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
            <div className="max-h-[155px] lg:max-h-[520px] overflow-y-auto space-y-1 pr-0.5">
              {filteredTopics.map((item) => {
                const active = item.name === selectedTopic;
                return (
                  <button
                    key={item.name}
                    type="button"
                    aria-pressed={active}
                    onClick={() => {
                      if (!active) {
                        setPartition(-1);
                        setSelectedTopic(item.name);
                      }
                    }}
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
                      <span>Δ offset {item.messageCount.toLocaleString()}</span>
                    </div>
                  </button>
                );
              })}
            </div>
          </div>

          {/* Topic Detail */}
          <div className="lg:col-span-8 xl:col-span-9 rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 p-4 space-y-4 min-w-0">
            {!topics.length ? (
              <p role="status">{t('ux.noKafkaTopics')}</p>
            ) : !filteredTopics.length ? (
              <div role="status">{t('ux.noMatch')} <button type="button" className="bd-btn" onClick={() => {
                setTopicFilter('');
                filter.current?.focus();
              }}>{t('ux.clearSearch')}</button></div>
            ) : !filteredTopics.some(row => row.name === selectedTopic) ? (
              <p>{t('ux.chooseTopic')}</p>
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
                        <span>Δ offset {topicDetail.messageCount.toLocaleString()}</span>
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

                {detailFailed && <div role="alert" className="explorer-warning">
                  {t('ux.detailFailed')}
                  <button type="button" className="bd-btn" onClick={() => void fetchMessages(false,true)}>{t('common.retry')}</button>
                </div>}
                {(bounds.missing || bounds.unavailable.length>0) && (
                  <div role="alert" className="explorer-warning flex-wrap" data-testid="kafka-partition-warning">
                    <div>
                      {bounds.missing && <p>{copy.missing} {missingSelection ? 'P'+partition : ''}</p>}
                      {!!bounds.unavailable.length && <p>{copy.unavailable} · {bounds.unavailable.map(p=>'P'+p.partition).join(', ')}</p>}
                    </div>
                    <button type="button" className="bd-btn" disabled={loadingMsgs} onClick={()=>void loadTopics()}>{copy.refresh}</button>
                  </div>
                )}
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
                          {missingSelection && <option value={partition} disabled>P{partition} · {copy.missing}</option>}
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
                            data-testid="kafka-offset"
                            min={0}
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
                          onKeyDown={(e) => e.key === 'Enter' && !bounds.blocked && !loadingMsgs && fetchMessages()}
                          placeholder="user_id / event..."
                          className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs"
                        />
                      </label>
                    </div>

                    {bounds.invalid && <p role="alert" className="explorer-warning">{copy.invalid}</p>}
                    {!!bounds.outside.length && (
                      <div className="explorer-warning flex-wrap" role="alert" data-testid="kafka-offset-warning">
                        <div className="max-h-48 overflow-auto space-y-2">
                          {bounds.outside.map(p=><div key={p.partition}>
                            <strong>P{p.partition} · {p.earliestOffset===p.latestOffset ? copy.none :
                              Number(seekOffset)<p.earliestOffset ? copy.expired : copy.beyond}</strong>
                            <code> [{p.earliestOffset}, {p.latestOffset})</code>
                            {p.earliestOffset<p.latestOffset && <div className="flex flex-wrap gap-2 mt-1">
                              <button className="bd-btn" type="button" data-testid={'kafka-jump-first-'+p.partition}
                                onClick={()=>jump(p.partition,p.earliestOffset)}>{copy.first} {p.earliestOffset}</button>
                              <button className="bd-btn" type="button" data-testid={'kafka-jump-last-'+p.partition}
                                onClick={()=>jump(p.partition,p.latestOffset-1)}>{copy.last} {p.latestOffset-1}</button>
                            </div>}
                          </div>)}
                        </div>
                        <span>{copy.range}</span>
                        <button type="button" className="bd-btn" onClick={()=>void loadTopicDetail(selectedTopic)}>{copy.refresh}</button>
                      </div>
                    )}
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-2">
                        <button
                          type="button"
                          onClick={() => fetchMessages()}
                          disabled={loadingMsgs || bounds.blocked}
                          data-testid="kafka-fetch-messages-btn"
                          className="min-h-[36px] px-3.5 rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-xs font-semibold inline-flex items-center gap-1.5 disabled:opacity-60"
                        >
                          <RefreshCw className={`w-3.5 h-3.5 ${loadingMsgs ? 'animate-spin' : ''}`} />
                          {messageError ? t('common.retry') : t('exp.k.fetch')}
                        </button>
                        <button
                          type="button"
                          onClick={() => setLiveTail((v) => !v)}
                          disabled={!liveTail && bounds.blocked}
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
                          {msgMeta.truncated ? ` · ${t('ux.kafkaIncomplete')}` : ''}
                        </div>
                      )}
                    </div>

                    <p className="text-xs" data-testid="kafka-budget">{t('ux.kafkaBudget')}</p>
                    {loadingMsgs ? <p role="status">{t('common.loading')}</p>
                      : messageError ? <p role="alert">{messageError==='scope'?scopeCopy[locale].kafka:t('ux.messagesFailed')}</p>
                      : !msgMeta ? null : messages.length === 0 ? (
                      <div data-testid="kafka-empty-page" role="status" className="rounded-xl border border-dashed border-slate-300 dark:border-slate-700 py-10 text-center text-sm text-slate-500">
                        {msgMeta.truncated || bounds.missing ? copy.partial : keyword.trim() ? copy.filtered : copy.page}
                      </div>
                    ) : (
                      <div className="space-y-2 max-h-[560px] overflow-y-auto pr-1" data-testid="kafka-messages-list">
                        {messages.map((m) => {
                          const rowKey = `${m.partition}:${m.offset}`;
                          const open = expandedMsg.has(rowKey);
                          const empty = m.value.text==='' && m.value.format!=='NULL' && !m.value.truncated;
                          const entries = m.headerEntries ?? Object.entries(m.headers ?? {}).map(([key, value]) => ({ key, value }));
                          return (
                            <div
                              key={rowKey}
                              className="rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50/70 dark:bg-slate-950/60 overflow-hidden"
                            >
                              <button
                                type="button"
                                aria-expanded={open}
                                onClick={() => toggleExpandMsg(rowKey)}
                                className="w-full px-3 py-2 flex flex-wrap items-center gap-2 text-left text-xs hover:bg-slate-100/80 dark:hover:bg-slate-800/50 transition"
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
                                <span className="flex-1 min-w-[6rem] font-mono text-[11px] text-slate-600 dark:text-slate-300 truncate">
                                  {empty ? copy.empty+' · 0 B' : m.value.text ?? 'NULL'}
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
                                        text={entries.length ? JSON.stringify(entries) : null}
                                        format={entries.length ? 'JSON' : 'NULL'}
                                      />
                                    </div>
                                  </div>
                                  <div>
                                    <div className="text-[10px] font-semibold uppercase text-slate-400 mb-1">{t('exp.k.value')}</div>
                                    {empty ? <p className="text-xs">{copy.empty} · 0 B</p> : <ValueViewer
                                      text={m.value.text}
                                      format={m.value.format}
                                      truncated={m.value.truncated}
                                      originalBytes={m.value.originalBytes}
                                    />}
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
                          <th className="px-3 py-2">{t('exp.k.latest')} · {copy.range}</th>
                          <th className="px-3 py-2">Δ offset</th>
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
                      {topicDetail.consumerGroups.some(g => g.totalLag == null) &&
                        <p className="px-3 py-2 text-xs">{lag.note}</p>}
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
                              <td className="px-3 py-2 font-semibold">
                                <Lag value={g.totalLag} unknown={lag.unknown} />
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
                    <p className="break-all text-sm" data-testid="kafka-destination">
                      {destination.target} · {clusterLabel} / <strong>{selectedTopic}</strong>
                    </p>
                    <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                      <label className="block text-xs text-slate-600 dark:text-slate-300">
                        {t('exp.k.key')}
                        <input
                          type="text"
                          value={prodKey}
                          disabled={sending} onChange={(e) => drafts.edit(draftKey, { key: e.target.value })}
                          placeholder="optional-key"
                          data-testid="kafka-produce-key"
                          className="mt-1 w-full min-h-[38px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                        />
                      </label>
                      <label className="block text-xs text-slate-600 dark:text-slate-300">
                        {destination.partition}
                        <input
                          type="number"
                          min={0}
                          value={prodPartition}
                          aria-invalid={invalidPartition}
                          disabled={sending} onChange={(e) => drafts.edit(draftKey, { partition: e.target.value })}
                          placeholder={destination.auto}
                          className="mt-1 w-full min-h-[38px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                        />
                      </label>
                    </div>
                    {invalidPartition && <p role="alert" className="explorer-warning">{destination.invalidPartition}</p>}
                    <label className="block text-xs text-slate-600 dark:text-slate-300">
                      {t('exp.k.value')}
                      <textarea
                        rows={7}
                        required
                        value={prodVal}
                        placeholder='{"event":"explorer_test"}'
                        disabled={sending} onChange={(e) => drafts.edit(draftKey, { value: e.target.value })}
                        data-testid="kafka-produce-value"
                        className="mt-1 w-full p-3 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 font-mono text-xs focus:outline-none focus:ring-2 focus:ring-sky-500/30"
                      />
                    </label>
                    <label className="block text-xs text-slate-600 dark:text-slate-300">
                      {t('exp.k.headers')}
                      <input
                        type="text"
                        value={prodHeaders}
                        disabled={sending} onChange={(e) => drafts.edit(draftKey, { headers: e.target.value })}
                        placeholder='{"source":"explorer"}'
                        className="mt-1 w-full min-h-[38px] px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                      />
                    </label>
                    <button
                      type="submit"
                      disabled={!canSubmit}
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
      {showingGroups && groupState === 'ready' && (
        <div className="rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 overflow-hidden">
          {groups.length === 0 ? (
            <div className="py-12 text-center text-sm text-slate-500">{t('exp.k.noGroups')}</div>
          ) : (
            <div className="divide-y divide-slate-100 dark:divide-slate-800">
              {groups.map((g) => (
                <div key={g.groupId}>
                  <button
                    type="button"
                    aria-expanded={selectedGroupId === g.groupId}
                    onClick={() => handleToggleGroup(g.groupId)}
                    className="w-full px-4 py-3 flex flex-wrap items-center justify-between gap-2 text-left text-xs hover:bg-slate-50 dark:hover:bg-slate-800/40"
                  >
                    <div className="flex min-w-0 flex-wrap items-center gap-2 font-mono font-semibold">
                      {selectedGroupId === g.groupId ? <ChevronDown className="w-4 h-4" /> : <ChevronRight className="w-4 h-4" />}
                      <span className="break-all">{g.groupId}</span>
                      <span className="px-2 py-0.5 rounded-full text-[10px] bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300">
                        {g.state}
                      </span>
                    </div>
                    <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-slate-600 dark:text-slate-300">
                      <span>{t('exp.k.members')}: {g.memberCount}</span>
                      <span>{lag.topics}: {g.topicCount}</span>
                      <span className="font-semibold">{t('exp.k.lag')}: <Lag value={g.totalLag} unknown={lag.unknown} /></span>
                    </div>
                  </button>
                  {selectedGroupId === g.groupId && groupDetail && (
                    <div className="px-4 pb-4 overflow-x-auto bg-slate-50/70 dark:bg-slate-950/50">
                      <p className="pt-3 text-xs">{groupDetail.offsets.length ? lag.note : lag.empty}</p>
                      {groupDetail.offsets.length > 0 && <table className="w-full text-xs font-mono text-left mt-2">
                        <thead className="text-slate-500">
                          <tr>
                            <th className="py-1.5 pr-3">Topic</th>
                            <th className="py-1.5 pr-3">P</th>
                            <th className="py-1.5 pr-3">{lag.committed}</th>
                            <th className="py-1.5 pr-3">{lag.end}</th>
                            <th className="py-1.5">{t('exp.k.lag')}</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-200/60 dark:divide-slate-800">
                          {groupDetail.offsets.map((o) => (
                            <tr key={`${o.topic}:${o.partition}`}>
                              <td className="py-1.5 pr-3">{o.topic}</td>
                              <td className="py-1.5 pr-3">{o.partition}</td>
                              <td className="py-1.5 pr-3">{o.currentOffset ?? lag.missing}</td>
                              <td className="py-1.5 pr-3">{o.endOffset ?? lag.unknown}</td>
                              <td className="py-1.5 font-semibold"><Lag value={o.lag} unknown={lag.unknown} /></td>
                            </tr>
                          ))}
                        </tbody>
                      </table>}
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
                <button type="button" aria-label={t('common.close')} onClick={() => setCreateOpen(false)} className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800">
                  <X className="w-4 h-4" />
                </button>
              </div>
              <p className="break-all text-sm" data-testid="kafka-create-destination">{destination.cluster} · {clusterLabel}</p>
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
