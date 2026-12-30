import type { DatasourceAsset } from '../types/api';

// Mirror FeatureScriptGeneratorService.resolveHBaseLookups for manual requests.
export function requiresLookup(prompt: string) {
  return /usd|美金|美元|匯率|汇率|幣價|币价|hbase|fx/i.test(prompt);
}

export function usableLookup(asset: DatasourceAsset) {
  if (asset.datasourceType !== 'HBASE_LOOKUP' || asset.status !== 'ACTIVE' || !asset.physicalVerified) return false;
  return lookupFields(asset).length > 0;
}

export function lookupFields(asset: DatasourceAsset): string[] {
  const raw = asset.schemaMetadata?.qualifiers ?? asset.connectionConfig?.qualifiers;
  const fields = Array.isArray(raw) ? raw : typeof raw === 'string' ? raw.split(',').map(q=>q.trim()) : [];
  return [...new Set(fields.filter((q): q is string =>
    typeof q === 'string' && /^[a-zA-Z_][a-zA-Z0-9_]*$/.test(q)))];
}

export interface RateSelection {
  id: number;
  version: number;
  qualifier: string;
}

// Only prefill at selection time. A metadata refresh must not silently choose another column.
export function selectRate(asset: DatasourceAsset, explicit?: string): RateSelection | undefined {
  if (!usableLookup(asset)) return;
  const fields = lookupFields(asset);
  const qualifier = explicit ?? (fields.length === 1 ? fields[0] : undefined);
  if (!qualifier || !fields.includes(qualifier)) return;
  return {id: asset.id, version: asset.version, qualifier};
}

export function selectedRate(asset?: DatasourceAsset, choice?: RateSelection) {
  if (!asset || choice?.id !== asset.id || choice.version !== asset.version) return;
  return selectRate(asset, choice.qualifier)?.qualifier;
}

export function lookupMissing(prompt:string, selected:number[], available:DatasourceAsset[]) {
  if (!selected.length) return requiresLookup(prompt);
  return selected.length !== 1 || !available.some(d=>d.id===selected[0] && usableLookup(d));
}
