import type { ClusterItem, ClusterRequest, ComputeJob, DatasourceAsset } from '../types/api';

const validId = (id: number) => Number.isSafeInteger(id) && id > 0;

// Only compare the public connection object, never the secret patch. Object
// key order can change in transit, array order is significant.
function connection(value: ClusterItem['connectionConfig']) {
  return JSON.stringify(value, (_, item) => item && typeof item === 'object' && !Array.isArray(item)
    ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
}

export function versioned(c: ClusterItem) {
  return validId(c.id) && validId(c.environmentId) && !!c.connectionConfig &&
    Number.isSafeInteger(c.optVersion) && c.optVersion! >= 0 &&
    Number.isSafeInteger(c.configVersion) && c.configVersion > 0;
}

function sameTarget(a: ClusterItem, b: ClusterItem) {
  return a.id === b.id && a.clusterCode === b.clusterCode && a.clusterType === b.clusterType &&
    a.environmentId === b.environmentId && a.environmentCode === b.environmentCode;
}

export function sameRevision(a: ClusterItem, b: ClusterItem) {
  return sameTarget(a,b) && versioned(a) && versioned(b) &&
    a.optVersion === b.optVersion && a.configVersion === b.configVersion &&
    connection(a.connectionConfig) === connection(b.connectionConfig) &&
    a.status === b.status && a.clusterName === b.clusterName && a.defaultCluster === b.defaultCluster &&
    a.version === b.version && a.deploymentMode === b.deploymentMode && a.physicalClusterId === b.physicalClusterId;
}

// configVersion tracks connection changes, optVersion also covers metadata-only updates.
export function matchesEdit(base: ClusterItem, saved: ClusterItem, sent: ClusterRequest, connectionEdited: boolean) {
  return sameTarget(base,saved) && versioned(base) && versioned(saved) &&
    saved.clusterName === sent.clusterName && saved.defaultCluster === sent.defaultCluster &&
    (!sent.version || saved.version === sent.version) && (!sent.deploymentMode || saved.deploymentMode === sent.deploymentMode) &&
    connection(sent.connectionConfig) === connection(saved.connectionConfig) &&
    ['ACTIVE', 'DISABLED', 'PENDING_VERIFICATION', 'FENCED_COLLISION'].includes(saved.status) &&
    (saved.status !== 'ACTIVE' || !!saved.physicalClusterId?.trim()) &&
    (base.status !== 'DISABLED' || saved.status === 'DISABLED') &&
    saved.optVersion! > base.optVersion! && saved.configVersion >= base.configVersion &&
    (!connectionEdited || saved.configVersion > base.configVersion);
}

const ordered = (ids: number[]) => ids.sort((a,b)=>a-b);

// Keep only visible IDs and binding edges. Never retain connection settings or job configs.
export function clusterLinks(cluster: ClusterItem, sources?: DatasourceAsset[], runs?: ComputeJob[]) {
  const assets = sources?.every(d=>d.environmentId != null && validId(d.environmentId) && validId(d.id) &&
    (d.clusterId == null || validId(d.clusterId)))
    ? sources.filter(d=>d.environmentId === cluster.environmentId && d.clusterId === cluster.id) : undefined;
  const jobs = runs?.every(j=>j.environmentId === cluster.environmentId && validId(j.id) &&
    (j.flinkClusterId == null || validId(j.flinkClusterId))) ? runs : undefined;
  const direct = jobs && ordered(jobs.filter(j=>j.flinkClusterId === cluster.id).map(j=>j.id));
  const associated = (direction: 'datasourceIds'|'sinkIds') => {
    if (!assets || !jobs || !jobs.every(j=>Array.isArray(j[direction]) && j[direction].every(validId))) return;
    const ids = new Set(assets.filter(d=>direction === 'datasourceIds'
      ? cluster.clusterType === 'KAFKA' && d.datasourceType === 'KAFKA'
      : ['HBASE','DORIS'].includes(cluster.clusterType) && d.datasourceType === cluster.clusterType + '_SINK'
    ).map(d=>d.id));
    return jobs.map(j=>({id:j.id,targets:ordered(j[direction].filter(id=>ids.has(id)))}))
      .filter(edge=>edge.targets.length).sort((a,b)=>a.id-b.id);
  };
  const reads = associated('datasourceIds'), writes = associated('sinkIds');
  const ids = assets && ordered(assets.map(d=>d.id));
  return {assets:ids,direct,inputs:reads?.map(j=>j.id),outputs:writes?.map(j=>j.id),
    signature:JSON.stringify([ids,direct,reads,writes])};
}

export type ClusterLinks = ReturnType<typeof clusterLinks>;
