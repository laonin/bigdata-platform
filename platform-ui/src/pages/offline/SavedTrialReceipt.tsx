import {useState} from 'react';
import {runCopy} from './runTiming';
import {offlineApi} from '../../api/offline';
import {useI18n} from '../../i18n/I18nContext';
import type {Draft, Run} from './model';

const copy={
  'zh-TW':{
    template:'已存全稿 · 原始模板', review:'預覽當次參數', busy:'正在展開參數…', preview:'伺服器參數預覽',
    hint:'用送出時的已存修訂和實例業務時間展開，僅供核對。執行紀錄未提供引擎實收的 SQL。',
    error:'無法展開這份模板。可重試預覽，不會重新執行。', unavailable:'無法核對當次參數。請依實例編號與業務時間核對執行紀錄，勿以目前草稿代替。',
  },
  'zh-CN':{
    template:'已保存全文 · 原始模板', review:'预览本次参数', busy:'正在展开参数…', preview:'服务端参数预览',
    hint:'使用提交时的已保存修订和实例业务时间展开，仅供核对。执行记录未提供引擎实际收到的 SQL。',
    error:'无法展开这份模板。可重试预览，不会重新执行。', unavailable:'无法核对本次参数。请按实例编号和业务时间核对执行记录，勿用当前草稿代替。',
  },
  en:{
    template:'Saved script · Original template', review:'Preview run parameters', busy:'Expanding parameters…', preview:'Server parameter preview',
    hint:'Uses the saved revision at submission and this run’s business time. The run record does not include the SQL received by the engine.',
    error:'Could not expand the template. Retrying the preview will not run the script.', unavailable:'Run parameters unavailable. Check the run ID and business time in execution records. The current draft may differ.',
  },
  ja:{
    template:'保存済み全文 · 元のテンプレート', review:'実行時のパラメーターをプレビュー', busy:'パラメーターを展開中…', preview:'サーバーでのパラメーター展開結果',
    hint:'送信時の保存済みリビジョンと実行の業務時刻から展開します。実行履歴にはエンジンが受信した SQL は含まれません。',
    error:'展開できません。プレビューを再試行してもスクリプトは実行されません。', unavailable:'実行時のパラメーターを確認できません。現在の下書きを使わず、実行 ID と業務時刻で実行記録をご確認ください。',
  }
};

// TaskService.trial stores only the revision in the suffix. Never display the request digest.
export function trialRevision(run:Run){
  return run.versionNo===0 ? /^T[a-f0-9]{40}:([1-9]\d*)$/.exec(run.slot)?.[1] : undefined;
}

type Inputs=Pick<Draft,'script'|'params'|'cron'|'zone'>;
const builtins=new Set(['yyyy-MM-dd','yyyyMMdd','bizdate','hour']);
// Capture only the server-saved template inputs used by Schedule.render. Do not
// retain unrelated parameters, task properties or the editable buffer for preview.
export function savedInputs({script,params,cron,zone}:Draft):Inputs|undefined {
  const used:Record<string,string>=Object.create(null);
  for(const match of script.matchAll(/\$\{([^}]*)\}/g)){
    const key=match[1];
    if(builtins.has(key))continue;
    if(!params || !Object.prototype.hasOwnProperty.call(params,key) ||
        /password|passwd|secret|access[_-]?key|api[_-]?key|token|private[_-]?key/i.test(key) ||
        typeof params[key]!=='string' || !/^[A-Za-z0-9_][A-Za-z0-9_-]{0,127}$/.test(params[key]))return;
    used[key]=params[key];
  }
  return zone && cron ? {script,params:used,cron,zone} : undefined;
}

function businessTime(ms:number,locale:string,zone?:string) {
  if(!Number.isSafeInteger(ms) || !Number.isFinite(new Date(ms).getTime()))return;
  const date=new Date(ms);
  const utc=date.toISOString();
  if(zone===undefined)return utc;
  try{
    return date.toLocaleString(locale,{timeZone:zone,hourCycle:'h23'})+' '+zone+' · '+utc;
  }catch{return}
}

export function SavedTrialReceipt({run,record,changed}:{
  run:Run;record?:{target:string;inputs?:Inputs};changed:boolean
}){
  const {locale,t}=useI18n();
  const words=copy[locale];
  const [state,setState]=useState<{script?:string;busy?:boolean;error?:boolean}>({});
  const revision=trialRevision(run);
  if(!revision)return null;
  const inputs=record?.inputs;
  const time=businessTime(run.bizTime,locale,inputs?.zone);
  const label='#'+run.id+' · r'+revision;
  if(!inputs || !time)return <details className="break-words" data-testid="trial-reference">
    <summary className="cursor-pointer">{label} · {t('off.biz')} {businessTime(run.bizTime,locale)??'—'}</summary>
    <p>{words.unavailable}</p>
  </details>;
  async function preview(draft:Inputs){
    if(state.busy)return;
    setState({busy:true});
    try{
      const {script}=await offlineApi.preview(draft,run.bizTime);
      setState(typeof script==='string' && script.trim() && !script.includes('${') ? {script} : {error:true});
    }catch{setState({error:true})}
  }
  return <details className="bd-receipt space-y-1">
    <summary>{words.template} · {label} · {record?.target}</summary>
    {changed && <p>{runCopy[locale].changed}</p>}
    <pre>{inputs.script}</pre>
    <p className="break-words">{t('off.biz')} {time}</p>
    <p className="bd-muted">{words.hint}</p>
    {inputs.script.includes('${') && <div aria-live="polite">
      <button type="button" className="ops-link min-h-9" aria-disabled={!!state.busy}
        aria-expanded={!!state.script} onClick={()=>state.script?setState({}):void preview(inputs)}>
        {state.busy?words.busy:state.script?'▾ '+words.preview:words.review}
      </button>
      {state.error && <p role="alert" className="bd-error">{words.error}</p>}
      {state.script && <pre>{state.script}</pre>}
    </div>}
  </details>;
}
