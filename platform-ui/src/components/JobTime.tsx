import { useI18n } from '../i18n/I18nContext';

export function jobTime(value?:string, now=Date.now()){
  // The job API returns Instant. Do not guess a time zone for local or invalid strings.
  if(!value || !/(?:Z|[+-]\d{2}:\d{2})$/i.test(value)) return null;
  const ms=Date.parse(value);
  if(!Number.isFinite(ms)) return null;
  return {iso:new Date(ms).toISOString(),future:ms>now+60_000};
}

export function JobTime({value}:{value?:string}){
  const {formatDateTime,t}=useI18n();
  const time=jobTime(value);
  if(!time)return <span>—</span>;
  const zone=Intl.DateTimeFormat().resolvedOptions().timeZone;
  return <time data-job-time="" dateTime={time.iso} title={zone+' · '+time.iso}>
    {formatDateTime(time.iso)} <small>{zone}</small>
    {time.future && <strong className="bd-error block">{t('ux.checkClock')}</strong>}
  </time>;
}
