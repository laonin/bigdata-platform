import { assetProbeKey } from '../utils/assetStatus';
import type { ClusterItem, ComputeJob, DatasourceAsset } from '../types/api';
import { useI18n } from '../i18n/I18nContext';

/** 僅用當前環境的綁定 ID，來源與結果庫不可依同名、排序或預設叢集代替。 */
export function JobBindings({job,sources,clusters,open}:{
  job:ComputeJob; sources:Map<number,DatasourceAsset>; clusters?:ClusterItem[];
  open?:(asset:DatasourceAsset,focus:string)=>void;
}) {
  const {t}=useI18n();
  return <div className="job-bindings">
    {(['input','output'] as const).map(direction=>{
      const input=direction==='input';
      const ids=input?job.datasourceIds:job.sinkIds;
      return <div key={direction}>
        <strong>{t(input?'ux.jobInputs':'ux.jobOutputs')}</strong>
        {!ids?.length && <span className="bd-muted"> — </span>}
        {ids?.map(id=>{
          const asset=sources.get(id);
          if(!asset || asset.id!==id || (input?asset.datasourceType!=='KAFKA':!['DORIS_SINK','HBASE_SINK'].includes(asset.datasourceType)))
            return <span key={id} className="block bd-muted">#{id} · {t('ux.bindingUnavailable')}</span>;
          const cluster=clusters?.find(c=>c.id===asset.clusterId);
          const probe=t(assetProbeKey(cluster?.healthStatus));
          const focus='binding-'+job.id+'-'+direction+'-'+id;
          const content=<><b>{asset.datasourceName} · #{id}</b>
            <span>{asset.datasourceType} · {asset.datasourceCode}</span>
            <span>{asset.clusterId==null && !asset.clusterCode?t('ux.noClusterBinding'):
              [cluster?.clusterCode||asset.clusterCode,t('ux.regProbe'),probe].filter(Boolean).join(' · ')}</span></>;
          return open && asset.datasourceCode
            ? <button type="button" key={id} id={focus} onClick={()=>open(asset,focus)}>{content}</button>
            : <div className="binding-info" key={id}>{content}</div>;
        })}
      </div>;
    })}
  </div>;
}
