import type { DatasourceAsset } from '../types/api';

// Mirror FeatureScriptGeneratorService.resolveHBaseLookups for manual requests.
export function requiresLookup(prompt: string) {
  return /usd|美金|美元|匯率|汇率|幣價|币价|hbase|fx/i.test(prompt);
}

export function usableLookup(asset: DatasourceAsset) {
  if (asset.datasourceType !== 'HBASE_LOOKUP' || asset.status !== 'ACTIVE' || !asset.physicalVerified) return false;
  const raw = asset.schemaMetadata?.qualifiers ?? asset.connectionConfig?.qualifiers;
  const fields = Array.isArray(raw) ? raw : typeof raw === 'string' ? raw.split(',').map(q=>q.trim()) : [];
  return fields.some(q => typeof q === 'string' && /^[a-zA-Z_][a-zA-Z0-9_]*$/.test(q));
}

export function lookupMissing(prompt:string, selected:number[], available:DatasourceAsset[]) {
  if (!selected.length) return requiresLookup(prompt);
  return selected.length !== 1 || !available.some(d=>d.id===selected[0] && usableLookup(d));
}
