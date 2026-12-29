import { useEffect, useState } from 'react';
import { offlineApi } from '../../api/offline';
import { isAbortError } from '../../api/client';
import { useI18n } from '../../i18n/I18nContext';
import { ended, errorText, type Run } from './model';

/** 畫面與一次嘗試綁定，重試時從序號零重新追趕。每輪只在上一輪結束後排程。 */
export function RunLogs({run}:{run:Run}) {
  const { t } = useI18n();
  const [chunks,setChunks] = useState<{seq:number;message:string}[]>([]);
  const [error,setError] = useState('');
  useEffect(() => {
    let stale = false;
    let cursor = 0;
    let timer:number;
    setChunks([]);
    async function poll() {
      try {
        const records = await offlineApi.logs(run.id,cursor);
        if (stale) return;
        setError('');
        const page = records.filter(x => x.seq > cursor);
        if (page.length) {
          cursor = page[page.length-1].seq;
          setChunks(prev => [...prev,...page].slice(-500));
        }
        if (!ended(run.state) || page.length) timer = window.setTimeout(poll,page.length ? 250 : 2000);
      } catch (e) {
        if (!stale && !isAbortError(e)) setError(errorText(e));
      }
    }
    void poll();
    return () => { stale=true;window.clearTimeout(timer); };
  },[run.id,run.attemptNo,run.state]);
  return <div className="space-y-2">
    <div className="bd-muted">#{run.id} · v{run.versionNo} · {run.state} · {t('off.logsLimit')}</div>
    {run.reason && <p className="bd-error">{run.reason}</p>}
    {error && <p role="alert" className="bd-error">{error}</p>}
    <pre className="max-h-80 overflow-auto">{chunks.map(c => c.message).join('\n') || t('off.empty')}</pre>
  </div>;
}
