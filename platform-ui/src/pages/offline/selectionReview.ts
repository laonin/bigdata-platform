import type {Source} from './model';

/** Use only the current environment's already authorized catalog, never SQL text or a name match. */
export function dorisCandidates(sources:Source[],database?:string|null):Source[]{
  if(!database)return [];
  return sources.filter(s=>s.type==='DORIS_SQL' && s.availability==='MAPPED' &&
    s.database===database && s.cluster?.trim() && s.physicalClusterId?.trim() &&
    Number.isSafeInteger(s.id) && s.id>0);
}

export function candidateKey(s:Source){
  return JSON.stringify([s.id,s.database,s.cluster,s.physicalClusterId]);
}
/** Convert with the saved IANA zone, never the browser's local time zone. */
function dayReader(zone:string){
  const fmt=new Intl.DateTimeFormat('en-CA',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit'});
  return (instant:number)=>{
    const parts=fmt.formatToParts(instant);
    const part=(key:string)=>parts.find(p=>p.type===key)!.value;
    return [part('year').padStart(4,'0'),part('month'),part('day')].join('-');
  };
}

export function localDay(utc:string,zone:string){
  if(!zone||!Number.isFinite(Date.parse(utc+'Z')))return '';
  try{return dayReader(zone)(Date.parse(utc+'Z'));}catch{return '';}
}

export function startOfDay(day:string,zone:string){
  if(!zone || !/^\d{4}-\d\d-\d\d$/.test(day))return '';
  const midnight=Date.parse(day+'T00:00Z');
  if(!Number.isFinite(midnight)||new Date(midnight).toISOString().slice(0,10)!==day)return '';
  // Find the first local minute of the selected day, including midnight gaps and overlaps.
  try{
    const read=dayReader(zone);
    let lo=midnight/60000-36*60,hi=lo+72*60;
    while(lo<hi){
      const mid=Math.floor((lo+hi)/2);
      if(read(mid*60000)<day)lo=mid+1;else hi=mid;
    }
    return read(lo*60000)===day ? new Date(lo*60000).toISOString().slice(0,16) : '';
  }catch{return '';}
}
