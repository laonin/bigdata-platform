import {useI18n} from '../../i18n/I18nContext';
import type {Run} from './model';
import {instant,wallClock} from './scheduleTime';

export const clockCopy={
 'zh-TW':{local:'清單時區',load:'核對排程與版本',zone:'排程時區',unknown:'排程時區未核實，以下為 UTC',start:'派發',finish:'結束',none:'尚未派發',latest:'最新嘗試',note:'派發至結束包含通訊時間。引擎實際起跑時間未提供。'},
 'zh-CN':{local:'列表时区',load:'核对调度与版本',zone:'调度时区',unknown:'调度时区未核实，以下为 UTC',start:'派发',finish:'结束',none:'尚未派发',latest:'最近尝试',note:'派发至结束包含通信时间。未提供引擎实际启动时间。'},
 en:{local:'List time zone',load:'Check schedule and version',zone:'Schedule zone',unknown:'Schedule zone unverified. Times in UTC',start:'Dispatched',finish:'Finished',none:'Not dispatched',latest:'Latest attempt',note:'Dispatch to finish includes communication time. Engine start time is unavailable.'},
 ja:{local:'一覧の時間帯',load:'スケジュールと版を確認',zone:'スケジュールの時間帯',unknown:'時間帯が未確認のため UTC で表示',start:'送信',finish:'終了',none:'未送信',latest:'最新の試行',note:'送信から終了までは通信時間を含みます。エンジンの開始時刻は未取得です。'}
};

export function RunClock({run,zone}:{run:Run;zone?:string}){
 const {locale,t}=useI18n(),l=clockCopy[locale],format=wallClock(zone);
 const stamp=(value?:number|null)=>{
   const date=instant(value);
   if(!date)return <>—</>;
   const iso=date.toISOString(),utc=iso.slice(0,19).replace('T',' ')+' UTC';
   return <time className="block tabular-nums" dateTime={iso}>
     {format?format(date):utc}
     {format && zone!=='UTC' && <small className="block bd-muted">{utc}</small>}
   </time>;
 };
 return <section data-testid="run-clock" className="space-y-2 text-sm break-words">
   <div className="font-semibold">{format?l.zone+' · '+zone:l.unknown}</div>
   <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-3 gap-y-2">
     <dt>{t('off.biz')}</dt><dd>{stamp(run.bizTime)}</dd>
     {run.attemptNo>0 && <>
       <dt>{l.latest}</dt><dd>{t('ux.attemptLabel',{count:run.attemptNo})}</dd>
       <dt>{l.start}</dt><dd>{stamp(run.attemptStartedAt)}</dd>
       <dt>{l.finish}</dt><dd>{stamp(run.attemptFinishedAt)}</dd>
     </>}
   </dl>
   <p className="bd-muted">{run.attemptNo>0?l.note:l.none}</p>
 </section>;
}
