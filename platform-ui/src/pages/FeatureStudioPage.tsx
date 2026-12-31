import { UnavailableSinks } from '../components/CatalogIssue';
import {requestsUsdCheck} from '../utils/featureExamples';
import {AiFeatureCheck,AiConflictLink} from '../components/AiFeatureCheck';
import {checkVisibleFeatures} from '../utils/aiFeatureMatches';
import {DraftConflict, revisionKey, useRevisionText, validRevision} from '../components/FeatureRevision';
import {AiWindowExample} from '../components/AiWindowExample';
import {AiWithdrawalReview} from '../components/AiWithdrawalReview';
import {withdrawalDays,nextReview,type LiveReview} from '../utils/aiWithdrawalReview';
import {DraftScope,RuleExample} from '../components/RuleExample';
import {ManualRecovery} from './features/ManualRecovery';
import {localRule,originalCurrencyOption,matchesRule,requiredFields} from '../utils/featureExamples';
import { ConfirmDialog } from '../components/ConfirmDialog';
import {assetProbeKey} from '../utils/assetStatus';
import {usableLookup, lookupMissing, lookupFields, selectRate, selectedRate, type RateSelection} from '../utils/featureLookups';
import {
  buildConsentScopeFingerprint,
  buildModelConsentPayload,
  detectAmbiguousFxLookup,
  detectAmbiguousFxLookupsInCatalog,
  detectInvalidatedDimensions,
} from '../utils/featureSchemaConsent';
import {fxReviewImpact, hasScriptEdits} from '../utils/featureConfirmation';
import React, { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  ShieldCheck,
  CheckCircle2,
  AlertTriangle,
  Rocket,
  Layers,
  Search,
  Scale,
  Code2,
  RefreshCw,
  SlidersHorizontal,
  Info,
  RotateCcw,
  Send,
  Cpu,
  ShieldAlert,
  ChevronDown,
  ChevronUp,
  History,
  Plus,
  BookOpen,
  X,
  Sparkles,
  Radio,
  Flame,
  Database,
  ArrowRight,
  TrendingUp,
  Coins,
  BarChart3,
  Lock,
} from 'lucide-react';
import { bdpApi, ApiError, isAbortError } from '../api/client';
import type {
  AiDialogueTurnRecord,
  AiSessionSummary,
  AiStatusResponse,
  ComputeJob,
  DatasourceAsset,
  FeatureDraftResponse,
  FeatureKnowledgeItem,
  FeatureMeta,
  RebackfillRequest,
  ScriptValidationResult,
  ScriptViolation,
  UserRole,
} from '../types/api';
import {
  pythonCheckUnavailable, backfillErrorDetail, classifyConfirmationResult, defaultDryRun, hasFeatureFailure, needsBackfillRetry,
} from '../utils/featureConfirmation';
import { canUseJob, matchSourceJobs, sameJobAttempt, type JobRead } from '../utils/jobContracts';
import { FeatureJob, lifecycleHint } from '../components/FeatureJob';
import { CodeViewer } from '../components/CodeViewer';
import { FeatureBackfillNotice } from '../components/FeatureBackfillNotice';
import { FeatureInspectDrawer, type InspectTab } from '../components/FeatureInspectDrawer';
import {disclosure,isCliProvider,ModelConsent,modelDestination} from '../components/AiModelConsent';
import { AiModelConfigModal } from '../components/AiModelConfigModal';
import { useI18n, type TranslationKey } from '../i18n/I18nContext';
import { KnowledgePanel } from '../components/KnowledgePanel';
import { useKnowledgeSearch } from '../hooks/useKnowledgeSearch';
import { useModalBehavior } from '../hooks/useModalBehavior';

import { usePermission } from '../security/PermissionGate';
interface RuleMemory {
  prompt:string;
  draft:FeatureDraftResponse|null;
  reviewedRequest?:string;
  reviewing:boolean;
  selectedKafkaId?:number;
  selectedSinkId?:number;
  selectedJobId?:number;
  picks?:Record<string,number>;
  selectedDims:string[];
  selectedLookups:number[];
  rate?: RateSelection;
  metricOverride:string;
  windowOverride:string;
  editedGroovy:string;
  editedPython:string;
  codeTab:'groovy'|'python';
  validation:ScriptValidationResult|null;
  dryRunBackfill:boolean;
}
type PendingReply = {
  message:string; count:number; reason:'ux.aiTimeout'|'ux.aiStopped'|'ux.aiInterrupted';
  checked?:boolean; failed?:boolean;
};
type ChatNote = {
  text:string; source?:number; sink?:number; job?:number; scope?:string; reply?:PendingReply;
};

interface FeatureStudioPageProps {
  interruptedText?:string;
  clearInterrupted?:()=>void;
  clusters?: import('../types/api').ClusterItem[];
  notes?: {manual?:string;manualOrigin?:string;chat?:string;lastSession?:string;chats?:Map<string,ChatNote>;review?:RuleMemory;resumeManual?:boolean;returnToLookup?:boolean;returnToJob?:boolean};
  lookupPage?:()=>void;
  sourcesPage?:()=>void;
  jobsPage?:()=>void;
  prepareJob?:(source:DatasourceAsset,sink:DatasourceAsset)=>(()=>void)|undefined;
  datasources: DatasourceAsset[];
  jobs: ComputeJob[];
  aiCatalog?:'denied'|'loading'|'error'|'ready';
  retryAiCatalog?:()=>Promise<void>;
  jobRead:JobRead;
  readJobs?:(signal?:AbortSignal,review?:boolean)=>Promise<ComputeJob[]|undefined>;
  features: FeatureMeta[];
  userRole?: UserRole;
  initialized?: boolean;
  loadError?: string | null;
  listEnvironment?: number | null;
  listForbidden?: boolean;
  onRefreshFeatures: () => Promise<void>;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

const TEMPLATE_PRESETS: Array<{
  id: string;
  badgeKey: TranslationKey;
  titleKey: TranslationKey;
  promptKey: TranslationKey;
  dimensions: string[];
  metricType: string;
  windowType: string;
  storageType: 'HBASE' | 'DORIS';
  icon: React.FC<{ className?: string }>;
  gradient: string;
}> = [
  {
    id: 'usd_lifetime',
    badgeKey: 'feat.presetUsdBadge',
    titleKey: 'feat.presetUsdTitle',
    promptKey: 'feat.presetUsdPrompt',
    dimensions: ['user_id', 'currency'],
    metricType: 'SUM',
    windowType: 'LIFETIME',
    storageType: 'HBASE',
    icon: Coins,
    gradient: 'from-sky-500 to-cyan-500',
  },
  {
    id: 'welford_stddev',
    badgeKey: 'feat.presetStdBadge',
    titleKey: 'feat.presetStdTitle',
    promptKey: 'feat.presetStdPrompt',
    dimensions: ['user_id'],
    metricType: 'STDDEV',
    windowType: 'ROLLING',
    storageType: 'HBASE',
    icon: BarChart3,
    gradient: 'from-indigo-500 to-violet-500',
  },
  {
    id: 'dod_growth',
    badgeKey: 'feat.presetDodBadge',
    titleKey: 'feat.presetDodTitle',
    promptKey: 'feat.presetDodPrompt',
    dimensions: ['user_id', 'channel'],
    metricType: 'DOD',
    windowType: 'PERIOD_COMPARE',
    storageType: 'HBASE',
    icon: TrendingUp,
    gradient: 'from-emerald-500 to-teal-500',
  },
];

const AI_QUICK_PROMPTS: TranslationKey[] = [
  'ai.quickTurn1',
  'ai.quickTurn2',
  'ai.quickTurn3',
  'ai.quickGuard',
  'ai.quickKbList',
];

export const FeatureStudioPage: React.FC<FeatureStudioPageProps> = ({
  clusters=[],notes,sourcesPage,lookupPage,jobsPage,prepareJob,
  interruptedText,clearInterrupted,
  datasources,
  aiCatalog='ready',retryAiCatalog,
  jobs,jobRead,readJobs,
  features,
  userRole = 'ADMIN',
  initialized = true,
  loadError = null,
  listEnvironment,
  listForbidden,
  onRefreshFeatures,
  onNotify,
}) => {
  const { t, locale, formatTime, formatNumber } = useI18n();
  const { has, act } = usePermission();
  const isViewer = !act('features:feature:draft');
  const canConfirm = !isViewer && act('features:feature:confirm');
  const ai = has('tab:features:ai') && has('features:ai:view');
  const dialogue = ai && act('features:ai:dialogue');
  const knowledge = has('tab:features:knowledge') && has('features:knowledge:view');
  const configure = act('admin:ai:configure');
  const isAdmin = userRole === 'ADMIN';

  const kafkaSources = datasources.filter(
    (d) =>
      d.datasourceType === 'KAFKA' &&
      d.status !== 'PENDING_VERIFICATION' &&
      d.status !== 'FENCED_COLLISION' &&
      d.status !== 'DISABLED',
  );
  const hbaseLookups = datasources.filter(usableLookup);
  const verifiedSinks = datasources.filter(
    (d) =>
      (d.datasourceType === 'HBASE_SINK' || d.datasourceType === 'DORIS_SINK') &&
      !d.catalogIssue && d.status === 'ACTIVE' &&
      d.physicalVerified !== false,
  );

  const [subTab, setSubTab] = useState<'registry' | 'ai' | 'knowledge' | 'studio'>(() => notes?.resumeManual ? 'studio' : 'registry');
  useEffect(()=>{
    if(notes&&subTab!=='studio')notes.resumeManual=false;
  },[notes,subTab]);

  // ==================== AI Multi-Turn Dialogue State (MySQL Persisted) ====================
  const [aiStatus, setAiStatus] = useState<AiStatusResponse | null>(null);
  const [reviewSend,setReviewSend]=useState<string>();
  const [modelRequired,setModelRequired]=useState<string>();
  const [aiStatusLoading, setAiStatusLoading] = useState(false);
  const [aiModelConfigOpen, setAiModelConfigOpen] = useState(false);
  const [aiModelSwitching, setAiModelSwitching] = useState(false);
  const aiStatusSeqRef = useRef(0);
  const aiStatusAbortRef = useRef<AbortController | null>(null);
  const [aiSessions, setAiSessions] = useState<AiSessionSummary[]>([]);
  const [aiHistoryOpen, setAiHistoryOpen] = useState(false);
  const aiHistoryRef = useModalBehavior(aiHistoryOpen, closeHistory);
  const [aiHistoryLoading, setAiHistoryLoading] = useState(false);
  const [aiSessionId, setAiSessionId] = useState<string | null>(null);
  const [newChat,setNewChat]=useState(false);
  const composing=useRef(false);
  const [chats]=useState(()=>notes?.chats??new Map<string,ChatNote>());
  const [reply,setReply]=useState<PendingReply>();
  // An undo offer lives only in the tab that reviewed this unmodified draft.
  const liveReview=useRef<LiveReview|undefined>(undefined);
  const [undoText,setUndoText]=useState<string>();
  const [restateDays,setRestateDays]=useState<number>();
  const [undoOpen,setUndoOpen]=useState(false);
  function resetUndo(){
    liveReview.current=undefined;
    setUndoOpen(false);
    setUndoText(undefined);
    setRestateDays(undefined);
  }
  const [checkingReply,setCheckingReply]=useState(false);
  const detailRequest=useRef<AbortController|null>(null);
  const listRequest=useRef<AbortController|null>(null);
  const turnRequest=useRef<AbortController|null>(null);
  function cancelDetail(){
    detailRequest.current?.abort();
    detailRequest.current=null;
    setCheckingReply(false);
  }
  function closeHistory(){
    cancelDetail();
    setAiHistoryOpen(false);
  }
  React.useLayoutEffect(()=>()=> {
    listRequest.current?.abort();
    detailRequest.current?.abort();
    turnRequest.current?.abort();
    listRequest.current=detailRequest.current=turnRequest.current=null;
  },[]);
  const [bucketOffer,setBucketOffer]=useState<{id:string;session:string;turn:number;scope:string}>();
  const [aiTurns, setAiTurns] = useState<AiDialogueTurnRecord[]>([]);
  const [aiMaxTurns, setAiMaxTurns] = useState(0);
  const [aiInput, setAiInput] = useState(chats.get('')?.text??(chats.size?'':notes?.chat??''));
  const [inFlight,setInFlight]=useState<{text:string;started:number}>();
  const [aiSending, setAiSending] = useState(false);
  const [aiError, setAiError] = useState<{ code?: string; message: string } | null>(null);
  const [refreshingList,setRefreshingList]=useState(false);
  const [rejectedDraft,setRejectedDraft]=useState<{id:string;code:string;rows:FeatureMeta[]}>();
  const [aiDraft, setAiDraft] = useState<FeatureDraftResponse | null>(null);
  const [aiCodeTab, setAiCodeTab] = useState<'groovy' | 'python'>('groovy');
  const [aiEditedGroovy, setAiEditedGroovy] = useState('');
  const [aiEditedPython, setAiEditedPython] = useState('');
  const [aiValidation, setAiValidation] = useState<ScriptValidationResult | null>(null);
  const [aiValidating, setAiValidating] = useState(false);
  const [aiConfirming, setAiConfirming] = useState(false);
  const [fxAccepted,setFxAccepted]=useState(false);
  const [aiDryRunBackfill, setAiDryRunBackfill] = useState(defaultDryRun);
  const [conversationJob,setConversationJob]=useState<number>();
  const [aiJobPick,setAiJobPick]=useState<number|undefined>(chats.get('')?.job);
  const [retryingCatalog,setRetryingCatalog]=useState(false);
  const catalogReady=aiCatalog==='ready'&&!retryingCatalog;
  const [aiSourcePick,setAiSourcePick]=useState<number|undefined>(chats.get('')?.source);
  const [aiSinkPick,setAiSinkPick]=useState<number|undefined>(chats.get('')?.sink);
  const [aiScopeAtSend,setAiScopeAtSend]=useState<string>();
  const [localCheck,setLocalCheck]=useState<string>();
  const [localId,setLocalId]=useState<string>();
  const [localKey,setLocalKey]=useState<string>();
  const sendingRef=useRef(false);
  const transcript=useRef<HTMLDivElement>(null);
  const aiEditor=useRef<HTMLTextAreaElement>(null);
  const reviewTab=useRef<HTMLButtonElement>(null);
  const revealDraft=useRef<FeatureDraftResponse|null>(null);
  const aiSamples:TranslationKey[]=['ux.aiMax','ux.aiCount','ux.usdExample'];
  const [aiOptionsOpen, setAiOptionsOpen] = useState(false);
  const [aiDetailsOpen, setAiDetailsOpen] = useState(false);
  const [aiExamplesOpen, setAiExamplesOpen] = useState(false);

  // ==================== Feature Knowledge Base State ====================
  const kb = useKnowledgeSearch(subTab === 'knowledge' && knowledge);
  const rebuilding=useRef(false);
  const canMaintain=knowledge && act('features:knowledge:rebuild');
  const maintenanceEpoch=useRef(0);
  React.useLayoutEffect(()=>{return ()=>{maintenanceEpoch.current++}},[canMaintain]);
  const [kbRebuilding, setKbRebuilding] = useState(false);

  // ==================== Shared / Manual Rule-Template State ====================
  const saved=notes?.review;
  const [prompt, setPrompt] = useState(() => saved?.prompt ?? notes?.manual ?? t(TEMPLATE_PRESETS[0].promptKey));
  const [replacePreset,setReplacePreset]=useState<(typeof TEMPLATE_PRESETS)[number]>();
  const [promptDirty, setPromptDirty] = useState(notes?.manual!==undefined||!!saved?.draft);
  const editPrompt = (next:string) => {
    if (notes) {
      // Only manual text edits (including an explicit restore) need the switch guard.
      const origin = notes.manualOrigin ?? prompt;
      notes.manualOrigin = next === origin ? undefined : origin;
      notes.manual = next;
    }
    setPrompt(next);
    setPromptDirty(true);
  };
  useEffect(()=>{
    if(notes) {
      notes.manual=promptDirty ? prompt : undefined;
      notes.chat=aiInput;
    }
  },[prompt,promptDirty,aiInput,notes]);
  const [preflight,setPreflight]=useState<'ux.pythonCheck'|'ux.preflight'>();
  const [reviewedRequest,setReviewedRequest]=useState<string|undefined>(saved?.reviewedRequest);
  const [selectedKafkaId, setSelectedKafkaId] = useState<number | undefined>(saved?.selectedKafkaId ?? kafkaSources[0]?.id);
  const [selectedSinkId, setSelectedSinkId] = useState<number | undefined>(saved?.selectedSinkId ?? verifiedSinks[0]?.id);
  const [selectedDims, setSelectedDims] = useState<string[]>(saved?.selectedDims ?? ['user_id', 'currency']);
  const [selectedLookups, setSelectedLookups] = useState<number[]>(saved?.selectedLookups ?? []);
  const [rate, setRate] = useState<RateSelection | undefined>(saved?.rate);
  const [rateError, setRateError] = useState(false);
  const [picks,setPicks]=useState<Record<string,number>>(saved?.picks??{});
  const [checkingJobs,setCheckingJobs]=useState(false);
  const [selectedJobId, setSelectedJobId] = useState<number|undefined>(saved?.selectedJobId);
  const [metricOverride, setMetricOverride] = useState(saved?.metricOverride ?? '');
  const [windowOverride, setWindowOverride] = useState(saved?.windowOverride ?? '');

  // Manual Draft & Review state
  const [generating, setGenerating] = useState(false);
  const [draftLocked, setDraftLocked] = useState(false);
  const [draft, setDraft] = useState<FeatureDraftResponse | null>(saved?.draft ?? null);
  const [codeTab, setCodeTab] = useState<'groovy' | 'python'>(saved?.codeTab ?? 'groovy');
  const [editedGroovy, setEditedGroovy] = useState(saved?.editedGroovy ?? '');
  const [editedPython, setEditedPython] = useState(saved?.editedPython ?? '');
  const [validating, setValidating] = useState(false);
  const [validation, setValidation] = useState<ScriptValidationResult | null>(saved?.validation ?? null);
  const [confirming, setConfirming] = useState(false);
  const [dryRunBackfill, setDryRunBackfill] = useState(saved?.dryRunBackfill ?? defaultDryRun);
  const [retryingId, setRetryingId] = useState<number | null>(null);
  const [reviewing,setReviewing]=useState(saved?.reviewing??false);
  const [replaceCode,setReplaceCode]=useState(false);
  const codeEdited=hasScriptEdits(draft,editedGroovy,editedPython);
  useEffect(()=>{
    if(!notes||subTab!=='studio')return;
    notes.resumeManual=!!draft||promptDirty||!!selectedLookups.length||!!selectedJobId;
    notes.review={prompt, draft, reviewedRequest, reviewing, selectedKafkaId, selectedSinkId, selectedJobId, picks,
      selectedDims, selectedLookups, rate, metricOverride, windowOverride, editedGroovy, editedPython, codeTab, validation, dryRunBackfill};
  },[notes,subTab,prompt,promptDirty,draft,reviewedRequest,reviewing,selectedKafkaId,selectedSinkId,selectedJobId,picks,
    selectedDims,selectedLookups,rate,metricOverride,windowOverride,editedGroovy,editedPython,codeTab,validation,dryRunBackfill]);
  const returnToInputs=()=>{
    setReviewing(false);
    requestAnimationFrame(()=>document.getElementById('rule-prompt')?.focus());
  };
  // Inspection drawer
  const [inspectState, setInspectState] = useState<{ feature: FeatureMeta; tab: InspectTab } | null>(null);

  useEffect(() => {
    if (!promptDirty) {
      setPrompt(t(TEMPLATE_PRESETS[0].promptKey));
    }
  }, [t, promptDirty]);

  useEffect(() => {
    if (!selectedKafkaId && kafkaSources.length > 0) {
      setSelectedKafkaId(kafkaSources[0].id);
    }
  }, [kafkaSources, selectedKafkaId]);

  useEffect(() => {
    if (!selectedSinkId && verifiedSinks.length > 0) {
      setSelectedSinkId(verifiedSinks[0].id);
    }
  }, [verifiedSinks, selectedSinkId]);

  useEffect(()=>{
    if(!notes?.returnToJob || subTab!=='studio')return;
    const frame=requestAnimationFrame(()=>{
      const link=document.querySelector<HTMLElement>('[data-testid=prepare-feature-job], [data-testid=feature-jobs-link]');
      (link??document.getElementById('rule-prompt'))?.focus();
      notes.returnToJob=false;
    });
    return ()=>cancelAnimationFrame(frame);
  },[notes,subTab]);
  const lookupLink = useRef<HTMLButtonElement>(null);
  useEffect(()=>{
    if (!notes?.returnToLookup || subTab!=='studio') return;
    const frame=requestAnimationFrame(()=>{
      (lookupLink.current ?? document.getElementById('rule-prompt'))?.focus();
      notes.returnToLookup=false;
    });
    return ()=>cancelAnimationFrame(frame);
  },[notes,subTab]);

  const activeSink = verifiedSinks.find((s) => s.id === selectedSinkId) || (selectedSinkId==null ? verifiedSinks[0] : undefined);
  const derivedStorageType: 'HBASE' | 'DORIS' =
    activeSink?.datasourceType === 'DORIS_SINK' ? 'DORIS' : 'HBASE';
  const derivedTargetTable = activeSink
    ? String(
        activeSink.tableName ||
          activeSink.schemaMetadata?.tableName ||
          activeSink.connectionConfig?.tableName ||
          activeSink.connectionConfig?.table ||
          '',
      ).trim()
    : '';

  const applyAiDraftState = (nextDraft: FeatureDraftResponse | null | undefined) => {
    if (nextDraft && nextDraft.stage !== 'CONFIRMED') {
      setAiDraft(nextDraft);
      setAiEditedGroovy(nextDraft.groovyScript);
      setAiEditedPython(nextDraft.pythonScript);
      setAiValidation(nextDraft.validationResult);
    } else {
      setAiDraft(null);
      setAiEditedGroovy('');
      setAiEditedPython('');
      setAiValidation(null);
    }
  };

  function restoreNote(note?:ChatNote){
    setNewChat(false);
    resetUndo();
    setAiInput(note?.text??'');
    setReply(note?.reply);
    setAiScopeAtSend(note?.scope);
    setAiSourcePick(note?.source);
    setAiSinkPick(note?.sink);
    setAiJobPick(note?.job);
    setAiError(null);
    setLocalCheck(undefined);
    setAiOptionsOpen(false);
    setAiDetailsOpen(false);
    setAiExamplesOpen(false);
  }

  const loadAiSessionDetail = async (sid:string, silent=false, check=false) => {
    cancelDetail();
    const request=new AbortController();
    detailRequest.current=request;
    if(check)setCheckingReply(true);
    const timer=window.setTimeout(()=>request.abort(),15000);
    try {
      const detail = await bdpApi.getAiSession(sid,request.signal);
      if(detailRequest.current!==request || detail.sessionId!==sid)return false;
      const turns=detail.turns??[];
      const note=chats.get(sid);
      const previous=note?.reply;
      const arrived=previous && turns.find(turn=>turn.turnIndex===previous.count+1);
      const matches=arrived && arrived.userMessage===previous?.message;
      restoreNote({
        text:matches && note?.text.trim()===previous?.message?'':note?.text??'',
        source:note?.source??detail.defaultDatasourceId??detail.currentDraft?.datasourceId??undefined,
        sink:note?.sink??detail.defaultSinkDatasourceId??detail.currentDraft?.sinkDatasourceId??undefined,
        job:note?.job??detail.defaultJobId??detail.currentDraft?.jobId??undefined,
        scope:note?.scope,
        reply:previous && !arrived?{...previous,checked:turns.length===previous.count,failed:false}:undefined,
      });
      if(arrived&&!matches)setAiError({message:t('ux.aiOtherReply')});
      setAiSessionId(sid);
      setBucketOffer(undefined);
      setAiTurns(turns);
      setConversationJob(detail.defaultJobId??undefined);
      setAiMaxTurns(detail.maxTurns ?? 0);
      applyAiDraftState(detail.currentDraft);
      return true;
    } catch (err) {
      if(detailRequest.current!==request)return false;
      if(check)setReply(prev=>prev&&{...prev,failed:true});
      else if(!silent)onNotify('error',t('ai.toastLoadSessionFail'));
      return false;
    } finally {
      window.clearTimeout(timer);
      if(detailRequest.current===request){
        detailRequest.current=null;
        setCheckingReply(false);
      }
    }
  };

  const loadAiSessions = async (autoRestore = false) => {
    listRequest.current?.abort();
    const request=new AbortController();
    listRequest.current=request;
    const timer=window.setTimeout(()=>request.abort(),15000);
    setAiHistoryLoading(true);
    try {
      const list = await bdpApi.listAiSessions(request.signal);
      if(listRequest.current!==request)return;
      setAiSessions(list);
      if(autoRestore && !chats.has('')){
        const preferred=notes?.lastSession?list.find(s=>s.sessionId===notes.lastSession):list[0];
        if(preferred)await loadAiSessionDetail(preferred.sessionId,true);
      }
    } catch {
      // Session discovery must not discard the current input.
    } finally {
      window.clearTimeout(timer);
      if(listRequest.current===request)setAiHistoryLoading(false);
    }
  };

  const handleRebuildKnowledge = async () => {
    if (!canMaintain || rebuilding.current) return;
    rebuilding.current=true;
    const epoch=maintenanceEpoch.current;
    setKbRebuilding(true);
    try {
      const res = await bdpApi.rebuildFeatureKnowledge();
      if(epoch!==maintenanceEpoch.current)return;
      onNotify(
        'success',
        t('kb.toastRebuildOk'),
        t('kb.toastRebuildDetail', { upserted: res.upsertedCount, removed: res.removedOrphanCount }),
      );
      kb.refresh();
    } catch (err) {
      if(epoch===maintenanceEpoch.current && !isAbortError(err))onNotify('error', t('kb.toastRebuildFail'));
    } finally {
      rebuilding.current=false;
      setKbRebuilding(false);
    }
  };

  const [chatReplacement,setChatReplacement]=useState<string>();
  const suggestChat=(text:string)=>{
    if(aiInput.trim() && aiInput!==text){setChatReplacement(text);return;}
    setAiInput(text);
    setSubTab('ai');
  };
  const handleAskKbInAi = (item: FeatureKnowledgeItem) => {
    const promptByLocale: Record<string, string> = {
      'zh-TW': `請說明 ${item.featureCode} 的計算口徑、維度與公式`,
      'zh-CN': `请说明 ${item.featureCode} 的计算口径、维度与公式`,
      ja: `${item.featureCode} の計算定義・ディメンション・式を教えてください`,
      en: `Explain the definition, dimensions, and formula of ${item.featureCode}`,
    };
    suggestChat(promptByLocale[locale] || promptByLocale['zh-TW']);
  };

  const loadAiStatus = async () => {
    const seq = ++aiStatusSeqRef.current;
    aiStatusAbortRef.current?.abort();
    const ctrl = new AbortController();
    aiStatusAbortRef.current = ctrl;
    setAiStatusLoading(true);
    try {
      const st = await bdpApi.getAiStatus(ctrl.signal);
      if (aiStatusSeqRef.current !== seq) return;
      setAiStatus(st);
      setAiMaxTurns(st.maxTurnsPerSession ?? 0);
    } catch (err) {
      if (isAbortError(err) || aiStatusSeqRef.current !== seq) return;
      setAiStatus(null);
      setAiError({
        code: err instanceof ApiError ? err.code : 'AI_STATUS_ERROR',
        message: t('ux.aiOffline'),
      });
    } finally {
      if (aiStatusSeqRef.current === seq) {
        setAiStatusLoading(false);
      }
    }
  };

  useEffect(() => {
    return () => {
      aiStatusSeqRef.current++;
      aiStatusAbortRef.current?.abort();
    };
  }, []);

  const formatUsableModelOptionLabel = (m: {
    name: string;
    parameterSize?: string | null;
    quantizationLevel?: string | null;
    sizeBytes?: number | null;
  }) => {
    const sizeGb =
      m.sizeBytes && m.sizeBytes > 0 ? `${(m.sizeBytes / (1024 * 1024 * 1024)).toFixed(1)} GB` : null;
    const parts = [m.parameterSize, m.quantizationLevel, sizeGb].filter(Boolean);
    return parts.length > 0 ? `${m.name} (${parts.join(' · ')})` : m.name;
  };

  const encodeProviderModelOption = (providerId: string, modelName: string) => `${providerId}::${modelName}`;

  const parseProviderModelOption = (
    rawSelection: string,
    fallbackProvider: string,
  ): { provider: string; model: string } | null => {
    const rawTrimmed = (rawSelection || '').trim();
    if (!rawTrimmed || rawTrimmed === '__disabled__' || rawTrimmed === '__unselected__') return null;
    for (const knownPrefix of ['ollama::', 'openai-compatible::', 'agy::', 'codex-cli::', 'claude-cli::'] as const) {
      if (rawTrimmed.startsWith(knownPrefix)) {
        const provider = knownPrefix.slice(0, -2);
        const model = rawTrimmed.slice(knownPrefix.length).trim();
        return model ? { provider, model } : null;
      }
    }
    return { provider: fallbackProvider, model: rawTrimmed };
  };

  const handleQuickModelSwitch = async (rawSelection: string) => {
    if (!aiStatus || aiModelSwitching) {
      return;
    }
    const displayedProvider = aiStatus.providerId;
    const parsed = parseProviderModelOption(rawSelection, displayedProvider);
    if (!parsed) {
      return;
    }
    const targetProvider = parsed.provider;
    const trimmed = parsed.model;
    if (
      !trimmed ||
      (targetProvider !== 'ollama' && targetProvider !== 'openai-compatible' && !isCliProvider(targetProvider)) ||
      (targetProvider === displayedProvider && trimmed === aiStatus.modelName)
    ) {
      return;
    }
    const displayedOptVersion = aiStatus.optVersion;
    const displayedEnvId = aiStatus.environmentId;
    const displayedEnvCode = aiStatus.environmentCode;
    setAiModelSwitching(true);
    try {
      if (typeof displayedOptVersion !== 'number') {
        await loadAiStatus();
        onNotify('error', 'AI model status revision is outdated; refreshed model catalog.');
        return;
      }
      const currentCfg = await bdpApi.getAiConfig();
      const envIdDrifted =
        displayedEnvId != null &&
        currentCfg.environmentId != null &&
        currentCfg.environmentId !== displayedEnvId;
      const envCodeDrifted =
        Boolean(displayedEnvCode) &&
        Boolean(currentCfg.environmentCode) &&
        currentCfg.environmentCode !== displayedEnvCode;
      if (
        currentCfg.provider !== displayedProvider ||
        currentCfg.optVersion !== displayedOptVersion ||
        envIdDrifted ||
        envCodeDrifted
      ) {
        await loadAiStatus();
        onNotify(
          'error',
          `AI configuration changed concurrently (expected v${displayedOptVersion}/${displayedProvider}, actual v${currentCfg.optVersion}/${currentCfg.provider}); refreshed catalog.`,
        );
        return;
      }
      await bdpApi.updateAiConfig({
        environmentId: displayedEnvId ?? currentCfg.environmentId ?? undefined,
        environmentCode: displayedEnvCode || currentCfg.environmentCode || undefined,
        optVersion: displayedOptVersion,
        provider: targetProvider,
        verifyConnectivity: true,
        ollama: targetProvider === 'ollama' ? { model: trimmed } : undefined,
        openai: targetProvider === 'openai-compatible' ? { model: trimmed } : undefined,
        localCli:
          targetProvider === 'agy'
            ? { agyModel: trimmed }
            : targetProvider === 'codex-cli'
              ? { codexModel: trimmed }
              : targetProvider === 'claude-cli'
                ? { claudeModel: trimmed }
                : undefined,
      });
      await loadAiStatus();
      onNotify('success', t('ai.cfgQuickSwitchedToast', { model: trimmed }));
    } catch (err) {
      if (!isAbortError(err)) {
        onNotify('error', err instanceof Error ? err.message : String(err));
      }
      await loadAiStatus();
    } finally {
      setAiModelSwitching(false);
    }
  };

  useEffect(() => {
    if (subTab === 'ai' && ai) {
      loadAiStatus();
      loadAiSessions(!aiSessionId && !aiDraft && !aiSending && !aiInput.trim());
    } else if (subTab === 'knowledge' && knowledge) {
      if (dialogue) loadAiStatus();
    }
  }, [subTab]);

  const activeKafka = kafkaSources.find((k) => k.id === selectedKafkaId) || (selectedKafkaId==null ? kafkaSources[0] : undefined);
  const candidateDimensions = activeKafka?.candidateDimensions ?? [];
  const invalidatedDims = detectInvalidatedDimensions(selectedDims, candidateDimensions);
  const template = TEMPLATE_PRESETS.find(p => t(p.promptKey) === prompt);
  const templateDims = template?.dimensions;
  const missingDims=templateDims?.filter(d=>!candidateDimensions.includes(d)||!selectedDims.includes(d))??[];
  const lookup = hbaseLookups.find(asset => asset.id === selectedLookups[0]);
  const fxQualifier = selectedRate(lookup, rate);
  const ambiguousFx = detectAmbiguousFxLookup(lookup, fxQualifier);
  const ambiguousCatalogLookups = detectAmbiguousFxLookupsInCatalog(hbaseLookups);
  useEffect(() => {
    if (rate && !fxQualifier) setRate(undefined);
  }, [rate, fxQualifier]);
  const missingFx=lookupMissing(prompt,selectedLookups,hbaseLookups);
  const sourceIssue=!activeKafka?t('ux.noStream'):!activeSink?t('feat.formNoVerifiedSinks'):'';
  const draftIssue=sourceIssue || (invalidatedDims.length ? t('ux.missingDims')+' · '+invalidatedDims.join(', ')
    : missingFx ? t(hbaseLookups.length?'ux.fxChoose':'ux.fxMissing')
    : (ambiguousFx.ambiguous || (lookup && !fxQualifier)) ? t('ux.selectRate')
    : missingDims.length ? t('ux.missingDims')+' · '+missingDims.join(', ') : '');
  const sinkHealth=(id?:number|null)=>{
    const asset=verifiedSinks.find(s=>s.id===id);
    return clusters.find(c=>c.id===asset?.clusterId)?.healthStatus||'UNKNOWN';
  };
  const visibleJobs=jobRead==='ready'?jobs:[];
  const {job: candidate}=matchSourceJobs(visibleJobs,activeKafka,selectedJobId);
  // Pin even a unique suggestion once seen. A disappearing subscription is not consent to switch.
  useEffect(()=>{
    if(selectedJobId===undefined && candidate)setSelectedJobId(candidate.id);
  },[candidate,selectedJobId]);
  const targetJob=canUseJob(candidate)?candidate:undefined;
  const [changedJob,setChangedJob]=useState<number>();
  const attached=useRef(true);
  React.useLayoutEffect(()=>{attached.current=true;return ()=>{attached.current=false}},[]);
  const jobAccess={jobs:visibleJobs,jobRead,changedJob,refreshJobs:readJobs?async()=>{
    if(checkingJobs||checking.current)return false;
    setChangedJob(undefined);
    setCheckingJobs(true);
    try{return !!(await readJobs())}finally{setCheckingJobs(false)}
  }:undefined};
  const checking=useRef(false);
  const recheck=async(job:ComputeJob,sourceId:number,rebuild=false)=>{
    const host=(document.activeElement as HTMLElement|null)?.closest('form, #manual-review, [data-testid="ai-draft-review-panel"]');
    setChangedJob(undefined);
    // Use the existing before/after permission checks for draft submissions.
    const latest=rebuild ? await readJobs?.() : await readJobs?.(undefined,true);
    if (!attached.current)return false;
    if(!latest || !sameJobAttempt(job,latest,{id:sourceId,environmentId:job.environmentId},rebuild)){
      setChangedJob(job.id);
      requestAnimationFrame(()=>{
        const panel=host?.querySelector<HTMLElement>('.feature-job');
        panel?.focus({preventScroll:true});
        panel?.scrollIntoView({block:'center'});
      });
      return false;
    }
    return true;
  };

  const manualRequest={
    prompt:prompt.trim(),datasourceId:activeKafka?.id,sinkDatasourceId:activeSink?.id,
    jobId:targetJob?.id,dimensions:selectedDims.filter(d=>candidateDimensions.includes(d)),
    lookupDatasourceIds:selectedLookups,fxQualifier,metricType:metricOverride||undefined,windowType:windowOverride||undefined,
    storageType:derivedStorageType,targetTable:derivedTargetTable||undefined,
  } as const;
  // Adding a job to an unbound review does not change the compiled rule.
  const requestKey=JSON.stringify({...manualRequest,jobId:undefined});
  const rateMismatch = !!draft && !!fxQualifier &&
    (draft.coreLogicSummary.fxQualifier !== fxQualifier || draft.lookupDatasourceIds?.[0] !== lookup?.id);
  const staleDraft = !!draft && (requestKey !== reviewedRequest || rateMismatch || missingFx ||
    (draft.jobId!=null && selectedJobId!==undefined && selectedJobId!==draft.jobId));
  useEffect(()=>{
    if(!draft||!reviewing||subTab!=='studio')return;
    const review=document.getElementById('manual-review');
    review?.focus({preventScroll:true});
    review?.scrollIntoView({block:'start'});
  },[draft?.draftId,reviewing,subTab]);
  const reviewSource=(review:FeatureDraftResponse)=>kafkaSources.find(k=>k.id===review.datasourceId);
  const draftJob=(review:FeatureDraftResponse)=>matchSourceJobs(visibleJobs,reviewSource(review),
    review.jobId??picks[review.draftId]??0).job;
  const availableSink=(id?:number|null)=>!!verifiedSinks.some(s=>s.id===id) && sinkHealth(id)!=='DOWN';

  // ==================== AI Multi-Turn Handlers ====================
  const ensureAiSession = async (signal:AbortSignal): Promise<string> => {
    if (aiSessionId && !needsFreshSession) return aiSessionId;
    const created = await bdpApi.createAiSession({
      ...aiBindings(),
    },signal);
    signal.throwIfAborted();
    if(!aiSessionId)chats.delete('');
    if(needsFreshSession){
      setAiTurns([]);
      applyAiDraftState(null);
      setAiScopeAtSend(undefined);
    }
    setConversationJob(aiJob?.id);
    setAiSessionId(created.sessionId);
    setAiMaxTurns(created.maxTurns ?? 0);
    loadAiSessions(false);
    return created.sessionId;
  };

  const clearAiDraftState = () => {
    applyAiDraftState(null);
  };

  const handleSendAiTurn = async (approval?:string, accept=false) => {
    if (accept && (!activeOffer || aiInput || approval || reply || !allowLocal)) return;
    if ((!canChat && !localUsd && !accept) || pending || edited || sendingRef.current) return;
    const trimmed = accept ? t('ux.bucketReply') : aiInput.trim();
    if (!trimmed) {
      onNotify('error', t('feat.toastPromptRequired'));
      return;
    }
    if ((!aiSource || !aiOutput) && trimmed!==t('ai.quickKbList')) {
      openBindings();return;
    }
    if(reply&&!reply.checked)return;
    // Hints only skip the prompt, never authorize a provider. The API checks the pinned route.
    const tryRule=accept || (usdHint || trimmed===t('ai.quickKbList')) && modelRequired!==trimmed;
    const ask=canChat && !tryRule && (destination==='MAY_LEAVE'||destination==='UNKNOWN');
    if(approval!==undefined && (approval!==sendScope || !ask))return;
    if(ask && !approval){setReviewSend(sendScope);return}
    setReviewSend(undefined);
    cancelDetail();
    const request=new AbortController();
    turnRequest.current=request;
    let timedOut=false;
    const timer=window.setTimeout(()=>{timedOut=true;request.abort()},90000);
    let posted=false;
    const count=needsFreshSession?0:aiTurns.length;
    setReply(undefined);
    sendingRef.current=true;
    setInFlight({text:trimmed,started:Date.now()});
    setAiSending(true);
    setAiError(null);
    setLocalCheck(undefined);
    setAiDetailsOpen(false);setAiOptionsOpen(false);setAiExamplesOpen(false);
    try {
      const sid = await ensureAiSession(request.signal);
      request.signal.throwIfAborted();
      posted=true;
      setReply({message:trimmed,count,reason:'ux.aiInterrupted'});
      const resp = await bdpApi.sendAiTurn(sid, {
        message: trimmed,
        ...aiBindings(),
        bucketOfferId: accept || isBucketReply ? activeOffer?.id : undefined,
        rulesOnly: accept || isBucketReply || !canChat || (tryRule && !aiStatus?.modelDestination),
        modelConsent: approval && aiStatus ? buildModelConsentPayload({
          status: aiStatus,
          destination,
          sessionId: sid,
          turnCount: count,
          source: aiSource,
          sink: aiOutput,
          jobId: aiJob?.id,
          lookups: hbaseLookups,
        }) : undefined,
        expectedTurnCount:count,
      },request.signal);
      request.signal.throwIfAborted();
      setReply(undefined);

      const turnRec: AiDialogueTurnRecord = {
        turnIndex: resp.turnIndex,
        userMessage: trimmed,
        status: resp.status,
        assistantReply: resp.assistantReply,
        clarificationQuestions: resp.clarificationQuestions || [],
        unsupportedConstraints: resp.unsupportedConstraints || [],
        validationIssues: resp.validationIssues || [],
        referencedKnowledge: resp.referencedKnowledge || [],
        draftId: resp.draft?.draftId || null,
        providerId: resp.providerId,
        modelName: resp.modelName,
        skillVersion: resp.skillVersion,
        latencyMs: resp.latencyMs,
        createdAt: resp.createdAt,
      };
      const proof=liveReview.current;
      const review=nextReview(proof,resp,sid,aiScope,{
        source:aiSource?.id,sourceVersion:aiSource?.version,sink:aiOutput?.id,sinkVersion:aiOutput?.version,job:aiJob?.id,
      });
      const original=review.offer && aiSessionId===sid && aiScopeAtSend===aiScope
        ? aiTurns[review.offer-1] : undefined;
      const revised=proof && aiTurns[proof.origin-1];
      const days=proof && revised && aiSessionId===sid && aiScopeAtSend===aiScope &&
        revised.turnIndex===proof.origin && revised.draftId===proof.draftId ? review.restate : undefined;
      setRestateDays(days);
      setUndoText(days ? t('ux.aiRebuiltRequest').replace('{n}',String(days)) : original && original.turnIndex===review.offer && original.draftId===proof?.draftId
        ? original.userMessage : undefined);
      liveReview.current=review.live;
      setModelRequired(undefined);
      setBucketOffer(resp.bucketOfferId && resp.status==='NEEDS_CLARIFICATION' && resp.providerId==='platform-rule'
        ? {id:resp.bucketOfferId,session:sid,turn:resp.turnIndex,scope:aiScope} : undefined);
      setAiTurns((prev) => [...prev, turnRec]);
      setAiInput('');
      setConversationJob(aiJob?.id);
      setAiScopeAtSend(aiScope);
      loadAiSessions(false);

      if (resp.status === 'READY_FOR_DRAFT' && resp.draft) {
        revealDraft.current=resp.draft;
        applyAiDraftState(resp.draft);
      } else {
        clearAiDraftState();
        setLocalId(undefined);
      }
    } catch (err) {
      if(turnRequest.current!==request)return;
      const code=err instanceof ApiError?err.code:undefined;
      if(code==='AI_BUCKET_OFFER_EXPIRED'){
        setBucketOffer(undefined);
        setReply(undefined);
        setAiError({code,message:t('ux.bucketExpired')});
        return;
      }
      if(code==='AI_MODEL_CONFIRMATION_REQUIRED'||code==='AI_MODEL_ROUTE_CHANGED'){
        setReply(undefined);
        setModelRequired(trimmed);
        setAiError({code,message:disclosure[locale].changed});
        void loadAiStatus();
        return;
      }
      const reason=timedOut?'ux.aiTimeout':request.signal.aborted?'ux.aiStopped':'ux.aiInterrupted';
      if(posted && (!(err instanceof ApiError) || !err.status || err.status>=500 || [408,409].includes(err.status))){
        setReply({message:trimmed,count,reason});
      }else{
        setReply(undefined);
        const message = code==='INVALID_TARGET_TABLE_OVERRIDE'||code==='SINK_DATASOURCE_REQUIRED' ? 'ux.aiNeedsSink'
          : usdHint ? 'ux.fxFailed' : 'ux.aiFailed';
        setAiError({code,message:posted?t(message):t(reason)+' '+t('ux.aiUnsent')});
      }
    } finally {
      window.clearTimeout(timer);
      if(turnRequest.current!==request)return;
      turnRequest.current=null;
      sendingRef.current=false;
      setInFlight(undefined);
      setAiSending(false);
    }
  };

  const handleNewAiSession = async () => {
    if ((!canChat&&!allowLocal)||edited||sendingRef.current||pending) return;
    cancelDetail();
    const request=new AbortController();
    turnRequest.current=request;
    const timer=window.setTimeout(()=>request.abort(),15000);
    sendingRef.current=true;
    setAiSending(true);
    setAiError(null);
    try {
      const created = await bdpApi.createAiSession({
        ...aiBindings(),
      },request.signal);
      request.signal.throwIfAborted();
      restoreNote({text:'',source:aiSource?.id,sink:aiOutput?.id,job:aiJob?.id});
      setNewChat(true);
      setConversationJob(aiJob?.id);
      setAiSessionId(created.sessionId);
      setAiMaxTurns(created.maxTurns ?? 0);
      setAiTurns([]);
      setAiScopeAtSend(undefined);
      setLocalCheck(undefined);
      setAiExamplesOpen(false);
      clearAiDraftState();
      setAiHistoryOpen(false);
      void loadAiSessions(false);
    } catch (err) {
      if(turnRequest.current===request)onNotify('error', t('ai.toastTurnError'), t('ux.aiFailed'));
    } finally {
      window.clearTimeout(timer);
      if(turnRequest.current!==request)return;
      turnRequest.current=null;
      sendingRef.current=false;
      setInFlight(undefined);
      setAiSending(false);
    }
  };

  const handleSelectAiSession = async (sid: string) => {
    if(sendingRef.current)return;
    const ok = await loadAiSessionDetail(sid, false);
    if (ok) {
      setAiHistoryOpen(false);
    }
  };

  const revisionText = useRevisionText();
  const [archivedDrafts,setArchivedDrafts]=useState<ReadonlySet<string>>(new Set());
  const [rejectedReviews, setRejectedReviews] = useState<ReadonlySet<string>>(new Set());
  const [rejectedRebuilds, setRejectedRebuilds] = useState<ReadonlySet<string>>(new Set());
  const activeReviews = useRef({aiDraft,draft});
  React.useLayoutEffect(() => { activeReviews.current = {aiDraft,draft}; }, [aiDraft,draft]);
  const stillReviewing = (review: FeatureDraftResponse, ai: boolean) => attached.current &&
    (ai ? activeReviews.current.aiDraft : activeReviews.current.draft) === review;
  // Invalidate in-flight checks on every committed change, including A -> B -> A.
  // Neither a matching draft reference nor matching final text renews consent.
  const aiReviewEpoch = useRef(0);
  const manualReviewEpoch = useRef(0);
  const [interrupted,setInterrupted] = useState<string>();
  const beginReviewCheck = (review: FeatureDraftResponse, ai: boolean) => {
    const epoch = ai ? aiReviewEpoch : manualReviewEpoch;
    const start = epoch.current;
    setInterrupted(undefined);
    return () => {
      if (!stillReviewing(review,ai)) return false;
      if (start === epoch.current) return true;
      if (ai) setFxAccepted(false);
      setInterrupted(revisionKey(review));
      return false;
    };
  };
  const reviewBlocked = (review: FeatureDraftResponse) => !validRevision(review.revision) ||
    archivedDrafts.has(review.draftId) || rejectedReviews.has(revisionKey(review));
  const blockConflict = (err: unknown, review: FeatureDraftResponse, ai: boolean) => {
    if (!stillReviewing(review,ai)) return true;
    if (ai && err instanceof ApiError && err.code==='AI_SESSION_ARCHIVED') {
      setArchivedDrafts(prev=>new Set(prev).add(review.draftId));
      setAiValidation(null);
      setFxAccepted(false);
      return true;
    }
    if (!(err instanceof ApiError) || !['DRAFT_REVISION_REQUIRED','DRAFT_REVISION_CONFLICT',
        'DRAFT_ALREADY_CONFIRMED','DRAFT_NOT_FOUND','OPTIMISTIC_LOCK_CONFLICT'].includes(err.code ?? '')) return false;
    setRejectedReviews(prev => new Set(prev).add(revisionKey(review)));
    (ai ? setAiValidation : setValidation)(null);
    return true;
  };
  const saveScripts = async (review:FeatureDraftResponse, ai:boolean, groovy:string, python:string, alignAggregation?:string) => {
    if (!stillReviewing(review,ai) || reviewBlocked(review)) return;
    const revised = await bdpApi.reviseDraft(review.draftId, {
      expectedRevision:review.revision, alignAggregation, editedGroovyScript:groovy, editedPythonScript:isAdmin ? python : undefined,
    });
    if (!stillReviewing(review,ai)) return;
    if (revised?.draftId !== review.draftId || revised.environmentId !== review.environmentId ||
        revised.stage !== 'DRAFT_REVIEW' || revised.revision !== review.revision+1) {
      throw new ApiError('Unverified draft revision','DRAFT_REVISION_CONFLICT');
    }
    if (ai) {
      applyAiDraftState(revised);
      setFxAccepted(false);
    }
    else {
      setDraft(revised);
      setEditedGroovy(revised.groovyScript);
      setEditedPython(revised.pythonScript);
      setValidation(revised.validationResult);
    }
    return revised;
  };

  const needsFxReview = (err: unknown, review: FeatureDraftResponse, ai: boolean) => {
    if (!(err instanceof ApiError) || err.code !== 'FX_REVIEW_REQUIRED') return false;
    const mark = (current: FeatureDraftResponse | null) => current?.draftId === review.draftId
      ? {...current, fxReviewRequired:true} : current;
    (ai ? setAiDraft : setDraft)(mark);
    requestAnimationFrame(() => document.getElementById('fx-blocked-' + review.draftId)?.focus());
    return true;
  };

  const handleValidateAiScripts = async (alignAggregation?:string) => {
    if (isViewer || !aiDraft || reviewBlocked(aiDraft) || aiValidating || aiConfirming || aiDraft.fxReviewRequired) return;
    const current = beginReviewCheck(aiDraft,true);
    setAiValidating(true);
    try {
      const effectivePython = isAdmin ? aiEditedPython : aiDraft?.pythonScript || aiEditedPython;
      const res = await bdpApi.validateScripts(aiEditedGroovy, effectivePython);
      if (!current()) return;
      setAiValidation(res);
      if (res.valid && aiDraft) {
        try {
          const revised = await saveScripts(aiDraft,true,aiEditedGroovy,aiEditedPython,alignAggregation);
          if (!revised) return;
          if (revised.aggregationReview?.conflict) onNotify('error',revisionText('aggregateConflict'),revisionText('fixMetric'));
          else onNotify('success', t('feat.toastValidateOk'), t('feat.toastValidateOkDetail', { rev: revised.revision }));
        } catch (revErr) {
          if (blockConflict(revErr,aiDraft,true) || needsFxReview(revErr, aiDraft, true)) return;
          onNotify('error', t('ai.toastReviseFail'), revErr instanceof Error ? revErr.message : String(revErr));
        }
      } else if (!res.valid) {
        onNotify('error', t('feat.toastValidateFail', { count: res.violations.length }), res.violations[0]?.message);
      }
    } catch (err) {
      if (err instanceof ApiError && err.details && typeof err.details === 'object') {
        const det = err.details as ScriptValidationResult;
        if (Array.isArray(det.violations)) setAiValidation(det);
      }
      onNotify('error', t('feat.toastValidateFail', { count: 1 }), err instanceof Error ? err.message : String(err));
    } finally {
      setAiValidating(false);
    }
  };

  const notifyBackfillFailure = (feature: FeatureMeta) => {
    onNotify('error', t('feat.backfillFailed', { code: feature.featureCode }), backfillErrorDetail(feature));
  };

  const confirmReviewedDraft = async (mode: 'ai' | 'manual') => {
    const ai = mode === 'ai';
    const review = ai ? aiDraft : draft;
    if (!ai && (manualCodeConflict || (manualCheck && refreshingList))) return;
    if (ai && (refreshingList || codeConflict || outdated || (fxPreview && !aiDryRunBackfill && !fxAccepted)))return;
    if ((!ai && (staleDraft || generating)) || !review || review.fxReviewRequired || !canConfirm || (ai ? aiSending || aiConfirming : confirming)) return;
    if ((ai ? aiValidation : validation)?.valid === false) return;
    if (reviewBlocked(review) || (ai ? aiValidating : validating)) return;
    if (review.aggregationReview?.conflict &&
        !hasScriptEdits(review,ai?aiEditedGroovy:editedGroovy,ai?aiEditedPython:editedPython)) return;
    const dryRun = ai ? aiDryRunBackfill : dryRunBackfill;
    const boundJob = draftJob(review);
    if (checking.current || checkingJobs)return;
    if (!dryRun && (!canUseJob(boundJob) || !availableSink(review.sinkDatasourceId))) {
      onNotify('error', t('feat.draftJobMismatch'));
      return;
    }
    const current = beginReviewCheck(review,ai);
    const setBusy = ai ? setAiConfirming : setConfirming;
    checking.current=true;
    setBusy(true);
    try {
      if (!dryRun && (!boundJob || !await recheck(boundJob,review.datasourceId))) {
        if (ai && stillReviewing(review,true)) setFxAccepted(false);
        return;
      }
      // Last synchronous gate before either PUT (save only) or POST (confirm).
      if (!current()) return;
      const groovy = ai ? aiEditedGroovy : editedGroovy;
      const python = ai ? aiEditedPython : editedPython;
      const groovyChanged = groovy !== review.groovyScript;
      const pythonChanged = isAdmin && python !== review.pythonScript;
      if (groovyChanged || pythonChanged) {
        // A save returns a new revision. Never approve it on behalf of the reviewer.
        const revised = await saveScripts(review,ai,groovy,python);
        if (revised) {
          (ai ? setAiDryRunBackfill : setDryRunBackfill)(true);
          onNotify('info',revisionText('next'), 'r'+revised.revision);
          requestAnimationFrame(() => {
            const panel = document.getElementById(ai ? 'ai-review' : 'manual-review');
            panel?.focus({preventScroll:true});
            panel?.scrollIntoView({block:'start'});
          });
        }
        return;
      }
      if (!stillReviewing(review,ai)) return;
      const response = await bdpApi.confirmDraft(review.draftId, {
        expectedRevision:review.revision,
        confirmedBy: 'platform-engineer',
        jobId: dryRun ? undefined : boundJob?.id,
        cutoffTs: Date.now(),
        dryRunBackfill: dryRun,
      });
      if (!stillReviewing(review,ai)) return;
      const result = classifyConfirmationResult(response, dryRun);
      if (result.kind === 'preview') {
        onNotify('success', t('feat.previewDone'), t('feat.previewRetained'));
        return;
      }
      if (result.kind === 'failed') {
        onNotify('error', t('feat.toastConfirmFail'), backfillErrorDetail(response) ||
          (dryRun ? t('feat.previewRetained') : undefined));
        return;
      }

      // Both persisted outcomes consume the draft. Retry against the feature ID, never the draft.
      const created = result.feature;
      if (result.kind === 'backfill_failed') {
        notifyBackfillFailure(created);
      } else {
        onNotify('success', t('ux.ajRegistered', { code: created.featureCode }), t(lifecycleHint(created,visibleJobs)));
      }
      if (ai) clearAiDraftState();
      else {
        setDraft(null);
        setReviewing(false);
        if (notes) {
          delete notes.review;
          if (notes.manual === prompt) delete notes.manualOrigin;
        }
      }
      setSubTab('registry');
      setInspectState({ feature: created, tab: result.kind === 'backfill_failed' ? 'scripts' : 'query' });
      await onRefreshFeatures();
    } catch (err) {
      if (isAbortError(err) || blockConflict(err,review,ai) || needsFxReview(err, review, ai)) return;
      if (err instanceof ApiError && err.code==='DRAFT_AGGREGATION_CONFLICT') {
        onNotify('error',revisionText('aggregateConflict'),revisionText('fixMetric'));
        return;
      }
      if ((ai || review.coreLogicSummary.naming?.alignedFrom) && err instanceof ApiError
          && ['FEATURE_DUPLICATE_CODE', 'FEATURE_CODE_CONFLICT', 'FEATURE_NAME_CONFLICT'].includes(err.code ?? '')) {
        setRejectedDraft({id:review.draftId,code:review.coreLogicSummary.featureCode,rows:features});
        requestAnimationFrame(()=>document.getElementById('ai-list-check')?.focus());
        return;
      }
      if (err instanceof ApiError && err.details && typeof err.details === 'object') {
        const det = err.details as ScriptValidationResult;
        if (Array.isArray(det.violations)) (ai ? setAiValidation : setValidation)(det);
      }
      if(err instanceof ApiError && err.code==='STALE_ATTEMPT_OR_VERSION_ACK'){
        onNotify('error',t('ux.ajConflict'));
        await Promise.all([onRefreshFeatures(),readJobs?.()]);
      }else onNotify('error', t('feat.toastConfirmFail'), err instanceof Error ? err.message : String(err));
    } finally {
      checking.current=false;
      setBusy(false);
    }
  };

  // ==================== Manual Rule-Template Handlers ====================
  const toggleDim = (dim: string) => {
    setReviewSend(undefined);
    setFxAccepted(false);
    setSelectedDims((prev) => {
      const validPrev = prev.filter((x) => candidateDimensions.includes(x));
      if (validPrev.includes(dim)) {
        return validPrev.length > 1 ? validPrev.filter((x) => x !== dim) : validPrev;
      }
      return [...validPrev, dim];
    });
  };

  const toggleLookup = (id: number) => {
    setReviewSend(undefined);
    setFxAccepted(false);
    const next = selectedLookups.includes(id) ? undefined : hbaseLookups.find(h => h.id === id);
    setSelectedLookups(next ? [id] : []);
    setRate(next && selectRate(next));
    setRateError(false);
  };

  const applyPreset = (preset: (typeof TEMPLATE_PRESETS)[number]) => {
    if (notes) delete notes.manualOrigin;
    setPrompt(t(preset.promptKey));
    setSelectedLookups([]);
    setRate(undefined);
    setRateError(false);
    setPromptDirty(true);
    const validDims = preset.dimensions.filter((d) => candidateDimensions.includes(d));
    setSelectedDims(validDims.length > 0 ? validDims : candidateDimensions.slice(0, 1));
    setMetricOverride(preset.metricType);
    setWindowOverride(preset.windowType);
    const preferredSink =
      verifiedSinks.find((s) =>
        preset.storageType === 'HBASE' ? s.datasourceType === 'HBASE_SINK' : s.datasourceType === 'DORIS_SINK',
      ) || (selectedSinkId==null ? verifiedSinks[0] : undefined);
    if (preferredSink) {
      setSelectedSinkId(preferredSink.id);
    }

  };

  const handleGenerateDraft = async () => {
    if (isViewer || generating || validating || confirming) return;
    if (!prompt.trim()) {
      document.getElementById('rule-prompt')?.focus();
      onNotify('error',t('feat.toastPromptRequired'));
      return;
    }
    if (draftIssue || !activeSink || !activeKafka) {
      onNotify('error', t('feat.toastDraftFail'), draftIssue || t('feat.formNoVerifiedSinks'));
      return;
    }
    setDraftLocked(false);
    setPreflight(undefined);
    setGenerating(true);
    try {
      setRateError(false);
      const res = await bdpApi.createDraft(manualRequest);
      setReviewedRequest(requestKey);
      setDraft(res);
      setEditedGroovy(res.groovyScript);
      setEditedPython(res.pythonScript);
      setValidation(res.validationResult);
      setReviewing(true);
    } catch (err) {
      if (err instanceof ApiError && err.code === 'UPGRADE_MAINTENANCE_LOCKED') {
        setDraftLocked(true);
      } else if (err instanceof ApiError && ['FX_QUALIFIER_REQUIRED','INVALID_FX_QUALIFIER','INVALID_FX_LOOKUP'].includes(err.code ?? '')) {
        setRate(undefined);
        setRateError(true);
        document.getElementById('fx-qualifier')?.focus();
      } else if (err instanceof ApiError && err.code==='SCRIPT_PREFLIGHT_FAILED') {
        setPreflight(pythonCheckUnavailable(err.details)?'ux.pythonCheck':'ux.preflight');
      } else {
        onNotify('error', t('feat.toastDraftFail'), err instanceof Error ? err.message : String(err));
      }
    } finally {
      setGenerating(false);
    }
  };

  const handleValidateScripts = async (alignAggregation?:string) => {
    if (isViewer || !draft || reviewBlocked(draft) || validating || confirming || draft.fxReviewRequired || staleDraft || generating) return;
    const current = beginReviewCheck(draft,false);
    setValidating(true);
    try {
      const effectivePython = isAdmin ? editedPython : draft?.pythonScript || editedPython;
      const res = await bdpApi.validateScripts(editedGroovy, effectivePython);
      if (!current()) return;
      setValidation(res);
      if (res.valid && draft) {
        const revised = await saveScripts(draft,false,editedGroovy,editedPython,alignAggregation);
        if (!revised) return;
        if (revised.aggregationReview?.conflict) onNotify('error',revisionText('aggregateConflict'),revisionText('fixMetric'));
        else onNotify('success', t('feat.toastValidateOk'), t('feat.toastValidateOkDetail', { rev: revised.revision }));
      } else if (!res.valid) {
        onNotify('error', t('feat.toastValidateFail', { count: res.violations.length }), res.violations[0]?.message);
      }
    } catch (err) {
      if (blockConflict(err,draft,false) || needsFxReview(err, draft, false)) return;
      if (err instanceof ApiError && err.details && typeof err.details === 'object') {
        const det = err.details as ScriptValidationResult;
        if (Array.isArray(det.violations)) setValidation(det);
      }
      onNotify('error', t('feat.toastValidateFail', { count: 1 }), err instanceof Error ? err.message : String(err));
    } finally {
      setValidating(false);
    }
  };

  const retryBackfill = async (feature: FeatureMeta, request: RebackfillRequest) => {
    if (!act('features:feature:backfill') || retryingId !== null || !needsBackfillRetry(feature)) return;
    if (!validRevision(feature.version) || request.expectedVersion !== feature.version ||
        rejectedRebuilds.has(feature.id+':'+feature.version)) return;
    const job=matchSourceJobs(visibleJobs,{id:feature.datasourceId,environmentId:feature.environmentId},feature.jobId??request.jobId??0).job;
    if(!job || !canUseJob(job,true) || checking.current || checkingJobs)return;
    checking.current=true;
    setRetryingId(feature.id);
    try {
      if(!await recheck(job,feature.datasourceId,true))return;
      const updated = await bdpApi.rebackfillFeature(feature.id, request);
      const result = classifyConfirmationResult(updated);
      if (updated.id !== feature.id || updated.version !== request.expectedVersion + 1) {
        setRejectedRebuilds(prev=>new Set(prev).add(feature.id+':'+feature.version));
        onNotify('error',revisionText('retry'));
        return;
      }
      if (result.kind === 'preview' || result.kind === 'failed') {
        onNotify('error', t('feat.backfillFailed', { code: feature.featureCode }), backfillErrorDetail(updated));
        return;
      }
      setInspectState(prev => prev?.feature.id === updated.id ? { ...prev, feature: updated } : prev);
      if (result.kind === 'backfill_failed') {
        notifyBackfillFailure(updated);
      } else if (needsBackfillRetry(updated)) {
        onNotify('error', t(updated.baselineValid === false ? 'feat.baselineInvalid' : 'feat.baselineMissing'), updated.baselineInvalidReason ?? backfillErrorDetail(updated));
      } else {
        onNotify('success',t('feat.retryBackfillDone',{code:updated.featureCode}),t(lifecycleHint(updated,visibleJobs)));
      }
      await onRefreshFeatures();
    } catch (err) {
      if(err instanceof ApiError && ['FEATURE_VERSION_CONFLICT','FEATURE_VERSION_REQUIRED','FEATURE_NOT_FOUND'].includes(err.code ?? '')){
        setRejectedRebuilds(prev=>new Set(prev).add(feature.id+':'+feature.version));
        onNotify('error',revisionText('retry'));
      }else if(err instanceof ApiError && err.code==='JOB_ACTIVE_ATTEMPT_EXISTS'){
        onNotify('error',t('ux.ajStop'));await readJobs?.();
      }else if (!isAbortError(err)) {
        onNotify('error', t('feat.backfillFailed', { code: feature.featureCode }),
          err instanceof Error ? err.message : String(err));
      }
    } finally {
      checking.current=false;
      setRetryingId(null);
    }
  };

  const backfillActions = { ...jobAccess, retryingId, rejectedRebuilds, refreshFeatures:onRefreshFeatures, onRetry: !act('features:feature:backfill') ? undefined : retryBackfill };

  const featureStatusMeta = (status: number, lifecycleStage?: string | null) => {
    if (lifecycleStage === 'REPLAYING') {
      return {
        text: t('feat.lifecycleReplaying'),
        cls: 'bg-indigo-50 text-indigo-700 border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-300 dark:border-indigo-500/35',
        strip: 'from-indigo-500 via-sky-500 to-cyan-400',
        pulse: true,
      };
    }
    if (lifecycleStage === 'WARMING_UP') {
      return {
        text: t('feat.lifecycleWarmingUp'),
        cls: 'bg-amber-50 text-amber-800 border-amber-300 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/40',
        strip: 'from-amber-400 via-orange-400 to-sky-400',
        pulse: true,
      };
    }
    if (status === 1 && lifecycleStage === 'ONLINE')
      return {
        text: t('feat.statusOnline'),
        cls: 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35',
        strip: 'from-emerald-500 via-teal-400 to-cyan-400',
        pulse: false,
      };
    if (status === 2 || lifecycleStage === 'FAILED')
      return {
        text: t('feat.statusFailed'),
        cls: 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35',
        strip: 'from-rose-500 to-amber-500',
        pulse: false,
      };
    if (status === 3 || lifecycleStage === 'DISABLED')
      return {
        text: t('feat.statusDisabled'),
        cls: 'bg-slate-100 text-slate-600 border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700',
        strip: 'from-slate-400 to-slate-500',
        pulse: false,
      };
    return {
      text: t('feat.statusPending'),
      cls: 'bg-amber-50 text-amber-700 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35',
      strip: 'from-amber-400 to-orange-400',
      pulse: false,
    };
  };

  const verifyStatusMeta = (verifyStatus?: string | null) => {
    if (verifyStatus === 'PASSED') {
      return {
        text: t('feat.verifyPassed'),
        cls: 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/10 dark:text-emerald-300 dark:border-emerald-500/30',
      };
    }
    if (verifyStatus === 'FAILED') {
      return {
        text: t('feat.verifyFailed'),
        cls: 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/10 dark:text-rose-300 dark:border-rose-500/35',
      };
    }
    return {
      text: t('feat.verifyNone'),
      cls: 'bg-slate-100 text-slate-600 border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700',
    };
  };

  const aiReady = Boolean(aiStatus && aiStatus.enabled && aiStatus.reachable && aiStatus.modelAvailable);
  const notice=disclosure[locale];
  const destination=modelDestination(aiStatus);
  const canChat = dialogue && aiReady && !aiStatusLoading && !aiModelSwitching;
  const allowLocal = dialogue && !isViewer;
  // Only route the offline request. The server verifies the entire instruction and every binding.
  const instruction = aiTurns.slice().reverse().find(turn=>turn.status!=='KNOWLEDGE_ANSWER');
  const isBucketReply = /^(?:接受(?:utc分桶)?|同意|accept|iaccept(?:utcbuckets)?|同意します|utcバケットに同意)$/u
    .test(aiInput.normalize('NFKC').toLowerCase().replace(/\s/g,'').replace(/[。!?.]$/,''));
  const timeHint=!!bucketOffer || isBucketReply || /\d\s*(?:[個个]\s*)?(?:分[钟鐘鍾]?|小[时時]|時間|hours?|minutes?)/iu.test(aiInput);
  const usdHint = timeHint || requestsUsdCheck(aiInput,instruction?.providerId==='platform-rule');
  const localUsd = !canChat && allowLocal && usdHint && !aiStatusLoading && !aiModelSwitching;
  const aiSources=kafkaSources.filter(k=>k.status==='ACTIVE'&&k.physicalVerified!==false);
  const aiSource=aiSourcePick!=null ? aiSources.find(k=>k.id===aiSourcePick) : aiSources.length===1?aiSources[0]:undefined;
  const aiSink=aiSinkPick!=null ? verifiedSinks.find(s=>s.id===aiSinkPick) : verifiedSinks.length===1?verifiedSinks[0]:undefined;
  const aiTable=String(aiSink?.tableName||aiSink?.schemaMetadata?.tableName||aiSink?.connectionConfig?.tableName||aiSink?.connectionConfig?.table||'').trim();
  const aiOutput=aiTable?aiSink:undefined;
  const aiStorage=aiOutput?.datasourceType==='DORIS_SINK'?'DORIS':'HBASE';
  const {job: aiCandidate}=matchSourceJobs(visibleJobs,aiSource,aiJobPick);
  const aiJob=canUseJob(aiCandidate)?aiCandidate:undefined;
  useEffect(()=>{
    if(aiJobPick===undefined && aiJob)setAiJobPick(aiJob.id);
  },[aiJobPick,aiJob?.id]);
  // Omitting jobId on an existing session means "reuse the old job" on the server.
  // readJobs temporarily hides the list. Keep the selected identity for comparison
  // only. Eligibility still requires the live job and sameJobAttempt on return.
  const scopeJobId=aiConfirming && jobRead==='loading' ? aiJobPick : aiJob?.id;
  const aiScope=buildConsentScopeFingerprint({
    source: aiSource,
    sink: aiOutput,
    targetTable: aiTable,
    jobId: scopeJobId,
    lookups: hbaseLookups,
  });
  // Same lifetime and environment boundary as the existing feature scratchpad.
  React.useLayoutEffect(()=>{
    if(notes){
      notes.chats=chats;
      if(aiSessionId)notes.lastSession=aiSessionId;
      else if(aiInput)notes.lastSession=undefined;
    }
    if(!aiSessionId && !aiInput && !aiSourcePick && !aiSinkPick && !aiJobPick){chats.delete('');return}
    chats.set(aiSessionId??'',{text:aiInput,source:aiSource?.id??aiSourcePick,sink:aiOutput?.id??aiSinkPick,
      job:aiJob?.id??aiJobPick,scope:aiScopeAtSend,reply});
  },[aiSessionId,aiInput,aiSourcePick,aiSinkPick,aiJobPick,aiScope,aiScopeAtSend,reply,notes,chats]);
  const latestTurn=aiTurns[aiTurns.length-1];
  const statusPending=latestTurn?.validationIssues?.some(issue=>issue==='STATUS_SCOPE_REQUIRED'||/^USD_WITHDRAWAL_(SUCCESS|STATUS)_PENDING:/.test(issue));
  const bindingChanged=aiScopeAtSend!=null && aiScopeAtSend!==aiScope;
  const needsFreshSession=!!aiSessionId && ((conversationJob!=null && !aiJob) || bindingChanged);
  const activeOffer=bucketOffer && bucketOffer.session===aiSessionId && bucketOffer.turn===latestTurn?.turnIndex &&
    bucketOffer.scope===aiScope && !needsFreshSession && catalogReady && dialogue && !aiDraft && !aiError && !reply
    ? bucketOffer : undefined;
  React.useLayoutEffect(()=>{
    if(bucketOffer && (bucketOffer.scope!==aiScope || bucketOffer.session!==aiSessionId ||
      !catalogReady || !dialogue || bindingChanged || aiDraft)) setBucketOffer(undefined);
  },[bucketOffer,aiScope,aiSessionId,catalogReady,dialogue,bindingChanged,aiDraft]);
  const canUndo=!!(undoText && statusPending && !needsFreshSession && aiScopeAtSend===aiScope &&
    !reply && !aiError && catalogReady && dialogue && !aiDraft);
  const resubmitting=canUndo && aiInput.trim()===undoText;
  async function refreshReviewList(){
    if(refreshingList)return;
    setRefreshingList(true);
    try{await onRefreshFeatures()}finally{setRefreshingList(false)}
  }
  const canViewFeatures=!listForbidden && has('features:feature:view');
  const listCheck=React.useMemo(()=>aiDraft?checkVisibleFeatures({
    draft:aiDraft,rows:features,environmentId:listEnvironment,allowed:canViewFeatures,initialized,loadError,
  }):null,[aiDraft,features,listEnvironment,canViewFeatures,initialized,loadError]);
  const manualCheck=React.useMemo(()=>draft?.coreLogicSummary.naming?.alignedFrom ? checkVisibleFeatures({
    draft,rows:features,environmentId:listEnvironment,allowed:canViewFeatures,initialized,loadError,
  }):null,[draft,features,listEnvironment,canViewFeatures,initialized,loadError]);
  // A conflict belongs to the rejected code, not all later revisions of the draft.
  const rejected=(item:FeatureDraftResponse|null|undefined, check:typeof listCheck)=>!!item && !!rejectedDraft &&
    rejectedDraft.id===item.draftId && rejectedDraft.code===item.coreLogicSummary.featureCode &&
    (features===rejectedDraft.rows || !!check?.incomplete);
  const serverConflict=rejected(aiDraft,listCheck);
  const manualServerConflict=rejected(draft,manualCheck);
  useEffect(()=>{
    if(rejectedDraft && !serverConflict && !manualServerConflict)setRejectedDraft(undefined);
  },[rejectedDraft,serverConflict,manualServerConflict]);
  const codeConflict=serverConflict || listCheck?.kind==='code';
  const manualCodeConflict=manualServerConflict || manualCheck?.kind==='code';
  const fxPreview=!!aiDraft?.coreLogicSummary.fxQualifier;
  function invalidateBinding(){
    resetUndo();
    cancelDetail();
    setReviewSend(undefined);
    if (aiTurns.length || aiDraft) setAiScopeAtSend('');
    setFxAccepted(false);
    setLocalCheck(undefined);
    setAiError(null);
  }
  const aiBindings=()=>({
    datasourceId:aiSource?.id, sinkDatasourceId:aiOutput?.id, jobId:aiJob?.id,
    storageType:aiOutput ? aiStorage as 'DORIS'|'HBASE' : undefined, targetTable:aiTable || undefined, locale,
  });
  const requestScope = JSON.stringify([aiInput.trim(),aiScope]);
  const sendScope=JSON.stringify([aiInput,aiScope,aiSessionId,aiTurns.length,needsFreshSession,locale,subTab,
    aiStatus?.environmentId,aiStatus?.optVersion,aiStatus?.providerId,aiStatus?.modelName,destination,canChat,catalogReady]);
  useEffect(()=>{
    if(reviewSend && (reviewSend!==sendScope || invalidatedDims.length>0 || ambiguousFx.ambiguous))setReviewSend(undefined);
    if(modelRequired && modelRequired!==aiInput.trim())setModelRequired(undefined);
  },[reviewSend,sendScope,modelRequired,aiInput,invalidatedDims.length,ambiguousFx.ambiguous]);
  useEffect(()=>{
    if(invalidatedDims.length>0 || ambiguousFx.ambiguous)setFxAccepted(false);
  },[invalidatedDims.length,ambiguousFx.ambiguous,activeKafka?.id,activeKafka?.version,activeSink?.id,activeSink?.version,lookup?.id,lookup?.version]);
  const checked = localCheck===requestScope;
  const exampleRule = localRule(aiInput);
  const originalAmount=originalCurrencyOption(aiTurns);
  const missing = exampleRule && aiSource ? requiredFields(exampleRule,aiSource) : [];
  const edited = hasScriptEdits(aiDraft,aiEditedGroovy,aiEditedPython);
  // A transient change also ends the offer, even if the previous selection returns.
  React.useLayoutEffect(()=>{
    if(bindingChanged || edited || !catalogReady || !dialogue ||
      (aiDraft && (aiDraft.revision!==(liveReview.current?.revisedDay?2:1) || aiDraft.fxReviewRequired || picks[aiDraft.draftId]!=null ||
        aiDraft.draftId!==liveReview.current?.draftId))) resetUndo();
  },[bindingChanged,edited,catalogReady,dialogue,aiDraft,picks]);
  const localResult = !!aiDraft && localId===aiDraft.draftId;
  const outdated = !!aiDraft && (!!reply || !catalogReady || (localResult ? localKey!==requestScope :
    aiDraft.datasourceId!==aiSource?.id || aiDraft.sinkDatasourceId!==aiOutput?.id ||
    aiDraft.coreLogicSummary.targetTable!==aiTable || !!aiInput.trim() || !!aiError || (aiScopeAtSend!=null && aiScopeAtSend!==aiScope)));
  const aiReviewJob = aiDraft && picks[aiDraft.draftId];
  const manualReviewJob = draft && picks[draft.draftId];
  const aiSinkAvailable = availableSink(aiDraft?.sinkDatasourceId);
  const manualSinkAvailable = availableSink(draft?.sinkDatasourceId);
  React.useLayoutEffect(()=>{
    aiReviewEpoch.current++;
    setFxAccepted(false);
  },[subTab,ai,canConfirm,isViewer,isAdmin,aiSessionId,aiDraft,aiScope,aiScopeAtSend,aiInput,reply,
    aiEditedGroovy,aiEditedPython,aiDryRunBackfill,aiValidation,aiError,aiSending,catalogReady,
    outdated,refreshingList,codeConflict,listCheck?.kind,listCheck?.incomplete,aiSinkAvailable,
    aiJobPick,aiReviewJob,rejectedReviews]);
  React.useLayoutEffect(()=>{aiReviewEpoch.current++;},[fxAccepted]);
  React.useLayoutEffect(()=>{
    manualReviewEpoch.current++;
  },[subTab,reviewing,canConfirm,isViewer,isAdmin,draft,requestKey,staleDraft,generating,selectedJobId,
    editedGroovy,editedPython,dryRunBackfill,validation,manualSinkAvailable,manualReviewJob,rejectedReviews]);

  const pending = checkingReply || aiSending || aiConfirming || aiValidating || aiHistoryLoading;
  const openBindings=()=>{
    setAiOptionsOpen(true);
    setAiDetailsOpen(false);
    requestAnimationFrame(()=>document.getElementById(!aiSource&&aiSources.length?'ai-source':!aiOutput&&verifiedSinks.length?'ai-output':'ai-setup-title')?.focus());
  };
  const openReview=()=>{
    const review=document.getElementById('ai-review');
    review?.focus({preventScroll:true});
    review?.scrollIntoView({block:'start'});
  };
  // A frame callback can run before React commits the new panel, especially when scripts are large.
  React.useLayoutEffect(()=>{
    if (!revealDraft.current) return;
    if (subTab==='ai' && aiDraft===revealDraft.current) openReview();
    revealDraft.current=null;
  },[aiDraft,subTab]);
  const backToChat=()=>{
    const node=aiEditor.current??transcript.current;
    node?.focus({preventScroll:true});
    node?.closest('.ai-session')?.scrollIntoView({block:'nearest'});
  };
  const inspectScripts=()=>{
    const tab=reviewTab.current;
    tab?.focus({preventScroll:true});
    tab?.closest('.review-scripts')?.scrollIntoView({block:'start'});
  };
  const daysToReview=aiDraft&&!outdated ? withdrawalDays(aiDraft,aiEditedGroovy,aiEditedPython) : null;
  const directFx=fxPreview && aiDraft?.coreLogicSummary.providerId==='platform-rule';

  function reviewLocal(){
    if (reply || !catalogReady || !allowLocal || pending || !aiInput.trim())return;
    if (!aiSource || !aiOutput){openBindings();return}
    setLocalCheck(requestScope);
    setAiError(null);
    setAiOptionsOpen(false);setAiExamplesOpen(false);setAiDetailsOpen(false);
    requestAnimationFrame(()=>document.getElementById('rule-check')?.focus());
  }
  async function compileRule(){
    if (!catalogReady || !allowLocal || pending || !checked || !exampleRule || !aiSource || !aiOutput ||
        missing.length || edited || (localResult && !outdated) || sendingRef.current)return;
    sendingRef.current=true;
    setAiSending(true);
    setAiError(null);
    try {
      const result=await bdpApi.createDraft({
        prompt:aiInput.trim(), datasourceId:aiSource.id, sinkDatasourceId:aiOutput.id,
        storageType:aiStorage, targetTable:aiTable, jobId:aiJob?.id,
        dimensions:['user_id'], lookupDatasourceIds:[], amountField:'amount', metricType:exampleRule.metric,
        windowType:'ROLLING', windowSizeSeconds:exampleRule.days*86400, filterTypeValue:exampleRule.filter||undefined,
      });
      if(!attached.current)return;
      if(result.datasourceId!==aiSource.id || result.sinkDatasourceId!==aiOutput.id ||
          result.coreLogicSummary.targetTable!==aiTable || !matchesRule(exampleRule,result.coreLogicSummary)){
        setAiError({message:t('ux.aiScopeError')});
        return;
      }
      setLocalId(result.draftId);
      setLocalKey(requestScope);
      revealDraft.current=result;
      applyAiDraftState(result);
      setLocalCheck(undefined);
    }catch(err){
      if(!isAbortError(err))setAiError({code:err instanceof ApiError?err.code:undefined,message:t('feat.toastDraftFail')});
    }finally{
      sendingRef.current=false;
      setInFlight(undefined);
      setAiSending(false);
    }
  }
  function submitMessage(){
    if(composing.current)return;
    if((reply&&(!reply.checked||(!canChat&&!localUsd)))||!aiInput.trim()||pending || edited||(!catalogReady&&aiInput.trim()!==t('ai.quickKbList')))return;
    if(canChat || localUsd)void handleSendAiTurn();
    else reviewLocal();
  }
  useEffect(()=>{
    if(subTab!=='ai')return;
    const list=transcript.current;
    if(!list)return;
    const latest=aiExamplesOpen ? null : list.querySelector<HTMLElement>('[data-ai-latest]');
    list.scrollTop=latest ? Math.max(0,latest.offsetTop-8) : 0;
    if(aiOptionsOpen && list.clientHeight<200){
      const field=list.querySelector('select');
      if(field)list.scrollTop=Math.max(0,field.offsetTop+field.offsetHeight-list.clientHeight+4);
    }
    if (latest && (aiError||reply) && window.innerHeight<=650) {
      list.closest('.ai-session')?.scrollIntoView({block:'center'});
    }
  },[subTab,aiTurns,aiError,reply,aiOptionsOpen,aiDetailsOpen,checked,aiExamplesOpen,inFlight]);
  useEffect(()=>{
    if(subTab!=='ai')return;
    const viewport=window.visualViewport;
    const session=transcript.current?.closest?.<HTMLElement>('.ai-session');
    if(!session)return;
    // Overlay keyboards can resize only the visual viewport. On resize-layout
    // keyboards the app scroll container already excludes the bottom navigation.
    const adjust=()=>{
      const editor=aiEditor.current;
      if(viewport && viewport.scale===1 && viewport.height<window.innerHeight-80 && window.innerWidth<768){
        const available=viewport.height+viewport.offsetTop-session.getBoundingClientRect().top;
        session.style.height=Math.max(220,available-8)+'px';
      }else if(window.innerWidth<768 && window.innerHeight<360){
        // Keep the history and new-chat buttons below the sticky header.
        session.style.height='max(220px, calc(100dvh - 120px - env(safe-area-inset-bottom)))';
      }else session.style.removeProperty('height');
      if(editor && window.innerWidth<768 && (document.activeElement===editor ||
          (!aiHistoryOpen && window.innerHeight<430 && editor.value)))
        editor.parentElement?.scrollIntoView({block:'nearest'});
    };
    const focus=(e:FocusEvent)=>{if(e.target===aiEditor.current)adjust()};
    session.addEventListener('focusin',focus);
    viewport?.addEventListener('resize',adjust);
    adjust();
    return ()=>{
      session.removeEventListener('focusin',focus);
      viewport?.removeEventListener('resize',adjust);
      session.style.removeProperty('height');
    };
  },[subTab,aiHistoryOpen]);

  const manualLabel = t(isViewer?'ux.templateExamples':'ai.switchManualBtn');
  const violations: ScriptViolation[] = validation?.violations || [];
  const aiViolations: ScriptViolation[] = aiValidation?.violations || [];
  const inputClass =
    'min-h-[42px] w-full px-3 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/35 focus:border-sky-500';

  const startJob=activeKafka && activeSink && jobRead==='ready' && !targetJob ? prepareJob?.(activeKafka,activeSink) : undefined;
  const jobSelector=<FeatureJob {...jobAccess} mode="draft" source={activeKafka} sinkId={activeSink?.id}
    selected={selectedJobId??candidate?.id} change={setSelectedJobId} disabled={isViewer||checkingJobs||generating||aiSending}/>;

  const renderDraftReviewPanel = (opts: {
    activeDraft: FeatureDraftResponse;
    activeCodeTab: 'groovy' | 'python';
    setActiveCodeTab: (tab: 'groovy' | 'python') => void;
    groovyVal: string;
    pythonVal: string;
    onGroovyChange: (v: string) => void;
    onPythonChange: (v: string) => void;
    activeValidation: ScriptValidationResult | null;
    activeViolations: ScriptViolation[];
    isValidating: boolean;
    onValidate: (alignAggregation?:string) => void;
    isConfirming: boolean;
    onConfirm: () => void;
    dryRun: boolean;
    setDryRun: (v: boolean) => void;

    withdrawalWindow?:number|null;
    confirmTestId: string;
    validateTestId?: string;
    disabled?: boolean;
  }) => {
    const sum = opts.activeDraft.coreLogicSummary;
    const boundJob = draftJob(opts.activeDraft);
    const directRule = sum.providerId === 'platform-rule';
    const isAiCompiled = sum.generationMode === 'AI_STRUCTURED_COMPILER';
    const impact = fxReviewImpact(opts.activeDraft, opts.groovyVal, opts.pythonVal);
    const archived = archivedDrafts.has(opts.activeDraft.draftId);
    const conflict = reviewBlocked(opts.activeDraft);
    const check = opts.activeDraft.aggregationReview;
    const aiReview = opts.confirmTestId==='ai-confirm-btn';
    const identityCheck = aiReview ? listCheck : manualCheck;
    const duplicate = aiReview ? codeConflict : manualCodeConflict;
    const retained = !sum.naming?.nameTemplate || !sum.naming.automaticCode;
    const pendingEdits = hasScriptEdits(opts.activeDraft, opts.groovyVal, opts.pythonVal);
    const inconsistent = !!check?.conflict && !pendingEdits;
    const blocked = impact === 'blocked' || conflict;
    const isCount = sum.metricType === 'COUNT';
    const hasLookup = !!opts.activeDraft.lookupDatasourceIds?.length;
    const business = sum.filterBizType?.trim().toUpperCase();
    const editRate = () => {
      if (isAiCompiled) {
        setSubTab('studio');
        returnToInputs();
        return;
      }
      if (blocked) setRate(undefined);
      setReviewing(false);
      requestAnimationFrame(() => {
        const field = document.getElementById('fx-qualifier') ?? document.getElementById('rule-prompt');
        field?.focus({preventScroll:true});
        field?.scrollIntoView({block:'center'});
      });
    };
    const flowNodes = [
      [t('feat.reviewStep1'), [sum.sourceDatasourceCode,sum.sourceTable].filter(Boolean).join(' · '),(sum.filterConditions ?? []).join(' && ')],
      [t('feat.reviewStep2'), (sum.hbaseLookups ?? []).join(', ')||t('feat.reviewNoLookup'),
        sum.fxQualifier ? t('ux.rateField') + ' · ' + sum.fxQualifier : ''],
      [t('feat.reviewStep3'), (sum.dimensions ?? []).join(' + ')+' · '+sum.accumulatorType,impact ? '' : sum.formulaDescription],
      [t('feat.reviewStep4'), sum.targetStorage+' → '+sum.targetTable,sum.cutoffStrategy],
    ];

    const flow=(
      <dl className="review-flow" aria-label={t('feat.flowTitle')}>
        {flowNodes.map(([title,value,detail])=><div key={title}>
          <dt>{title}</dt><dd>{value}</dd><dd>{detail}</dd>
        </div>)}
      </dl>
    );
    return (
      <div className="space-y-4">
        <div className="review-summary">
          <div className="space-y-3">
            {opts.withdrawalWindow ?
              <AiWithdrawalReview key={opts.activeDraft.draftId+':'+opts.activeDraft.revision}
                draft={opts.activeDraft} days={opts.withdrawalWindow} onBack={backToChat} onScripts={inspectScripts}>
                {flow}
              </AiWithdrawalReview> : <>
            <div className="flex flex-wrap items-start justify-between gap-2">
              <div className="min-w-0">
                <div className="flex items-center gap-2 flex-wrap">
                <span className="bd-muted">
                    {t('feat.reviewDraftBadge', { rev: opts.activeDraft.revision })}
                  </span>
                  {isAiCompiled && (
                    <span className="inline-flex items-center gap-1 px-2.5 py-0.5 rounded-full text-xs font-semibold bg-sky-50 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35">
                      <Sparkles className="w-3 h-3" />
                      {t(directRule?'ux.usdRule':'ai.traceCompilerBadge')}
                    </span>
                  )}
                  <span className="text-xs font-mono text-slate-500 dark:text-slate-400 break-all">{sum.featureCode}</span>
                </div>
                <h2 className="text-base font-bold text-slate-900 dark:text-white mt-1.5 break-words">
                  {t('feat.reviewHeading')} — {sum.featureName}
                </h2>
                {sum.naming?.alignedFrom && <div role="status" data-testid="aligned-naming" className="mt-1 text-sm">
                  <span>{sum.naming.alignedFrom} → {sum.metricType}</span>
                  {retained && <p className="font-semibold" data-testid="retained-naming">{revisionText('retained')}</p>}
                  <p className="bd-muted">{revisionText('codeRetained')}</p>
                </div>}
              </div>

            </div>

            {impact && <section className="fx-impact" data-testid="fx-impact">
              {impact === 'blocked' ? <p role="alert" tabIndex={-1} id={'fx-blocked-'+opts.activeDraft.draftId}>{t('ux.fxBlocked')}</p> :
                <>
                  {impact === 'edited' || impact === 'unverified' ?
                    <p>{t(isCount ? 'ux.countOld' : impact === 'edited' ? 'ux.fxCustom' : 'ux.fxUnverified')}</p> : <>
                      {impact === 'count' ? <>
                        <h3><strong>{t('ux.countTitle')}</strong>
                          {business && <> · {business === 'WITHDRAW' ? t('ux.countWithdraw') :
                            business === 'DEPOSIT' ? t('ux.countDeposit') : 'biz_type'} ({business})</>}
                          {' · '}<span>{sum.amountField} &gt; 0</span>
                        </h3>
                        <p>{t('ux.countPositive')}</p>
                      </> : <>
                        <h3>{t('ux.fxReviewTitle')} · {sum.amountField} × <strong>{sum.fxTable}.{sum.fxQualifier}</strong></h3>
                        <p>{t('ux.fxConversion')}</p>
                        <p className="fx-warning">{t(impact === 'sum' ? 'ux.fxZeroSum' : 'ux.fxZeroMetric')}</p>
                      </>}
                      {sum.dimensions.includes('currency') ? <p>{t('ux.fxExcluded')}</p> :
                        impact !== 'count' && <p>{t('ux.fxNoCurrency')}</p>}
                      {hasLookup && <p className="fx-review-conflict">
                        {impact === 'count' ? <><strong>{sum.fxTable}.{sum.fxQualifier}</strong> · {t('ux.countLookup')}</> :
                          t('ux.fxConflictRule')}
                      </p>}
                    </>}
                </>}
              {sum.formulaDescription && <details>
                <summary>{t('ux.fxFormula')}</summary>
                <code>{sum.formulaDescription}</code>
              </details>}
              {!isViewer && !conflict && (blocked || hasLookup) && (!isAiCompiled || blocked) &&
                <button type="button" className="bd-btn" data-testid="fx-return"
                  disabled={opts.isValidating || opts.isConfirming} onClick={editRate}>
                  {t(isAiCompiled ? 'ux.fxManual' : 'ux.fxReturn')}
                </button>}
            </section>}
            </>}

            {opts.confirmTestId==='ai-confirm-btn' && !opts.disabled && !archived && !blocked &&
              opts.activeValidation?.valid && <AiWindowExample
                key={'window:'+opts.activeDraft.draftId+':'+opts.activeDraft.revision}
                draft={opts.activeDraft} groovy={opts.groovyVal} python={opts.pythonVal}/>}
            {identityCheck &&
              <AiFeatureCheck key={'check:'+revisionKey(opts.activeDraft)} check={identityCheck} draft={opts.activeDraft}
                blockedMessage={aiReview?undefined:revisionText('manualBlocked')}
                reported={aiReview?serverConflict:manualServerConflict} busy={refreshingList} refresh={refreshReviewList}/>}
            <FeatureJob {...jobAccess} mode="review" source={reviewSource(opts.activeDraft)}
              sinkId={opts.activeDraft.sinkDatasourceId} bound={opts.activeDraft.jobId} selected={picks[opts.activeDraft.draftId]}
              change={id=>setPicks(prev=>({...prev,[opts.activeDraft.draftId]:id}))}
              lifetime={sum.requiresOfflineBackfill ?? sum.windowType==='LIFETIME'} preview={opts.dryRun} disabled={isViewer || checkingJobs || opts.isConfirming}/>
            {jobsPage && !canUseJob(boundJob) && <a className="ops-link" href="/jobs" target="_blank" rel="noopener noreferrer">{t('ux.ajCheckTab')} ↗</a>}
            <p className="bd-muted">{t('ux.sinkCheck')} · {t(assetProbeKey(sinkHealth(opts.activeDraft.sinkDatasourceId)))}</p>
            {!opts.dryRun && !availableSink(opts.activeDraft.sinkDatasourceId) &&
              <p role="alert">{t(sinkHealth(opts.activeDraft.sinkDatasourceId)==='DOWN'?'ux.ajHealth':'feat.formNoVerifiedSinks')}</p>}
            {/* Model & Skill Traceability Strip */}
            {isAiCompiled && !directRule && (
              <div
                data-testid="ai-draft-traceability"
                className="rounded-xl bg-sky-50/80 dark:bg-sky-500/10 border border-sky-200/80 dark:border-sky-500/30 px-3.5 py-2.5 flex flex-wrap items-center gap-x-4 gap-y-1.5 text-xs text-slate-700 dark:text-slate-300"
              >
                <span>
                  {t('ai.modelLabel')}:{' '}
                  <span className="font-mono font-semibold text-sky-700 dark:text-cyan-300">{sum.modelName || '-'}</span>
                </span>
                <span>
                  {t('ai.skillLabel')}:{' '}
                  <span className="font-mono font-semibold text-emerald-700 dark:text-emerald-300">
                    {sum.skillVersion || '-'}
                  </span>
                </span>
                <span>
                  {t('ai.traceWindowLabel')}:{' '}
                  <span className="font-mono font-semibold text-slate-900 dark:text-white">{sum.windowDescription}</span>
                </span>
              </div>
            )}

            {!opts.withdrawalWindow && flow}
          </div>
        </div>

        {/* Code Review & AST Validation */}
        <div className="review-scripts space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                ref={opts.withdrawalWindow && opts.activeCodeTab==='groovy' ? reviewTab : undefined}
                aria-pressed={opts.withdrawalWindow ? opts.activeCodeTab==='groovy' : undefined}
                onClick={() => opts.setActiveCodeTab('groovy')}
                className={`min-h-[40px] px-3.5 rounded-xl text-sm font-medium border transition ${
                  opts.activeCodeTab === 'groovy'
                    ? 'bg-sky-50 text-sky-700 border-sky-300 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-sky-500/40'
                    : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-800'
                }`}
              >
                {t('feat.codeGroovyTab')}
              </button>
              <button
                type="button"
                ref={opts.withdrawalWindow && opts.activeCodeTab==='python' ? reviewTab : undefined}
                aria-pressed={opts.withdrawalWindow ? opts.activeCodeTab==='python' : undefined}
                onClick={() => opts.setActiveCodeTab('python')}
                className={`min-h-[40px] px-3.5 rounded-xl text-sm font-medium border transition ${
                  opts.activeCodeTab === 'python'
                    ? 'bg-sky-50 text-sky-700 border-sky-300 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-sky-500/40'
                    : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-800'
                }`}
              >
                {t('feat.codePythonTab')}
              </button>
            </div>

            <button
              type="button"
              onClick={()=>opts.onValidate()}
              disabled={isViewer || blocked || opts.disabled || opts.isValidating || opts.isConfirming}
              data-testid={opts.validateTestId}
              className="min-h-[40px] px-3.5 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-sm font-semibold inline-flex items-center gap-1.5 transition disabled:opacity-50"
            >
              <ShieldCheck className="w-4 h-4" />
              <span>{opts.isValidating ? t('feat.validatingBtn') : revisionText('validate')}</span>
            </button>
          </div>

          {/* Custom Python ADMIN Gate Banner */}
          {opts.activeCodeTab === 'python' && !isAdmin && (
            <div
              data-testid="python-admin-gate-banner"
              className="rounded-xl bg-amber-50 dark:bg-amber-500/10 border border-amber-200 dark:border-amber-500/35 px-3.5 py-2.5 flex items-start gap-2.5 text-xs text-amber-900 dark:text-amber-200"
            >
              <Lock className="w-4 h-4 text-amber-600 dark:text-amber-400 shrink-0 mt-0.5" />
              <div className="space-y-0.5">
                <div className="font-semibold">{t('rbac.pythonAdminGateTitle')}</div>
                <div className="opacity-90 leading-snug">{t('rbac.pythonAdminGateDesc')}</div>
              </div>
            </div>
          )}

          {opts.activeValidation && (!opts.activeValidation.valid || !inconsistent) && (
            <div
              className={`rounded-xl px-4 py-3 border text-sm ${
                opts.activeValidation.valid
                  ? 'bg-emerald-50 border-emerald-200 text-emerald-900 dark:bg-emerald-500/10 dark:border-emerald-500/35 dark:text-emerald-200'
                  : 'bg-rose-50 border-rose-200 text-rose-900 dark:bg-rose-500/10 dark:border-rose-500/40 dark:text-rose-200'
              }`}
            >
              <div className="flex items-center gap-2 font-semibold">
                {opts.activeValidation.valid ? (
                  <CheckCircle2 className="w-4 h-4 text-emerald-600 dark:text-emerald-400 shrink-0" />
                ) : (
                  <AlertTriangle className="w-4 h-4 text-rose-600 dark:text-rose-400 shrink-0" />
                )}
                <span>
                  {opts.activeValidation.valid
                    ? t('feat.validationPass')
                    : t('feat.validationFail', { count: opts.activeViolations.length })}
                </span>
              </div>
              {!opts.activeValidation.valid && opts.activeViolations.length > 0 && (
                <ul className="mt-2 space-y-1 font-mono text-xs">
                  {opts.activeViolations.map((v, i) => (
                    <li key={i} className="break-words">
                      • [{v.language} L{v.lineNumber}] {v.ruleCode}: {v.message}
                    </li>
                  ))}
                </ul>
              )}
            </div>
          )}

          <CodeViewer
            code={opts.activeCodeTab === 'groovy' ? opts.groovyVal : opts.pythonVal}
            language={opts.activeCodeTab}
            editable={!archived && !isViewer && !opts.isConfirming && !opts.isValidating && (opts.activeCodeTab === 'groovy' || isAdmin)}
            onChange={(val) =>
              opts.activeCodeTab === 'groovy' ? opts.onGroovyChange(val) : opts.onPythonChange(val)
            }
            violations={opts.activeViolations}
          />

          {check?.conflict && <section role="alert" data-testid="aggregate-conflict" className="bd-error break-words">
            <strong>{revisionText('aggregateConflict')} · r{opts.activeDraft.revision}</strong>
            <dl className="mt-1 flex flex-wrap gap-x-5 gap-y-1">
              {([['declared',check.declared],['live',check.realtime],['batch',check.offline]] as const).map(([key,value])=>
                <div key={key}><dt>{revisionText(key)}</dt><dd><strong>{value ?? revisionText('unknownMetric')}</strong></dd></div>)}
            </dl>
            <p>{revisionText('fixMetric')}</p>
            {check.canAlign && check.realtime && !pendingEdits && isAdmin && !blocked && !isViewer && <>
              {check.suggestedName && check.suggestedCode && <div data-testid="proposed-naming" className="mt-2 [overflow-wrap:anywhere]">
                <p>{revisionText('proposed')}</p>
                <p className="font-semibold">{check.suggestedName}</p>
                <p>{check.suggestedCode}</p>
              </div>}
              {retained && <p>{revisionText('retained')}</p>}
              <p>{revisionText('codeRetained')}</p>
              <button type="button" data-testid="align-aggregation" className="bd-btn mt-2 !h-auto !whitespace-normal"
                disabled={isViewer || opts.disabled || opts.isValidating || opts.isConfirming}
                onClick={()=>opts.onValidate(check.realtime ?? undefined)}>
                {revisionText('alignMetric')} · {check.realtime}
              </button>
            </>}
          </section>}
          {archived && <p role="alert" data-testid="draft-archived" className="bd-error">{revisionText('archived')}</p>}
          {conflict && !archived && <DraftConflict key={revisionKey(opts.activeDraft)} draft={opts.activeDraft}
            groovy={opts.groovyVal} python={opts.pythonVal} adopt={latest=>{
            const ai = opts.confirmTestId==='ai-confirm-btn';
            if (!stillReviewing(opts.activeDraft,ai)) return;
            if (ai) {
              applyAiDraftState(latest);
              setAiDryRunBackfill(true);
            } else {
              setDraft(latest);
              setEditedGroovy(latest.groovyScript);
              setEditedPython(latest.pythonScript);
              setValidation(latest.validationResult);
              setDryRunBackfill(true);
            }
            requestAnimationFrame(()=>document.getElementById(ai?'ai-review':'manual-review')?.scrollIntoView({block:'start'}));
          }}/>}
          {!refreshingList && duplicate && <AiConflictLink/>}
          {interrupted===revisionKey(opts.activeDraft) && <p role="alert" data-testid="review-interrupted"
            className="text-sm text-amber-800 dark:text-amber-300">{revisionText('interrupted')}</p>}
          {!inconsistent && opts.confirmTestId==='ai-confirm-btn' && fxPreview && !opts.dryRun && canConfirm &&
            <label className="ai-fx-consent" data-testid="ai-fx-consent">
              <input type="checkbox" checked={fxAccepted} disabled={blocked||opts.disabled||opts.isConfirming}
                onChange={e=>setFxAccepted(e.target.checked)}/>
              <span>{t(edited?'ux.fxEditedAccept':'ux.fxAccept')}</span>
            </label>}
          <div className="pt-3 border-t border-slate-200/80 dark:border-slate-800 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
            <label className="inline-flex items-center gap-2.5 text-[13px] text-slate-600 dark:text-slate-300 cursor-pointer">
              <input
                type="checkbox"
                disabled={isViewer || blocked || opts.isConfirming}
                checked={opts.dryRun}
                onChange={(e) => opts.setDryRun(e.target.checked)}
                className="w-4 h-4 rounded border-slate-300 dark:border-slate-600 accent-sky-500"
              />
              <span>{t('feat.dryRunLabel')}</span>
            </label>
            <button
              type="button"
              disabled={
                inconsistent || isViewer || !act('features:feature:confirm') ||
                (!opts.dryRun && (!canUseJob(boundJob) || checkingJobs || !availableSink(opts.activeDraft.sinkDatasourceId))) ||
                (!!identityCheck && (refreshingList || duplicate)) ||
                (opts.confirmTestId==='ai-confirm-btn' && fxPreview && !opts.dryRun && !fxAccepted) ||
                blocked || opts.disabled || opts.isValidating ||
                opts.isConfirming ||
                (opts.activeValidation !== null && !opts.activeValidation.valid)
              }
              onClick={opts.onConfirm}
              data-testid={opts.confirmTestId}
              className={inconsistent?'bd-btn !h-auto !whitespace-normal opacity-70':'bd-btn primary'}
            >
              {!inconsistent && <Rocket className="w-4 h-4" />}
              <span>{inconsistent ? revisionText('fixBeforeConfirm') : opts.isConfirming ? t('feat.confirmingBtn') :
                hasScriptEdits(opts.activeDraft,opts.groovyVal,opts.pythonVal) ? revisionText('save') : opts.dryRun ? t('ux.onlyPreview') : t((sum.requiresOfflineBackfill ?? sum.windowType==='LIFETIME')?'ux.ajConfirmBase':'ux.ajConfirm')}</span>
            </button>
          </div>
        </div>
      </div>
    );
  };

  const shortTabs = {
    'zh-TW': { registry: '清單', knowledge: '知識庫', manual: '手動模板', examples: '模板範例', history: 'AI 紀錄' },
    'zh-CN': { registry: '清单', knowledge: '知识库', manual: '手动模板', examples: '模板示例', history: 'AI 记录' },
    ja: { registry: '一覧', knowledge: 'ナレッジ', manual: '手動テンプレ', examples: 'テンプレ例', history: 'AI 履歴' },
    en: { registry: 'List', knowledge: 'Knowledge', manual: 'Manual rules', examples: 'Examples', history: 'AI history' },
  }[locale];
  const compactLabel = {
    registry: `${shortTabs.registry} (${features.length})`,
    ai: dialogue ? t('ux.aiChat') : shortTabs.history,
    knowledge: shortTabs.knowledge,
    studio: isViewer ? shortTabs.examples : shortTabs.manual,
  };

  return (
    <div className={'feature-studio '+(subTab==='ai'?'is-dialogue':'space-y-4 sm:space-y-5')}>
      <ConfirmDialog open={replaceCode} title={t('ux.overwriteScripts')} description={t('ux.overwriteScriptsHint')}
        destructive={false} cancelLabel={t('common.cancel')} confirmLabel={t('feat.generateBtn')}
        onCancel={()=>{setReplaceCode(false);setReviewing(true)}} onConfirm={()=>{setReplaceCode(false);void handleGenerateDraft()}}/>
      <ConfirmDialog open={undoOpen&&canUndo} destructive={false} title={t(restateDays?'ux.aiRebuild':'ux.aiStatusUndo')}
        description={<>
          {restateDays?t('ux.aiRebuildNotice').replace('{prior}',String(restateDays-1)):t('ux.aiStatusNotice')}
          <strong className="block my-2 whitespace-pre-wrap" data-testid="ai-undo-original">{undoText}</strong>
          {aiInput!==''&&aiInput!==undoText&&<strong data-testid="ai-status-overwrite">{t('ux.aiStatusOverwrite')}</strong>}
        </>}
        confirmLabel={t(restateDays?'ux.aiRebuildFill':'ux.aiStatusFill')} cancelLabel={t('common.cancel')} closeLabel={t('common.close')}
        confirmDisabled={!canUndo||pending||edited} onCancel={()=>setUndoOpen(false)}
        onConfirm={()=>{
          setUndoOpen(false);
          if(!canUndo||!undoText||pending||edited)return;
          setAiInput(undoText);
          setLocalCheck(undefined);
          setFxAccepted(false);
          requestAnimationFrame(()=>aiEditor.current?.focus());
        }}/>
      <ConfirmDialog open={!!chatReplacement} title={t('ux.replaceMessage')} description={chatReplacement??''}
        destructive={false} cancelLabel={t('common.cancel')} confirmLabel={t('common.confirm')}
        onCancel={()=>setChatReplacement(undefined)} onConfirm={()=>{if(chatReplacement){setAiInput(chatReplacement);setSubTab('ai');}setChatReplacement(undefined);}}/>
      <ConfirmDialog open={!!replacePreset} title={t('ux.replaceRule')} description={replacePreset?t(replacePreset.titleKey):''}
        confirmLabel={t('common.confirm')} cancelLabel={t('common.cancel')} destructive={false} onCancel={()=>setReplacePreset(undefined)}
        onConfirm={()=>{if(replacePreset)applyPreset(replacePreset);setReplacePreset(undefined);
          requestAnimationFrame(()=>document.getElementById('rule-prompt')?.focus());}}/>
      <div className="module-heading">
        <div className="module-tabs">
          {(
            [
              { id: 'registry', icon: Layers, label: t('feat.tabRegistry', { count: features.length }), testId: 'features-tab-registry' },
              { id: 'ai', icon: Sparkles, label: t(dialogue?'ux.aiChat':'ux.aiRecords'), testId: 'features-tab-ai' },
              { id: 'knowledge', icon: BookOpen, label: t('feat.tabKnowledge'), testId: 'features-tab-knowledge' },
              { id: 'studio', icon: SlidersHorizontal, label: t(isViewer?'ux.templateExamples':'feat.tabStudio'), testId: 'features-tab-studio' },
            ] as const
          ).filter(tab => tab.id === 'ai' ? ai : tab.id === 'knowledge' ? knowledge : true).map((tab) => {
            const Icon = tab.icon;
            const active = subTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                onClick={event=>{setSubTab(tab.id);event?.currentTarget?.scrollIntoView?.({inline:'nearest',block:'nearest'})}}
                  data-testid={tab.testId} aria-pressed={active}
                className={`min-h-[38px] inline-flex items-center gap-1.5 px-3 rounded-xl text-xs sm:text-sm font-medium whitespace-nowrap transition shrink-0 ${
                  active
                    ? 'bg-gradient-to-r from-sky-500 to-indigo-500 text-white shadow-sm'
                    : 'text-slate-600 hover:text-slate-900 dark:text-slate-400 dark:hover:text-slate-100'
                }`}
              >

                <span className="feature-tab-full">{tab.label}</span>
                <span className="feature-tab-short hidden" title={tab.label}>{compactLabel[tab.id]}</span>
              </button>
            );
          })}
        </div>
      </div>

      {!isViewer && interruptedText !== undefined && clearInterrupted && (subTab==='registry'||subTab==='studio') &&
        <ManualRecovery text={interruptedText} disabled={generating||confirming||validating}
          onDiscard={()=>{
            clearInterrupted();
            requestAnimationFrame(()=>document.querySelector<HTMLButtonElement>('.feature-studio .module-tabs [aria-pressed="true"]')?.focus());
          }}
          onRestore={()=>{
            editPrompt(interruptedText);
            clearInterrupted();
            setSubTab('studio');
            returnToInputs();
          }}/>}

      {/* ==================== SUB-TAB 1: FEATURE REGISTRY ==================== */}
      {subTab === 'registry' && (
        <div className="space-y-3.5">
          <div className="flex items-center justify-end">
            <button
              type="button"
              onClick={onRefreshFeatures}
              className="min-h-[38px] px-3 rounded-xl text-xs sm:text-[13px] font-medium text-sky-600 dark:text-cyan-300 hover:bg-sky-50 dark:hover:bg-slate-800 inline-flex items-center gap-1.5 transition"
            >
              <RefreshCw className="w-3.5 h-3.5" />
              <span>{t('common.refresh')}</span>
            </button>
          </div>

          {loadError && (
            <div
              role="alert"
              className="rounded-2xl border border-amber-300/70 bg-amber-50 text-amber-900 dark:border-amber-500/30 dark:bg-amber-500/10 dark:text-amber-200 p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3"
            >
              <div className="flex items-start gap-3 min-w-0">
                <AlertTriangle className="w-5 h-5 shrink-0 mt-0.5 text-amber-600 dark:text-amber-400" />
                <div className="min-w-0">
                  <div className="text-sm font-semibold">{t('common.loadFailed')}</div>
                  <p className="text-xs opacity-90 mt-0.5">{t('common.loadFailedHint')}</p>
                  <div className="font-mono text-xs opacity-75 mt-1 break-all">{loadError}</div>
                </div>
              </div>
              <button
                type="button"
                onClick={onRefreshFeatures}
                className="min-h-[38px] px-3.5 rounded-xl bg-amber-500 hover:bg-amber-400 text-white text-xs font-semibold shrink-0 transition"
              >
                {t('common.retry')}
              </button>
            </div>
          )}

          {!initialized ? (
            <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
              {[0, 1, 2].map((idx) => (
                <div key={idx} className="surface-card rounded-2xl p-5 animate-pulse space-y-3">
                  <div className="h-4 w-2/5 rounded bg-slate-200 dark:bg-slate-800" />
                  <div className="h-3 w-4/5 rounded bg-slate-200 dark:bg-slate-800" />
                  <div className="h-3 w-1/2 rounded bg-slate-200 dark:bg-slate-800" />
                </div>
              ))}
            </div>
          ) : features.length === 0 ? (
            <section className="feature-intro" data-testid="feature-empty">
              <h2>{t('feat.emptyTitle')}</h2>
              <p>{t(isViewer?'ux.readFeatures':canConfirm?'ux.startRule':'ux.draftOnly')}</p>
              <div>
                <button className="bd-btn primary" type="button" data-testid="feature-start"
                  onClick={()=>setSubTab('studio')}>{t(isViewer?'ux.templateExamples':'feat.createFromTemplate')}</button>
                {knowledge&&<button type="button" className="bd-btn" onClick={()=>setSubTab('knowledge')}>{t('feat.tabKnowledge')}</button>}
              </div>
            </section>
          ) : (
            <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
              {features.map((f) => {
                const statusBadge = hasFeatureFailure(f) ? featureStatusMeta(2) : featureStatusMeta(f.status, f.errorMessage==='REDEPLOY_REQUIRED'?null:f.lifecycleStage);
                const verifyBadge = verifyStatusMeta(f.latestVerifyStatus);
                return (
                  <div
                    key={f.id}
                    data-testid={`feature-card-${f.id}`}
                    className="surface-card surface-interactive rounded-2xl overflow-hidden flex flex-col justify-between"
                  >
                    <div className={`h-1 bg-gradient-to-r ${statusBadge.strip}`} />
                    <div className="p-4 sm:p-5 flex-1 flex flex-col justify-between gap-4">
                      <div className="space-y-2.5">
                        <div className="flex items-center justify-between gap-2 flex-wrap">
                          <div className="flex items-center gap-2 flex-wrap">
                            <span
                              className={`inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-semibold border ${statusBadge.cls}`}
                            >
                              <span
                                className={`w-1.5 h-1.5 rounded-full bg-current ${statusBadge.pulse ? 'animate-pulse' : ''}`}
                              />
                              {statusBadge.text}
                            </span>
                            <span
                              data-testid={`feature-verify-badge-${f.id}`}
                              className={`px-2.5 py-0.5 rounded-full text-xs font-medium border ${verifyBadge.cls}`}
                            >
                              {verifyBadge.text}
                            </span>
                            {(f.lateDroppedEvents ?? 0) > 0 && (
                              <span className="px-2 py-0.5 rounded-full text-[11px] font-mono font-semibold bg-amber-50 text-amber-800 border border-amber-300 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35">
                                {t('feat.lateDroppedBadge', { count: formatNumber(f.lateDroppedEvents) })}
                              </span>
                            )}
                          </div>
                          <span className="text-xs font-mono px-2 py-0.5 rounded-md bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-300">
                            v{f.version}
                          </span>
                        </div>

                        <div>
                          <h3 className="text-base font-bold text-slate-900 dark:text-white leading-snug break-words">
                            {f.featureName}
                          </h3>
                          <div className="text-xs font-mono text-sky-600 dark:text-cyan-400 mt-1 break-all">
                            {f.featureCode}
                          </div>
                        </div>

                        <div className="flex flex-wrap items-center gap-2 text-xs pt-1">
                          <span className="px-2.5 py-1 rounded-lg bg-slate-100 dark:bg-slate-800/80 text-slate-700 dark:text-slate-300 font-mono">
                            {(f.dimensions || []).join(' × ')}
                          </span>
                          <span className="px-2.5 py-1 rounded-lg bg-indigo-50 dark:bg-indigo-500/15 text-indigo-700 dark:text-indigo-300 font-mono font-semibold">
                            {f.metricType}
                          </span>
                          <span className="px-2.5 py-1 rounded-lg bg-amber-50 dark:bg-amber-500/15 text-amber-800 dark:text-amber-300 font-mono">
                            {f.storageType}
                          </span>
                        </div>
                      </div>

                      <FeatureBackfillNotice feature={f} {...backfillActions} />
                      <div className="pt-3 border-t border-slate-200/80 dark:border-slate-800 flex flex-wrap items-center gap-2">
                        {act('features:feature:query') && (<button
                          type="button"
                          onClick={() => setInspectState({ feature: f, tab: 'query' })}
                          data-testid={`feature-query-btn-${f.id}`}
                          className="min-h-[42px] flex-1 sm:flex-none px-4 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center justify-center gap-1.5 shadow-sm transition"
                        >
                          <Search className="w-4 h-4" />
                          <span>{t('feat.actionQuery')}</span>
                        </button>)}
                        {act('features:feature:verify') && (
                          <button
                            type="button"
                            onClick={() => setInspectState({ feature: f, tab: 'verify' })}
                            data-testid={`feature-verify-btn-${f.id}`}
                            className="min-h-[42px] px-3.5 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-sm font-semibold inline-flex items-center justify-center gap-1.5 transition"
                          >
                            <Scale className="w-4 h-4" />
                            <span>{t('feat.actionVerify')}</span>
                          </button>
                        )}
                        <button
                          type="button"
                          onClick={() => setInspectState({ feature: f, tab: 'scripts' })}
                          className="min-h-[42px] px-3.5 rounded-xl bg-slate-100 hover:bg-slate-200 text-slate-700 border border-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:border-slate-700 dark:text-slate-200 text-sm inline-flex items-center justify-center gap-1.5 transition"
                        >
                          <Code2 className="w-4 h-4" />
                          <span>{t('feat.actionDetails')}</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => setInspectState({ feature: f, tab: 'versions' })}
                          data-testid={`feature-versions-btn-${f.id}`}
                          className="min-h-[42px] px-3.5 rounded-xl bg-violet-50 hover:bg-violet-100 text-violet-700 border border-violet-200 dark:bg-violet-500/15 dark:hover:bg-violet-500/25 dark:border-violet-500/35 dark:text-violet-300 text-sm font-medium inline-flex items-center justify-center gap-1.5 transition"
                        >
                          <History className="w-4 h-4" />
                          <span>{t('feat.actionVersions')}</span>
                        </button>
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </div>
      )}

      {/* ==================== SUB-TAB 2: MULTI-TURN AI DIALOGUE STUDIO ==================== */}
      {subTab === 'ai' && ai && (
        <div className={'ai-workspace'+(aiDraft?' has-review':'')}>
          <section className="ai-session" aria-label={t('ux.aiChat')}>
            <div className="ai-bar" data-testid="ai-status-bar">
              <button type="button" disabled={aiSending} aria-expanded={aiDetailsOpen} data-testid="ai-details-toggle"
                onClick={()=>{setAiDetailsOpen(!aiDetailsOpen);setAiOptionsOpen(false)}}>
                <span>{aiStatusLoading?t('common.loading'):aiReady?notice[destination]+' · '+aiStatus?.modelName:
                  t(aiStatus && !aiStatus.enabled?'ux.aiDisabled':'ux.aiOffline')}</span>
                <ChevronDown size={15}/>
              </button>
              <button type="button" disabled={pending||edited} data-testid="ai-history-btn" aria-label={t('ai.historyBtn')}
                onClick={()=>{loadAiSessions(false);setAiHistoryOpen(true)}}>
                <History size={17}/><span>{t('ai.historyBtn')}</span>
              </button>
              {(canChat||allowLocal)&&<button type="button" disabled={pending||edited} data-testid="ai-new-chat-btn" aria-label={t('ai.newChatBtn')}
                onClick={handleNewAiSession}><Plus size={17}/><span>{t('ai.newChatBtn')}</span></button>}
              {aiDraft&&<button className="ops-link" type="button" onClick={openReview}>{t('ux.aiView')}</button>}
            </div>
            {dialogue&&!catalogReady&&<div className="ai-catalog" role={aiCatalog==='error'?'alert':'status'} data-testid="ai-catalog-state">
              <span>{t(retryingCatalog||aiCatalog==='loading'?'common.loading':aiCatalog==='denied'?'ux.aiCatalogDenied':'ux.aiCatalogFailed')}</span>
              {aiCatalog==='error'&&retryAiCatalog&&<button type="button" className="ops-link" data-testid="ai-catalog-retry"
                disabled={retryingCatalog||pending} onClick={async()=>{
                  setRetryingCatalog(true);
                  try{await retryAiCatalog()}finally{setRetryingCatalog(false)}
                }}>{t('common.retry')}</button>}
            </div>}
            {dialogue&&catalogReady&&<button type="button" disabled={aiSending||checkingReply} className="ai-binding" data-testid="ai-binding" aria-expanded={aiOptionsOpen}
              onClick={()=>{setAiOptionsOpen(!aiOptionsOpen);setAiDetailsOpen(false)}}>
              <span>{aiSource?'#'+aiSource.id+' '+aiSource.datasourceCode:t('ux.aiPickSource')}</span>
              <ArrowRight size={14}/>
              <span>{aiOutput?'#'+aiOutput.id+' '+aiTable:t('ux.aiPickSink')}</span>
              <ChevronDown size={15}/>
            </button>}
            <div className="ai-stream" ref={transcript} role="region" aria-label={t('ux.aiChat')} tabIndex={0}>
              <div hidden={!aiDetailsOpen} className="ai-settings">
                {aiStatus&&<div className="space-y-1 text-sm [overflow-wrap:anywhere]" data-testid="ai-model-destination" data-route={destination}>
                  <strong>{notice[destination]} · {aiStatus.modelName}</strong>
                  {isCliProvider(aiStatus.providerId)&&<p data-testid="ai-status-cli-disclosure" className="text-amber-800 dark:text-amber-300 font-medium">{notice.cliCloud}</p>}
                  {destination==='LOOPBACK'&&<p>{notice.route}</p>}
                  <p>{notice.rule}</p>
                  {configure&&<p>{notice.settings}</p>}
                </div>}
                <div className="ai-tools">
                {aiStatus &&
                  (configure && (aiStatus.installedModels?.length ?? 0) > 0 ? (
                    <div className="inline-flex items-center gap-1">
                      {(() => {
                        const activeTrimmedModel = (aiStatus.modelName || '').trim();
                        const hasActiveProviderAndModel =
                          (aiStatus.providerId === 'ollama' ||
                            aiStatus.providerId === 'openai-compatible' ||
                            isCliProvider(aiStatus.providerId)) &&
                          Boolean(activeTrimmedModel);
                        const controlledSelectValue = hasActiveProviderAndModel
                          ? encodeProviderModelOption(aiStatus.providerId, activeTrimmedModel)
                          : '__unselected__';
                        return (
                          <select
                            value={controlledSelectValue}
                            onChange={(e) => handleQuickModelSwitch(e.target.value)}
                            disabled={aiModelSwitching || aiStatusLoading}
                            aria-label={t('ai.cfgQuickSwitchAria')}
                            data-testid="ai-quick-model-select"
                            className="max-w-[260px] px-2.5 py-1 rounded-lg bg-sky-50/90 hover:bg-sky-100 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 border border-sky-200 dark:border-sky-500/35 text-xs font-mono font-semibold text-sky-700 dark:text-cyan-300 cursor-pointer transition"
                          >
                            {!hasActiveProviderAndModel && (
                              <option value="__unselected__">{t('ai.cfgSelectToEnable')}</option>
                            )}
                            {hasActiveProviderAndModel &&
                              !aiStatus.installedModels!.some(
                                (m) => m.providerId === aiStatus.providerId && m.name === activeTrimmedModel,
                              ) && (
                                <option value={encodeProviderModelOption(aiStatus.providerId, activeTrimmedModel)}>
                                  {activeTrimmedModel}
                                </option>
                              )}
                            {(() => {
                              const all = aiStatus.installedModels!;
                              const ollamaGroup = all.filter((m) => m.providerId === 'ollama');
                              const openaiGroup = all.filter((m) => m.providerId === 'openai-compatible');
                              const cliGroup = aiStatus.localCliEnabled ? all.filter((m) => isCliProvider(m.providerId)) : [];
                              const nonEmptyGroups = [ollamaGroup, openaiGroup, cliGroup].filter((g) => g.length > 0).length;
                              const useGroups = nonEmptyGroups > 1 || !hasActiveProviderAndModel;
                              const optionVal = (m: { providerId: string; name: string }) =>
                                encodeProviderModelOption(m.providerId, m.name);
                              const routeLabel = (m: { providerId: string }) =>
                                isCliProvider(m.providerId)
                                  ? notice.MAY_LEAVE
                                  : m.providerId === aiStatus.providerId
                                    ? notice[destination]
                                    : notice.UNKNOWN;
                              if (!useGroups) {
                                return all.map((m) => (
                                  <option key={`${m.providerId}::${m.name}`} value={optionVal(m)}>
                                    {formatUsableModelOptionLabel(m)} · {routeLabel(m)}
                                  </option>
                                ));
                              }
                              return (
                                <>
                                  {ollamaGroup.length > 0 && (
                                    <optgroup label={t('ai.cfgGroupOllama')}>
                                      {ollamaGroup.map((m) => (
                                        <option key={`ollama::${m.name}`} value={optionVal(m)}>
                                          {formatUsableModelOptionLabel(m)} · {routeLabel(m)}
                                        </option>
                                      ))}
                                    </optgroup>
                                  )}
                                  {openaiGroup.length > 0 && (
                                    <optgroup label={t('ai.cfgGroupOpenai')}>
                                      {openaiGroup.map((m) => (
                                        <option key={`openai-compatible::${m.name}`} value={optionVal(m)}>
                                          {formatUsableModelOptionLabel(m)} · {routeLabel(m)}
                                        </option>
                                      ))}
                                    </optgroup>
                                  )}
                                  {cliGroup.length > 0 && (
                                    <optgroup label={t('ai.cfgGroupLocalCli')}>
                                      {cliGroup.map((m) => (
                                        <option key={`${m.providerId}::${m.name}`} value={optionVal(m)}>
                                          {m.providerId} ({m.name}) · {notice.MAY_LEAVE}
                                        </option>
                                      ))}
                                    </optgroup>
                                  )}
                                </>
                              );
                            })()}
                          </select>
                        );
                      })()}
                      <button
                        type="button"
                        onClick={() => loadAiStatus()}
                        disabled={aiStatusLoading || aiModelSwitching}
                        title={t('ai.cfgRescanModels')}
                        aria-label={t('ai.cfgRescanModels')}
                        data-testid="ai-refresh-models-btn"
                        className="w-7 h-7 rounded-lg bg-slate-100 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 flex items-center justify-center text-slate-600 dark:text-slate-300 transition disabled:opacity-45"
                      >
                        <RefreshCw className={`w-3.5 h-3.5 ${aiStatusLoading ? 'animate-spin' : ''}`} />
                      </button>
                    </div>
                  ) : (
                    <span className="text-xs font-mono font-semibold text-sky-600 dark:text-cyan-300 truncate">
                      {aiReady && aiStatus.modelName}
                    </span>
                  ))}
                <span className="hidden sm:inline text-xs font-mono text-emerald-600 dark:text-emerald-400">
                  {aiReady && aiStatus?.skillVersion}
                </span>
                <span className="text-[11px] font-mono text-slate-500 dark:text-slate-400">
                  {aiMaxTurns > 0
                    ? t('ai.turnsLabel', { used: aiTurns.length, max: aiMaxTurns })
                    : t('ai.turnsCount', { used: aiTurns.length })}
                </span>
                  {configure&&<button type="button" className="bd-btn" disabled={aiSending} data-testid="ai-model-config-btn"
                    onClick={()=>setAiModelConfigOpen(true)}>{t('ai.cfgBtn')}</button>}
                  <button type="button" className="bd-btn" disabled={aiStatusLoading||aiModelSwitching}
                    onClick={loadAiStatus}>{t('common.refresh')}</button>
                  <button type="button" className="ops-link" data-testid="ai-switch-manual-btn" onClick={()=>setSubTab('studio')}>{manualLabel}</button>
                </div>
                <p>{t('ai.guardrailHint')}</p>
              </div>
              {aiOptionsOpen&&catalogReady&&dialogue&&<div className="ai-settings" data-testid="ai-bindings">
                <h3 id="ai-setup-title" tabIndex={-1}>{t('ux.aiSetup')}</h3>
                {(!aiSource||!aiOutput)&&<p role="status">{t('ux.aiMissing')}</p>}
                <label>{t('ux.aiPickSource')}
                  <select id="ai-source" data-testid="ai-source-select" disabled={pending||!aiSources.length} value={aiSource?.id??''}
                    onChange={e=>{
                      const id=Number(e.target.value);
                      setAiSourcePick(id);
                      if(aiSource?.id!==id){invalidateBinding();setAiJobPick(undefined)}
                    }}>
                    {!aiSource&&<option disabled value="">{t(aiSources.length?'ux.aiPickSource':'ux.noStream')}</option>}
                    {aiSources.map(k=>
                      <option key={k.id} value={k.id}>#{k.id} {k.datasourceCode}</option>)}
                  </select>
                </label>
                <label>{t('ux.aiPickSink')}
                  <select id="ai-output" data-testid="ai-sink-datasource-select" disabled={pending||!verifiedSinks.length} value={aiOutput?.id??''}
                    onChange={e=>{const id=Number(e.target.value);if(id!==aiOutput?.id)invalidateBinding();setAiSinkPick(id)}}>
                    {!aiOutput&&<option disabled value="">{t(verifiedSinks.length?'ux.aiPickSink':'ux.aiNoSink')}</option>}
                    {verifiedSinks.map(s=><option key={s.id} value={s.id}>#{s.id} {s.datasourceCode} · {s.datasourceType} · {s.tableName}</option>)}
                  </select>
                </label>
                {aiSource&&aiOutput&&<FeatureJob {...jobAccess} mode="draft" source={aiSource} sinkId={aiOutput.id}
                  selected={aiJobPick??aiJob?.id} change={id=>{invalidateBinding();setAiJobPick(id)}} disabled={isViewer||checkingJobs||pending}/>}
                <button type="button" className="bd-btn" onClick={()=>{setAiOptionsOpen(false);aiEditor.current?.focus()}}>{t('ux.aiBack')}</button>
              </div>}
              {inFlight&&<AiTurnProgress {...inFlight} stop={()=>turnRequest.current?.abort()}/>}
              {!inFlight&&(!aiOptionsOpen||!catalogReady)&&!aiDetailsOpen&&<>
                {newChat&&!aiTurns.length&&!aiError&&!checked&&!aiDraft&&!aiExamplesOpen&&
                  <p role="status" data-testid="ai-new-chat-status" className="text-sm text-sky-800 dark:text-sky-200">{t('ai.toastNewSession')}</p>}
                {!aiTurns.length&&!aiError&&!checked&&!aiDraft&&!aiExamplesOpen&&<section className="ai-start">
                  <h2>{t(dialogue?'ux.aiPrompt':'ai.examplesToggle')}</h2>
                  {!canChat&&!aiStatusLoading&&<p>{t(allowLocal?'ux.aiLocalHelp':'ux.readChat')}</p>}
                  {dialogue&&(canChat||allowLocal)&&aiSamples.map((key,i)=>
                    <button type="button" key={key} data-testid={'ai-example-'+i} disabled={pending}
                      onClick={()=>{suggestChat(t(key));aiEditor.current?.focus()}}>{t(key)} <ArrowRight size={16}/></button>)}
                </section>}
                {!canChat&&!allowLocal&&<section className="feature-intro feature-samples" data-testid="ai-examples">
                  {aiInput&&<pre>{aiInput}</pre>}
                  <ul>{AI_QUICK_PROMPTS.map(key=><li key={key}>{t(key)}</li>)}</ul>
                </section>}
                {aiExamplesOpen&&<div className="ai-start">
                  {[...aiSamples,...(canChat?AI_QUICK_PROMPTS:[])].map(key=><button key={key} type="button"
                    onClick={()=>{suggestChat(t(key));setAiExamplesOpen(false);aiEditor.current?.focus()}}>{t(key)}</button>)}
                </div>}
                {aiTurns.length>0&&<div data-testid="ai-chat-thread" className="ai-turns">
                  {aiTurns.map((turn,index) => {
                    const current=index===aiTurns.length-1&&!checked&&!aiError&&!reply;
                    const questions=[...new Set((turn.clarificationQuestions??[]).map(q=>q.trim()).filter(q=>q&&!turn.assistantReply?.includes(q)))];
                    const badge =
                      turn.status === 'READY_FOR_DRAFT'
                        ? {
                            text: t('ai.badgeDraftReady'),
                            cls: 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35',
                          }
                        : turn.status === 'KNOWLEDGE_ANSWER'
                          ? {
                              text: t('ai.badgeKnowledge'),
                              cls: 'bg-sky-50 text-sky-700 border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35',
                            }
                          : turn.status === 'REJECTED'
                            ? {
                                text: t('ai.badgeRejected'),
                                cls: 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35',
                              }
                            : {
                                text: t('ai.badgeClarify'),
                                cls: 'bg-amber-50 text-amber-700 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35',
                              };

                    return (
                      <div key={turn.turnIndex} data-ai-latest={current&&!statusPending?'':undefined} className="space-y-2" data-testid={`ai-turn-${turn.turnIndex}`}>
                        {/* User Bubble */}
                        <div className="rounded-2xl bg-gradient-to-br from-sky-50 to-indigo-50/80 dark:from-sky-500/15 dark:to-indigo-500/15 border border-sky-200/80 dark:border-sky-500/30 px-3.5 py-2.5">
                          <div className="flex items-center justify-between gap-2 text-[11px] font-semibold text-sky-700 dark:text-cyan-300 mb-0.5">
                            <span>{t('ai.turnUser', { n: turn.turnIndex })}</span>
                            {turn.createdAt && (
                              <span className="font-mono text-slate-500 dark:text-slate-400">
                                {formatTime(turn.createdAt)}
                              </span>
                            )}
                          </div>
                          <div className="text-sm text-slate-900 dark:text-slate-100 whitespace-pre-wrap break-words">
                            {turn.userMessage}
                          </div>
                        </div>

                        {/* Assistant Bubble */}
                        <div className="rounded-2xl bg-slate-50/90 dark:bg-slate-950/70 border border-slate-200/80 dark:border-slate-800 px-3.5 py-2.5 space-y-2">
                          <div className="flex flex-wrap items-center justify-between gap-2">
                            <div className="flex items-center gap-2 flex-wrap">
                              <span className="text-xs font-bold text-slate-800 dark:text-slate-200">
                                {t(turn.providerId==='platform-rule'?'ux.usdRule':'ai.turnAssistant')}
                              </span>
                              <span className={`px-2 py-0.5 rounded-full text-[11px] font-semibold border ${badge.cls}`}>
                                {badge.text}
                              </span>
                            </div>
                            <span className="text-[11px] font-mono text-slate-500 dark:text-slate-400">
                              {turn.providerId!=='platform-rule'&&turn.modelName+' · '}{turn.latencyMs} ms
                            </span>
                          </div>

                          <p data-ai-latest={current&&statusPending?'':undefined}
                            className="text-sm text-slate-700 dark:text-slate-200 leading-relaxed whitespace-pre-wrap break-words">
                            {turn.validationIssues?.includes('Model targetTable does not match the selected sink') ? t('ux.aiNeedsSink') : turn.assistantReply}
                          </p>

                          {current && activeOffer && allowLocal && !aiInput && <button type="button"
                            data-testid="ai-accept-buckets" className="bd-btn primary min-h-[44px] whitespace-normal"
                            disabled={pending || edited || aiStatusLoading || aiModelSwitching}
                            onClick={()=>void handleSendAiTurn(undefined,true)}>
                            {t('ux.bucketAccept')}
                          </button>}

                          {turn.referencedKnowledge && turn.referencedKnowledge.length > 0 && (
                            <div
                              data-testid={`ai-turn-kb-${turn.turnIndex}`}
                              className="rounded-xl bg-sky-50/70 dark:bg-sky-950/40 border border-sky-200/80 dark:border-sky-500/30 p-2.5 space-y-2"
                            >
                              <div className="flex items-center gap-1.5 text-xs font-semibold text-sky-700 dark:text-cyan-300">
                                <BookOpen className="w-3.5 h-3.5 shrink-0" />
                                <span>{t('ai.referencedKbTitle', { count: turn.referencedKnowledge.length })}</span>
                              </div>
                              <div className="space-y-1.5">
                                {turn.referencedKnowledge.map((kb) => (
                                  <div
                                    key={kb.featureCode}
                                    className="rounded-lg bg-white dark:bg-slate-900/90 border border-slate-200/80 dark:border-slate-800 px-2.5 py-2 text-xs space-y-0.5"
                                  >
                                    <div className="flex flex-wrap items-center justify-between gap-1">
                                      <span className="font-semibold text-slate-900 dark:text-white break-words">
                                        {kb.featureName}
                                      </span>
                                      <span className="font-mono text-[11px] text-sky-600 dark:text-cyan-300 break-all">
                                        {kb.featureCode}
                                      </span>
                                    </div>
                                    <div className="text-slate-500 dark:text-slate-400 font-mono break-words">
                                      [{kb.dimensions.join(', ')}] · {kb.metricType} ·{' '}
                                      {kb.windowDescription || kb.windowType}
                                    </div>
                                    {kb.formulaDescription && (
                                      <div className="text-slate-700 dark:text-slate-300 break-words">
                                        {kb.formulaDescription}
                                      </div>
                                    )}
                                  </div>
                                ))}
                              </div>
                            </div>
                          )}

                          {turn.unsupportedConstraints.length > 0 && (
                            <div
                              data-testid={`ai-turn-unsupported-${turn.turnIndex}`}
                              className="rounded-xl bg-amber-50 dark:bg-amber-500/10 border border-amber-200 dark:border-amber-500/35 p-2.5 space-y-1"
                            >
                              <div className="flex items-center gap-1.5 text-xs font-semibold text-amber-800 dark:text-amber-200">
                                <ShieldAlert className="w-4 h-4 shrink-0" />
                                <span>{t('ai.unsupportedTitle')}</span>
                              </div>
                              <ul className="space-y-1 text-xs text-amber-900/85 dark:text-amber-100/90">
                                {turn.unsupportedConstraints.map((u, idx) => (
                                  <li key={idx} className="break-words">
                                    • <span className="font-semibold">{u.requestedConcept}</span> —{' '}
                                    {t('ai.missingFieldPrefix')}
                                    <span className="font-mono text-amber-700 dark:text-amber-200">
                                      {u.missingFieldOrCapability}
                                    </span>
                                    {u.reason ? `（${u.reason}）` : ''}
                                  </li>
                                ))}
                              </ul>
                            </div>
                          )}

                          {turn===latestTurn&&canUndo&&<div className="my-2">
                            <p className="font-semibold">{t('ux.aiStatusInvalid')}</p>
                            <button type="button" data-testid={restateDays?"ai-status-restate":"ai-status-undo"} className="bd-btn primary"
                              disabled={pending||edited} onClick={()=>setUndoOpen(true)}>{t(restateDays?'ux.aiRebuild':'ux.aiStatusUndo')}</button>
                          </div>}
                          {turn===latestTurn&&catalogReady&&dialogue&&statusPending&&
                            <button className={canUndo?"ops-link mr-3":"bd-btn primary"} type="button" data-testid="ai-status-source"
                              disabled={pending||edited} onClick={openBindings}>{t('ux.aiPickSource')}</button>}
                          {turn===latestTurn&&statusPending&&!canUndo&&(canChat||allowLocal)&&
                            <button type="button" className="ops-link" data-testid="ai-status-compose" disabled={pending||edited}
                              onClick={()=>aiEditor.current?.focus()}>{t('ux.aiCompleteScope')}</button>}
                          {turn.status==='NEEDS_CLARIFICATION'&&!(turn===latestTurn&&statusPending)&&(canChat||allowLocal)&&(
                            <button className="ops-link" type="button" disabled={pending||edited} data-testid={'ai-turn-edit-'+turn.turnIndex} onClick={()=>{suggestChat(turn.userMessage);aiEditor.current?.focus()}}>{t('ux.aiEditAgain')}</button>
                          )}
                          {!turn.validationIssues?.includes('Model targetTable does not match the selected sink')&&questions.length > 0 && (
                            <div className="rounded-xl bg-indigo-50/70 dark:bg-indigo-500/10 border border-indigo-200/80 dark:border-indigo-500/30 p-2.5 space-y-1">
                              <div className="text-xs font-semibold text-indigo-700 dark:text-indigo-300">
                                {t('ai.questionsTitle')}
                              </div>
                              <ul className="space-y-1 text-xs text-slate-700 dark:text-slate-300">
                                {questions.map((q, idx) => (
                                  <li key={idx} className="break-words">
                                    • {q}
                                  </li>
                                ))}
                              </ul>
                            </div>
                          )}
                        </div>
                      </div>
                    );
                  })}

                </div>}
                {catalogReady&&allowLocal&&originalAmount&&!checked&&!edited&&!aiError&&!aiDraft&&
                  <button type="button" className="ops-link" disabled={pending} data-testid="ai-original-rule" onClick={()=>{
                    if(aiInput.trim() && aiInput!==originalAmount){suggestChat(originalAmount);return}
                    setAiInput(originalAmount);
                    if(!aiSource||!aiOutput){openBindings();return}
                    setLocalCheck(JSON.stringify([originalAmount.trim(),aiScope]));
                    setAiExamplesOpen(false);
                    requestAnimationFrame(()=>document.getElementById('rule-check')?.focus());
                  }}>{t('ux.aiOriginalAction')}</button>}
                {reply&&<div role="alert" data-testid="ai-error-card" data-ai-latest="" className="ai-problem">
                  {reply.checked?<p>{t('ux.aiNoReply')}</p>:<>
                    <p><strong>{t(reply.reason)}</strong> {t('ux.aiUnknown')}</p>
                    {reply.failed&&<p data-testid="ai-check-failed">{t('ux.aiCheckFailed')}</p>}
                    <button type="button" className="bd-btn primary" data-testid="ai-reconcile" disabled={pending}
                      onClick={()=>aiSessionId&&loadAiSessionDetail(aiSessionId,false,true)}>
                      {t(checkingReply?'common.loading':'ux.aiReconcile')}
                    </button>
                  </>}
                </div>}
                {aiError && <div role="alert" data-testid="ai-error-card" data-ai-latest="" className="ai-problem">
                  <p>{aiError.message}</p>
                  {aiError.code&&<small>{aiError.code}</small>}
                  <button className="ops-link" type="button" onClick={()=>{setAiError(null);loadAiStatus();aiEditor.current?.focus()}}>{t('common.refresh')}</button>
                  {allowLocal&&!usdHint&&aiInput.trim()&&<button type="button" className="ops-link" onClick={reviewLocal}>{t('ux.aiCheck')}</button>}
                </div>}
                {edited && <p role="status">{t('ux.aiLocalEdit')}</p>}
                {checked&&catalogReady&&allowLocal&&<div id="rule-check" data-ai-latest="" tabIndex={-1} className="ai-check">
                  {!exampleRule?<><p role="alert">{t('ux.aiNoMatch')}</p>
                    <button className="ops-link" onClick={()=>setAiExamplesOpen(true)}>{t('ai.examplesToggle')}</button>
                    <button className="ops-link" onClick={()=>setSubTab('studio')}>{manualLabel}</button></>:
                  missing.length?<><p role="alert">{t('ux.aiFields')} · {missing.join(', ')}</p>
                    <button className="ops-link" onClick={openBindings}>{t('ux.aiSetup')}</button></>:
                  <>
                    <p>{t('ux.aiLocalNote')}</p>
                    <RuleExample rule={exampleRule}/>
                    <button type="button" className="bd-btn primary" data-testid="rule-create" onClick={compileRule}
                      disabled={pending||edited||(localResult&&!outdated)}>{t('ux.aiCreate')}</button>
                  </>}
                </div>}
                {aiDraft&&!checked&&<button type="button" className="ai-review-jump" onClick={openReview}>
                  {t('ux.aiView')} · {aiDraft.coreLogicSummary.featureName}<ArrowRight size={16}/></button>}
              </>}
            </div>
            {(canChat||allowLocal)&&<div className="ai-compose">
              {needsFreshSession&&<p className="bd-muted" role="status">{t(bindingChanged?'ux.fxBindingChanged':'ux.aiSessionChange')}</p>}
              <textarea ref={aiEditor} data-testid="ai-input" rows={2} aria-label={t('ux.aiPrompt')} placeholder={statusPending?'':t(latestTurn?.providerId==='platform-rule'&&!needsFreshSession?'ux.aiFollowUp':'ux.aiInput')}
                readOnly={aiSending||checkingReply} value={aiInput} onChange={e=>{cancelDetail();setAiInput(e.target.value);setLocalCheck(undefined);setAiError(null)}}
                onCompositionStart={()=>{composing.current=true}}
                onCompositionEnd={()=>{composing.current=false}}
                onBlur={()=>{composing.current=false}}
                onKeyDown={e=>{
                  // Some IMEs clear isComposing on the Enter that accepts a candidate.
                  if(composing.current||e.nativeEvent.isComposing||e.nativeEvent.keyCode===229)return;
                  if((e.ctrlKey||e.metaKey)&&e.key==='Enter'){
                    e.preventDefault();
                    if(!e.repeat)submitMessage();
                  }
                }}/>
              <div className="ai-tools">
                <button type="button" className="ops-link" data-testid="ai-examples-toggle" disabled={pending} aria-expanded={aiExamplesOpen}
                  onClick={()=>{setAiExamplesOpen(!aiExamplesOpen);setAiDetailsOpen(false);setAiOptionsOpen(false)}}>{t('ai.examplesToggle')}</button>
                {!reply&&catalogReady&&canChat&&allowLocal&&!usdHint&&<button type="button" className="ops-link" disabled={pending||!aiInput.trim()||edited}
                  onClick={reviewLocal}>{t('ux.aiLocal')}</button>}
                <button type="button" className="bd-btn primary" data-testid="ai-send-btn"
                  disabled={!!(reply&&(!reply.checked||(!canChat&&!localUsd)))||pending||!aiInput.trim()||edited||aiStatusLoading||aiModelSwitching||(!catalogReady&&aiInput.trim()!==t('ai.quickKbList'))} onClick={submitMessage}>
                  {canChat&&<Send size={15}/>} {resubmitting&&!aiSending?
                    <span data-testid="ai-status-resubmit">{t('ux.aiStatusSubmit')}</span>:reply?.checked&&reply.message===aiInput.trim()&&!needsFreshSession?
                    <span data-testid="ai-retry">{t('ux.aiRetry')}</span>:t(aiSending?'ux.aiWait':canChat?'ux.aiSend':localUsd?(timeHint?'ux.aiSend':'ux.usdCheck'):'ux.aiCheck')}
                </button>
              </div>
            </div>}
          </section>

          {aiDraft&&<div id="ai-review" data-testid="ai-draft-review-panel" tabIndex={-1}
            role="region" aria-label={t('feat.reviewHeading')}>
            {!daysToReview&&<button type="button" className="ops-link" onClick={backToChat}>← {t('ux.aiBack')}</button>}
            {localResult&&<p className="bd-muted">{t('ux.aiLocalNote')}</p>}
            {outdated&&<p role="alert">{t('ux.aiChanged')}</p>}
            {!daysToReview&&!outdated&&fxPreview&&!edited&&!aiDraft.fxReviewRequired&&<p className="ai-fx-warning" data-testid="ai-fx-warning">
              {t(directFx?'ux.fxUnverified':'ux.fxPreview')}
            </p>}
            {!outdated&&!directFx&&<DraftScope draft={aiDraft} edited={edited}/>}
                {renderDraftReviewPanel({
                  activeDraft: aiDraft,
                  withdrawalWindow: daysToReview,
                  activeCodeTab: aiCodeTab,
                  setActiveCodeTab: setAiCodeTab,
                  groovyVal: aiEditedGroovy,
                  pythonVal: aiEditedPython,
                  onGroovyChange: setAiEditedGroovy,
                  onPythonChange: setAiEditedPython,
                  activeValidation: aiValidation,
                  activeViolations: aiViolations,
                  isValidating: aiValidating,
                  onValidate: handleValidateAiScripts,
                  isConfirming: aiConfirming,
                  onConfirm: () => confirmReviewedDraft('ai'),
                  dryRun: aiDryRunBackfill,
                  setDryRun: setAiDryRunBackfill,
                  confirmTestId: 'ai-confirm-btn',
                  validateTestId: 'ai-validate-btn',
                  disabled: aiSending||outdated,
                })}
          </div>}
        </div>
      )}

      {/* ==================== SUB-TAB 3: CONFIRMED FEATURE KNOWLEDGE BASE ==================== */}
      {subTab === 'knowledge' && knowledge && (
        <KnowledgePanel kb={kb} rebuilding={kbRebuilding}
          rebuild={act('features:knowledge:rebuild')?handleRebuildKnowledge:undefined}
          ask={canChat?handleAskKbInAi:undefined}/>
      )}

      {/* ==================== SUB-TAB 4: MANUAL RULE & TEMPLATE STUDIO ==================== */}
      {subTab==='studio' && isViewer && (
        <section className="feature-intro feature-samples" data-testid="template-library">
          <h2>{t('ux.templateExamples')}</h2>
          <p>{t('ux.readFeatures')}</p>
          {TEMPLATE_PRESETS.map((preset,index)=>
            <details key={preset.id} open={index===0}>
              <summary>{t(preset.titleKey)}</summary>
              <p>{t(preset.promptKey)}</p>
              <p>{t('ux.templateFields')} · {preset.dimensions.join(' + ')}</p>
            </details>)}
        </section>
      )}
      {subTab === 'studio' && !isViewer && (
        <div className="space-y-4">
          <div className="rule-steps">
            <button type="button" aria-current={!reviewing?'step':undefined} onClick={returnToInputs} disabled={validating||confirming}>
              1　{reviewing?t('ux.adjustRule'):t('feat.formRequirement')}</button>
            <button type="button" aria-current={reviewing?'step':undefined} onClick={()=>setReviewing(true)}
              data-testid="open-review" disabled={!draft||generating}>2　{t('feat.reviewHeading')}{draft?' · r'+draft.revision:''}</button>
            {codeEdited&&<span role="status">{t('ux.modifiedScripts')}</span>}
          </div>
          {staleDraft&&!reviewing&&<p role="alert" className="bd-muted">{t('ux.regenerate')}</p>}
          {(!reviewing||!draft)&&<div className="rule-editor">
            <aside>
              <h2>{t('feat.presetsHeading')}</h2>
              <div className="rule-presets">
                {TEMPLATE_PRESETS.map((p) => {
                  const active=prompt===t(p.promptKey);
                  return (
                    <button key={p.id} type="button" aria-pressed={active} onClick={()=>{
                      if(promptDirty && !active && !TEMPLATE_PRESETS.some(preset=>prompt===t(preset.promptKey)) &&
                        prompt.trim()){setReplacePreset(p);return;}
                      applyPreset(p);
                      requestAnimationFrame(()=>document.getElementById('rule-prompt')?.focus());
                    }}>
                      <strong>{t(p.titleKey)}</strong><span>{t(p.badgeKey)}</span>
                    </button>
                    );
                  })}
                </div>
              <details><summary>{t('feat.engineDisclosureTitle')}</summary>
                <p>{t('feat.engineDisclosureBody')}</p>
              </details>
            </aside>
            <div className="rule-form">
                <div>
                <label htmlFor="rule-prompt">
                    {t('feat.formRequirement')}
                  </label>
                <textarea id="rule-prompt" rows={3}
                    value={prompt}
                    onChange={e=>editPrompt(e.target.value)}
                    placeholder={t('feat.formRequirementPlaceholder')}
                    className="w-full px-3.5 py-2.5 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/35 focus:border-sky-500"
                  />
                </div>

                <div className="rule-fields">
                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('feat.formKafkaSource')}
                    </label>
                      <select aria-label={t('feat.formKafkaSource')}
                      value={activeKafka?.id || ''}
                      onChange={(e) => {
                        const nextId = Number(e.target.value);
                        setSelectedKafkaId(nextId);
                        setSelectedJobId(undefined);
                        setReviewSend(undefined);
                        setFxAccepted(false);
                        const nextSrc = kafkaSources.find((k) => k.id === nextId);
                        setSelectedDims(nextSrc?.candidateDimensions?.slice(0, 2) ?? []);
                      }}
                      className={`${inputClass} font-mono`}
                    >
                      {!activeKafka && <option value="" disabled>{t('ux.noStream')}</option>}
                      {kafkaSources.map((k) => (
                        <option key={k.id} value={k.id}>
                          #{k.id} {k.datasourceCode} ({k.eventFormat})
                        </option>
                      ))}
                    </select>
                  </div>

                  <div>
                    <div className="flex items-center justify-between text-[13px] text-slate-600 dark:text-slate-300 mb-1.5 gap-2">
                      <span>{t('feat.formDims')}</span>
                      <span className="font-mono text-xs font-semibold text-sky-600 dark:text-cyan-300">
                        {selectedDims.filter(d => candidateDimensions.includes(d)).join(' + ')}
                      </span>
                    </div>
                    <div className="flex flex-wrap gap-2">
                      {templateDims && <p className="w-full text-xs">{t('ux.templateDimensions')} {templateDims.join(' + ')}</p>}
                      {invalidatedDims.length > 0 && (
                        <div role="alert" data-testid="invalidated-dims-warning" className="w-full rounded-lg border border-rose-300 bg-rose-50 dark:border-rose-500/40 dark:bg-rose-500/10 px-3 py-2 text-xs text-rose-900 dark:text-rose-200 flex flex-wrap items-center justify-between gap-2">
                          <span>{t('ux.missingDims')} · {invalidatedDims.join(', ')} — {disclosure[locale].schemaDrift}</span>
                          {candidateDimensions.length > 0 && (
                            <button
                              type="button"
                              data-testid="reselect-valid-dims-btn"
                              className="ops-link font-semibold"
                              onClick={() => {
                                setReviewSend(undefined);
                                setFxAccepted(false);
                                const remaining = selectedDims.filter((d) => candidateDimensions.includes(d));
                                setSelectedDims(remaining.length > 0 ? remaining : candidateDimensions.slice(0, 1));
                              }}
                            >
                              {t('common.confirm')}
                            </button>
                          )}
                        </div>
                      )}
                      {!candidateDimensions.length && <p className="text-sm text-slate-600 dark:text-slate-300" role="status">{t('ux.emptyDimensions')}</p>}
                      {candidateDimensions.map((dim) => {
                        const active = selectedDims.includes(dim);
                        return (
                          <button
                            key={dim}
                            aria-pressed={active}
                            type="button"
                            onClick={() => toggleDim(dim)}
                            className={`min-h-[40px] px-3 rounded-xl text-xs font-mono font-medium border transition ${
                              active
                                ? 'bg-sky-50 text-sky-700 border-sky-400 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-cyan-400'
                                : 'bg-slate-50 text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-700'
                            }`}
                          >
                            {dim}
                          </button>
                        );
                      })}
                    </div>
                  </div>

                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1.5">
                      {t('feat.formLookups')}
                    </label>
                    {hbaseLookups.length === 0 ? (
                      <div className="text-[13px] text-slate-500 dark:text-slate-400 bg-slate-50 dark:bg-slate-950/60 border border-slate-200 dark:border-slate-800 rounded-xl px-3.5 py-2.5">
                        {t('ux.fxNone')}
                      </div>
                    ) : (
                      <div className="flex flex-wrap gap-2">
                        {hbaseLookups.map((h) => {
                          const active = selectedLookups.includes(h.id);
                          return (
                            <button
                              key={h.id}
                              type="button"
                              aria-pressed={active} onClick={() => toggleLookup(h.id)}
                              className={`min-h-[40px] px-3 rounded-xl text-xs font-mono font-medium border transition ${
                                active
                                  ? 'bg-emerald-50 text-emerald-700 border-emerald-400 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/45'
                                  : 'bg-slate-50 text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-700'
                              }`}
                            >
                              {h.datasourceCode} (v{h.version})
                            </button>
                          );
                        })}
                      </div>
                    )}
                    {lookup && <div className="mt-2 space-y-1.5">
                      <label htmlFor="fx-qualifier" className="block font-medium">{t('ux.rateField')}</label>
                      <select id="fx-qualifier" data-testid="fx-qualifier" className="bd-input w-full min-w-0"
                        required aria-describedby="fx-notice" value={fxQualifier ?? ''}
                        aria-invalid={rateError}
                        onChange={e => {
                          setRate(selectRate(lookup, e.target.value));
                          setRateError(false);
                        }}>
                        <option value="">{t('ux.selectRate')}</option>
                        {lookupFields(lookup).map(field => <option key={field} value={field}>{field}</option>)}
                      </select>
                      {ambiguousFx.ambiguous && (
                        <p role="alert" data-testid="ambiguous-fx-warning" className="bd-error">
                          {t('ux.selectRate')} ({ambiguousFx.qualifiers.join(', ')})
                        </p>
                      )}
                      {rateError && <p role="alert" className="bd-error">{t('ux.rateChanged')}</p>}
                      <p id="fx-notice" className="bd-muted">{t(metricOverride === 'COUNT' ? 'ux.countLookup' : 'ux.rateNote')}</p>
                    </div>}
                  </div>

                  {/* Authoritative Target Sink Datasource Selector (sinkDatasourceId) + Read-Only Derived Storage/Table */}
                <div className="rule-sink">
                    <label className="block text-[13px] font-semibold text-slate-700 dark:text-slate-200">
                      {t('feat.formSinkDatasource')}
                    </label>
                    <UnavailableSinks assets={datasources} />
                    {verifiedSinks.length === 0 ? (
                      <div className="text-xs text-amber-800 dark:text-amber-300 bg-amber-50 dark:bg-amber-500/10 border border-amber-200 dark:border-amber-500/30 rounded-xl px-3 py-2">
                        {t('feat.formNoVerifiedSinks')}
                      </div>
                    ) : (
                      <>
                      <select aria-label={t('feat.formSinkDatasource')}
                          value={activeSink?.id || ''}
                          onChange={(e) => {
                            setSelectedSinkId(Number(e.target.value));
                            setReviewSend(undefined);
                            setFxAccepted(false);
                          }}
                          data-testid="studio-sink-datasource-select"
                          className={`${inputClass} font-mono`}
                        >
                          {!activeSink && <option value="" disabled>{t('feat.formNoVerifiedSinks')}</option>}
                      {verifiedSinks.map((s) => (
                            <option key={s.id} value={s.id}>
                              #{s.id} {s.datasourceCode} ({s.datasourceType})
                            </option>
                          ))}
                        </select>
                      <p className="bd-muted" data-testid="studio-derived-target-table">
                        {derivedStorageType} → {derivedTargetTable || '—'}
                      </p>
                      </>
                    )}
                  </div>

                  <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 rule-target">
                    <div>
                      <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                        {t('feat.formMetric')}
                      </label>
                      <select aria-label={t('feat.formMetric')}
                        value={metricOverride}
                        onChange={(e) => setMetricOverride(e.target.value)}
                        className={inputClass}
                      >
                        <option value="">{t('feat.formMetricAuto')}</option>
                        <option value="SUM">SUM</option>
                        <option value="STDDEV">STDDEV</option>
                        <option value="VARIANCE">VARIANCE</option>
                        <option value="DOD">DOD</option>
                        <option value="MOM">MOM</option>
                        <option value="YOY">YOY</option>
                        <option value="COUNT">COUNT</option>
                      </select>
                    </div>
                    {jobSelector}
                  </div>
                </div>

                <div className="rule-gates" data-testid="rule-checks">
                  <section><h3>{t('ux.reviewStep')}</h3>
                    <p role="status" id="draft-requirements">{draftIssue || t('ux.previewRules')}</p>
                    {!sourceIssue && missingFx && lookupPage && <button ref={lookupLink} type="button" className="ops-link" data-testid="check-lookups" onClick={()=>{
                      if(notes){notes.resumeManual=true;notes.returnToLookup=true}
                      lookupPage();
                    }}>{t('ux.fxInspect')}</button>}
                    {sourceIssue && sourcesPage && <button type="button" className="ops-link" onClick={sourcesPage}>{t('nav.datasourcesFull')}</button>}
                  </section>
                  <section><h3>{t('ux.deployStep')}</h3>
                    <p>{t('ux.sinkCheck')} · {activeSink?t(assetProbeKey(sinkHealth(activeSink.id))):'—'}</p>
                    {startJob && <button type="button" data-testid="prepare-feature-job" className="ops-link" onClick={()=>{
                      if(notes){notes.resumeManual=true;notes.returnToJob=true;}
                      startJob();
                    }}>{t('ux.ajStart')} · #{activeKafka?.id} → #{activeSink?.id}</button>}
                    {jobsPage && <button type="button" data-testid="feature-jobs-link" className="ops-link" onClick={()=>{if(notes){notes.resumeManual=true;notes.returnToJob=true;}jobsPage()}}>{t('nav.jobsFull')}</button>}
                  </section>
                </div>
                <div className="rule-footer">
                  <p>{t(canConfirm?'ux.ruleGuide':'ux.draftOnly')}</p>
                  <button
                  type="button"
                    onClick={()=>codeEdited?setReplaceCode(true):void handleGenerateDraft()}
                  disabled={generating || confirming || validating || isViewer || !!draftIssue}
                  aria-describedby="draft-requirements" data-testid="studio-generate-btn"
                    className="bd-btn primary"
                >
                  <SlidersHorizontal className="w-4 h-4" />
                  <span>{generating ? t('feat.generatingBtn') : t('feat.generateBtn')}</span>
                </button>
                {preflight && <p role="alert" className="bd-error">{t(preflight)}</p>}
                {draftLocked && <p role="alert" className="text-sm text-amber-800 dark:text-amber-300">{t('ux.draftLocked')}</p>}
              </div>
            </div>
          </div>}
            {draft && reviewing && (
              <div className="rule-review" id="manual-review" role="region" aria-label={t('feat.reviewHeading')} tabIndex={-1}>
                {staleDraft && <p role="alert" className="bd-error p-3">{t('ux.regenerate')}</p>}
                {renderDraftReviewPanel({
                  activeDraft: draft,
                  activeCodeTab: codeTab,
                  setActiveCodeTab: setCodeTab,
                  groovyVal: editedGroovy,
                  pythonVal: editedPython,
                  onGroovyChange: value=>{setEditedGroovy(value);setValidation(null)},
                  onPythonChange: value=>{setEditedPython(value);setValidation(null)},
                  activeValidation: validation,
                  activeViolations: violations,
                  isValidating: validating,
                  onValidate: handleValidateScripts,
                  isConfirming: confirming,
                  onConfirm: () => confirmReviewedDraft('manual'),
                  dryRun: dryRunBackfill,
                  setDryRun: setDryRunBackfill,
                  disabled: staleDraft || generating || validating,
                  confirmTestId: 'studio-confirm-btn',
                })}
              </div>
            )}

        </div>
      )}

      {/* Portal AI Conversation History Drawer */}
      {aiHistoryOpen &&
        createPortal(
          <div
            data-testid="ai-history-drawer"
            role="dialog"
            aria-modal="true"
            className="fixed inset-0 !mt-0 z-50 bg-slate-900/50 dark:bg-black/70 backdrop-blur-sm flex justify-end"
            onClick={closeHistory}
          >
            <div
              ref={aiHistoryRef}
              className="w-full max-w-md h-full bg-white dark:bg-slate-950 border-l border-slate-200 dark:border-slate-800 flex flex-col shadow-2xl"
              onClick={(e) => e.stopPropagation()}
            >
              <div className="px-4 py-3.5 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between gap-2">
                <div className="flex items-center gap-2 min-w-0">
                  <History className="w-4 h-4 text-sky-600 dark:text-cyan-400 shrink-0" />
                  <h3 className="text-sm font-bold text-slate-900 dark:text-white truncate">
                    {t('ai.historyTitle', { count: aiSessions.length })}
                  </h3>
                </div>
                <div className="flex items-center gap-1.5">
                  {canChat && <button
                    type="button"
                    onClick={handleNewAiSession}
                    data-testid="ai-history-new-btn"
                    className="min-h-[34px] px-2.5 rounded-lg bg-gradient-to-r from-sky-500 to-indigo-500 text-white text-xs font-semibold inline-flex items-center gap-1 transition"
                  >
                    <Plus className="w-3.5 h-3.5" />
                    <span>{t('ai.newChatBtn')}</span>
                  </button>}
                  <button
                    type="button"
                    onClick={closeHistory}
                    className="min-h-[34px] min-w-[34px] rounded-lg bg-slate-100 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 text-slate-500 dark:text-slate-300 inline-flex items-center justify-center"
                    aria-label={t('common.close')}
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>
              </div>

              <div className="flex-1 overflow-y-auto p-3 space-y-2">
                {aiSessionId&&chats.get('')?.text&&<button type="button" className="bd-btn" data-testid="ai-scratch"
                  onClick={()=>{
                    closeHistory();restoreNote(chats.get(''));setAiSessionId(null);
                    setAiTurns([]);setConversationJob(undefined);clearAiDraftState();
                  }}>{t('ux.aiScratch')}</button>}
                {aiHistoryLoading && aiSessions.length === 0 ? (
                  <div className="py-10 text-center text-xs text-slate-500 dark:text-slate-400">
                    {t('common.loading')}
                  </div>
                ) : aiSessions.length === 0 ? (
                  <div className="py-10 px-4 text-center text-xs text-slate-500 dark:text-slate-400 leading-relaxed">
                    {t('ux.emptyHistory')}
                  </div>
                ) : (
                  aiSessions.map((s) => {
                    const isCurrent = s.sessionId === aiSessionId;
                    return (
                      <button
                        key={s.sessionId}
                        type="button"
                        onClick={() => handleSelectAiSession(s.sessionId)}
                        data-testid={`ai-history-item-${s.sessionId}`}
                        className={`w-full text-left rounded-xl p-3 border transition space-y-1.5 ${
                          isCurrent
                            ? 'bg-sky-50 border-sky-300 dark:bg-sky-500/15 dark:border-cyan-400/60'
                            : 'bg-slate-50 hover:bg-slate-100 border-slate-200 dark:bg-slate-900/70 dark:hover:bg-slate-800/80 dark:border-slate-800'
                        }`}
                      >
                        <div className="flex items-start justify-between gap-2">
                          <span className="text-sm font-semibold text-slate-900 dark:text-white line-clamp-2 break-words">
                            {s.title}
                          </span>
                          {s.currentDraftId && (
                            <span className="px-1.5 py-0.5 rounded text-[10px] font-semibold bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30 shrink-0">
                              {t('ai.historyDraftTag')}
                            </span>
                          )}
                        </div>
                        <div className="flex items-center justify-between gap-2 text-[11px] text-slate-500 dark:text-slate-400 font-mono">
                          <span>{t('ai.historyTurns', { n: s.turnCount })}</span>
                          <span>{s.lastMessageAt ? formatTime(s.lastMessageAt) : '-'}</span>
                        </div>
                      </button>
                    );
                  })
                )}
              </div>
            </div>
          </div>,
          document.body,
        )}

      {reviewSend && reviewSend===sendScope && aiStatus && canChat &&
        <ModelConsent status={aiStatus} source={aiSource?.datasourceCode} sourceVersion={aiSource?.version}
          schemaWarning={ambiguousCatalogLookups.length > 0 ? disclosure[locale].schemaDrift : undefined}
          onCancel={()=>setReviewSend(undefined)}
          onAllow={()=>void handleSendAiTurn(reviewSend)}/>}

      {/* AI Feature Model & Provider Runtime Configuration Modal */}
      {configure && (
        <AiModelConfigModal
          activeStatus={aiStatus}
          open={aiModelConfigOpen}
          onClose={() => setAiModelConfigOpen(false)}
          onSaved={loadAiStatus}
          onNotify={onNotify}
        />
      )}

      {/* Responsive Feature Inspection Drawer */}
      {inspectState && (
        <FeatureInspectDrawer key={inspectState.feature.id}
          feature={features.find(f => f.id === inspectState.feature.id && f.version >= inspectState.feature.version) ?? inspectState.feature}
          backfillActions={backfillActions}
          userRole={userRole}
          initialTab={inspectState.tab}
          onClose={() => setInspectState(null)}
          onFeatureUpdated={(updated) => {
            setInspectState(prev => prev?.feature.id === updated.id ? { ...prev, feature: updated } : prev);
            onRefreshFeatures();
          }}
          onNotify={onNotify}
        />
      )}
    </div>
  );
};

function AiTurnProgress({text,started,stop}:{text:string;started:number;stop:()=>void}){
  const {t}=useI18n();
  const [seconds,setSeconds]=useState(()=>Math.floor((Date.now()-started)/1000));
  useEffect(()=>{
    const timer=window.setInterval(()=>setSeconds(Math.floor((Date.now()-started)/1000)),1000);
    return ()=>window.clearInterval(timer);
  },[started]);
  return <section className="ai-check ai-pending" data-ai-latest="" data-testid="ai-waiting">
    <div role="status"><strong>{t('ux.aiWorking')}</strong>
      {seconds>=8&&<p>{t('ux.aiDelayed')}</p>}
    </div>
    <button type="button" className="bd-btn" data-testid="ai-stop" onClick={stop}>{t('ux.aiStop')}</button>
    <span role="timer">{t('ux.aiElapsed',{n:seconds})}</span>
    <p><span className="bd-muted">{t('ux.aiSubmitted')}</span> {text}</p>
  </section>;
}
