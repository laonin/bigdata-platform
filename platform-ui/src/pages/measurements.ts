import type { ComponentHealthReport } from '../types/api';

function count(value:unknown) {
  if(typeof value!=='number' && (typeof value!=='string' || !/^\d+$/.test(value)))return null;
  const n=Number(value);
  return Number.isSafeInteger(n) && n>=0 ? n : null;
}

/** 無法確認所有叢集時不把部分容量誤報成環境總量。 */
export function capacity(reports:ComponentHealthReport[]) {
  let total=0,free=0,complete=true;
  if(!reports.length) return null;
  for(const c of reports) {
    if(c.status!=='UP') return null;
    const m=c.metrics??{};
    const size=count(m.slotsTotal??m['slots-total']??m.totalSlots);
    const available=count(m.slotsAvailable??m['slots-available']??m.availableSlots);
    if(size===null) return null;
    total+=size;
    if(available===null || available>size) complete=false;
    else free+=available;
  }
  return {total,used:complete?total-free:null};
}

export type Sample={time:number;ms:number};
export function sample(reports:ComponentHealthReport[]):Sample|null {
  const values=reports.filter(c=>Number.isFinite(c.latencyMs)&&c.latencyMs>=0 && Number.isFinite(Date.parse(c.checkedAt)));
  if(!values.length)return null;
  return {time:Math.max(...values.map(c=>Date.parse(c.checkedAt))),ms:Math.round(values.reduce((s,c)=>s+c.latencyMs,0)/values.length)};
}
export function collect(history:Sample[],item:Sample|null) {
  if(!item || (history.length && history[history.length-1].time>=item.time))return history;
  return [...history.slice(-11),item];
}


export function healthGroup(status:string){
  if(status==='UP')return 'ok';
  if(status==='DOWN'||status==='DEGRADED')return 'incident';
  return 'unknown';
}


/** Only fixed diagnostic identifiers can cross into the technical disclosure. */
export function probeSignals(message?:string) {
  const known=[
    'JDBC','Communications link failure','Connection refused','TimeoutException',
    'UnknownHostException','SSLHandshakeException','Access denied','Authentication failed'
  ];
  return known.filter(token=>message?.toLowerCase().includes(token.toLowerCase()));
}

// Presentation budget, not a server SLA. Background probing is optional and defaults
// to a 60 s delay *after* the previous sweep. Polling the cache does not renew a check.
export const probeWindowMs=180_000;
const maxClockLeadMs=5_000;
type Exclusion='undated'|'stale'|'ahead'|'untimed';

export function assessProbes(reports:ComponentHealthReport[],now:number) {
  const excluded:Record<Exclusion,number>={undated:0,stale:0,ahead:0,untimed:0};
  const measured:ComponentHealthReport[]=[];
  let nextChange=Infinity;
  const rows=reports.map(report=>{
    const at=Date.parse(report.checkedAt);
    const freshness:Exclude<Exclusion,'untimed'>|'recent'=!Number.isFinite(at)?'undated':
      at>now+maxClockLeadMs?'ahead':now-at>probeWindowMs?'stale':'recent';
    const timed=Number.isFinite(report.latencyMs)&&report.latencyMs>=0;
    if(freshness==='recent'){
      nextChange=Math.min(nextChange,at+probeWindowMs+1);
      if(timed)measured.push(report);
      else excluded.untimed++;
    }else{
      if(freshness==='ahead')nextChange=Math.min(nextChange,at-maxClockLeadMs);
      excluded[freshness]++;
    }
    return {...report,recordedStatus:report.status,status:freshness==='recent'?report.status:'UNKNOWN',
      freshness,timed:timed&&freshness==='recent'} as const;
  });
  return {rows,excluded,nextChange,included:measured.length,average:sample(measured)};
}
