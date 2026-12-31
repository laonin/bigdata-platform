import { ReplayRisk } from './ReplayRisk';
import { useEffect, useRef, useState } from 'react';
import { batchReview, overlapMessage } from './batchReview';
import { useI18n } from '../../i18n/I18nContext';
import { usePermission } from '../../security/PermissionGate';
import { offlineApi as api } from '../../api/offline';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import {feedback} from './actionFeedback';
import {taskLabel,type Impact,type Plan,type Run,type Task } from './model';
import { isAbortError } from '../../api/client';

export interface WizardTarget {taskId:number; businessTime?:number; previous?:Run; run?:Run; cascade?:boolean}
const steps = ['scope','range','strategy','impact','submit'] as const;
const openedFrom={
  'zh-TW':'來源實例（補算版本依本次預覽）',
  'zh-CN':'来源实例（补算版本以本次预览为准）',
  en:'Opened from this run. Backfill uses the previewed version.',
  ja:'参照元の実行（再処理にはプレビューの版を使用）',
};

/** 所有日期均為業務日期字串。正式重跑交由伺服器依原實例重建版本和時間。 */
export function BackfillWizard({target,tasks,close,done}: {
  target:WizardTarget; tasks:Task[]; close:()=>void; done:()=>void;
}) {
  const { t,formatDateTime,locale } = useI18n();
  const words=batchReview[locale];
  const { act } = usePermission();
  const zone=tasks.find(task=>task.id===target.taskId)?.draft.zone;
  const today = new Intl.DateTimeFormat('sv-SE',{timeZone:zone || undefined,year:'numeric',month:'2-digit',day:'2-digit'}).format(target.businessTime ?? Date.now());
  const [plan,setPlan] = useState<Plan>({
    taskId:target.taskId,from:today,to:today,cascade:!!target.cascade,selected:[],
    parallel:1,serial:true,rerunId:target.run?.id ?? null,
  });
  const [reviewed,setReviewed]=useState(false);
  // The range action can select a different task. The originating run is context only,
  // never a rerun ID or evidence about another task.
  const previous=target.previous?.taskId===plan.taskId ? target.previous : undefined;
  const summary=useRef<HTMLHeadingElement>(null);
  const [step,setStep] = useState(0);
  useEffect(()=>{
    if(step===4)summary.current?.focus();
    else setReviewed(false);
  },[step]);
  const [busy,setBusy] = useState(false);
  const [impact,setImpact] = useState<Impact>();
  const [list,setList] = useState<number[]>([]);
  const [error,setError] = useState('');
  const edit = (changes:Partial<Plan>) => {
    // 更動任何參數使舊預覽失效，提交時後端仍以正式依賴及指紋再次比對。
    setImpact(undefined);
    setPlan({...plan,...changes});
  };
  useEffect(() => {
    let disposed = false;
    setList([]);
    setError('');
    if (plan.taskId && plan.cascade) {
      api.downstream(plan.taskId).then(ids => {
        if (!disposed) setList(ids.filter(id => id !== plan.taskId));
      }).catch(e => {if (!disposed && !isAbortError(e)) setError(feedback[locale].read);});
    }
    return () => { disposed = true; };
  }, [plan.taskId,plan.cascade,locale]);

  async function next() {
    if (busy || (step===4 && !reviewed)) return;
    setBusy(true);setError('');
    try {
      if (step===2) setImpact(await api.estimate(plan));
      if (step===4) {
        if (!impact?.fingerprint) return;
        await api.submit({...plan,fingerprint:impact.fingerprint});
        done();
      } else setStep(step + 1);
    } catch (e) {
      if (!isAbortError(e)) setError(overlapMessage(e,locale)??(step===4?feedback[locale].failed:feedback[locale].read));
      if (step===4) {setStep(2);setImpact(undefined);}
    } finally { setBusy(false); }
  }
  const valid = !!plan.taskId && (step !== 1 || target.run || (!!plan.from && plan.from<=plan.to)) &&
    (step!==2 || (Number.isInteger(plan.parallel) && plan.parallel>=1 && plan.parallel<=64));
  return <WorkbenchDrawer title={t(target.run ? 'off.rerun' : 'off.batch')} close={() => { if (!busy) close(); }}>
    <ol className="grid grid-cols-5 gap-1">{steps.map((key,index) =>
      <li className={'py-2 border-t-2 text-xs ' + (index===step ? 'font-semibold text-sky-600 border-sky-500':'bd-muted border-slate-400/30')}
        aria-current={index===step?'step':undefined} key={key}>{index + 1} · {t(`off.${key}`)}</li>)}</ol>
    <fieldset disabled={busy} className="space-y-3">
      {step===0 && <>
        <label className="bd-label">{t('off.task')}
          <select disabled={!!target.run || target.businessTime!==undefined} value={plan.taskId} onChange={e => edit({taskId:Number(e.target.value),selected:[]})}>
            <option value={0}>{t('off.select')}</option>
            {tasks.filter(x => x.publishedNo).map(x => <option key={x.id} value={x.id}>{x.code} · {x.draft.name}</option>)}
          </select>
        </label>
        {act('scheduler:instance:cascade') && <label className="bd-row"><input type="checkbox" checked={plan.cascade}
          onChange={e => edit({cascade:e.target.checked,selected:[]})}/>{t('off.scope')}</label>}
        {plan.cascade && <>
          <p className="bd-muted">{t('off.downstream')} · {plan.selected.length || t('off.all')}</p>
          {list.map(id => <label className="bd-row" key={id}>
            <input type="checkbox" checked={!plan.selected.length || plan.selected.includes(id)} onChange={e => {
              const choices = plan.selected.length ? plan.selected : list;
              const selected = e.target.checked ? [...choices,id] : choices.filter(x => x!==id);
              edit({selected,cascade:selected.length>0});
            }}/>{taskLabel(tasks,id)}</label>)}
        </>}
      </>}
      {step===1 && (target.run ? <p>#{target.run.id} · v{target.run.versionNo} · {formatDateTime(target.run.bizTime)}</p> :
        <div className="bd-grid">
          <label className="bd-label">{t('off.start')}<input type="date" value={plan.from} onChange={e => edit({from:e.target.value})}/></label>
          <label className="bd-label">{t('off.end')}<input type="date" min={plan.from} value={plan.to} onChange={e => edit({to:e.target.value})}/></label>
        </div>)}
      {step===2 && <>
        <label className="bd-label">{t('off.parallel')}<input type="number" min={1} max={64} value={plan.parallel}
          onChange={e => edit({parallel:Number(e.target.value)})}/></label>
        <label className="bd-row"><input type="checkbox" checked={plan.serial} onChange={e => edit({serial:e.target.checked})}/>{t('off.serial')}</label>
      </>}
      {step>=3 && impact && <div className="bd-panel p-4 space-y-2">
        <h3 ref={summary} tabIndex={-1} className="bd-caption">{t('off.instances')} · {impact.count}</h3>
        <p>{target.run ? '#' + target.run.id + ' · v' + target.run.versionNo+' · '+formatDateTime(target.run.bizTime) : plan.from + ' → ' + plan.to}</p>
        <p>{t('off.parallel')} · {plan.parallel} {plan.serial && t('off.serial')}</p>
        <p>{t('off.impact')} · {impact.taskIds.length} {plan.cascade && ' · '+t('off.scope')}</p>
        {impact.taskIds.length>1 && <p className="bd-muted">{words.wait}</p>}
        {impact.taskIds.map(id => <span key={id} className="block break-all">{id===plan.taskId?words.root:words.child} · #{id} {taskLabel(tasks,id)} {impact.versions?.[id] && '· v'+impact.versions[id]}</span>)}
        {previous?.hiveInterrupted && <p data-testid="backfill-origin">{openedFrom[locale]} · #{previous.id} · {previous.versionNo?'v'+previous.versionNo:t('off.run')} · {formatDateTime(previous.bizTime)}</p>}
        <ReplayRisk run={target.run??previous}/>
        {step===4 && <label className="bd-row cursor-pointer">
          <input type="checkbox" checked={reviewed} onChange={e=>setReviewed(e.target.checked)}/>
          <span className="flex-1">{t('ux.verifyReplay')}</span>
        </label>}
      </div>}
    </fieldset>
    {target.businessTime!==undefined && <p className="bd-muted">{t('ux.latest')} · {today} · {zone} · {t('ux.checkDate')}</p>}
    {error && <p role="alert" className="bd-error">{error}</p>}
    <div className="bd-row">
      <button className="bd-btn" disabled={busy || !step} onClick={() => setStep(step-1)}>{t('off.back')}</button>
      <button key={step===4?'submit':'advance'} className="bd-btn primary" disabled={!valid || busy || (step===4 && !reviewed)} onClick={next}>
        {t(busy ? 'common.loading' : step===4 ? 'off.submit' : 'off.next')}</button>
    </div>
  </WorkbenchDrawer>;
}
