import type { AiStatusResponse, DatasourceAsset } from '../types/api';

function extractLookupQualifiers(asset: DatasourceAsset): string[] {
  const raw = asset.schemaMetadata?.qualifiers ?? asset.connectionConfig?.qualifiers;
  const fields = Array.isArray(raw) ? raw : typeof raw === 'string' ? raw.split(',').map((q) => q.trim()) : [];
  return [
    ...new Set(
      fields.filter((q): q is string => typeof q === 'string' && /^[a-zA-Z_][a-zA-Z0-9_]*$/.test(q)),
    ),
  ];
}

export interface AmbiguousFxStatus {
  ambiguous: boolean;
  lookupId?: number;
  lookupCode?: string;
  qualifiers: string[];
}

export interface SchemaDriftCheckResult {
  invalidatedDims: string[];
  ambiguousFx: AmbiguousFxStatus;
  scopeChanged: boolean;
  consentInvalidated: boolean;
  canSubmitDraft: boolean;
  nextReviewSend: string | undefined;
  nextFxAccepted: boolean;
}

export interface ModelConsentPayload {
  confirmed: true;
  environmentId?: number | null;
  optVersion?: number | null;
  providerId: string;
  modelName: string;
  destination: string;
  sessionId: string;
  turnCount: number;
  datasourceId?: number;
  sinkDatasourceId?: number;
  jobId?: number;
  datasourceVersion?: number;
  sinkDatasourceVersion?: number;
  lookupDatasourceId?: number;
  lookupDatasourceVersion?: number;
}

/**
 * Detect previously selected dimensions that are no longer present in the
 * live source datasource's approved candidateDimensions whitelist.
 */
export function detectInvalidatedDimensions(
  selectedDims: readonly string[] | null | undefined,
  candidateDimensions: readonly string[] | null | undefined,
): string[] {
  if (!selectedDims || selectedDims.length === 0) return [];
  const allowed = new Set((candidateDimensions ?? []).filter(Boolean));
  const seen = new Set<string>();
  const invalid: string[] = [];
  for (const dim of selectedDims) {
    if (!dim || seen.has(dim)) continue;
    seen.add(dim);
    if (!allowed.has(dim)) {
      invalid.push(dim);
    }
  }
  return invalid;
}

/**
 * Detect when a selected HBASE_LOOKUP asset exposes more than one valid
 * qualifier column and no explicit fxQualifier has been chosen yet.
 */
export function detectAmbiguousFxLookup(
  lookup: DatasourceAsset | null | undefined,
  fxQualifier?: string | null,
): AmbiguousFxStatus {
  if (!lookup) {
    return { ambiguous: false, qualifiers: [] };
  }
  const fields = extractLookupQualifiers(lookup);
  const explicitValid = Boolean(fxQualifier && fields.includes(fxQualifier));
  const ambiguous = fields.length > 1 && !explicitValid;
  return {
    ambiguous,
    lookupId: lookup.id,
    lookupCode: lookup.datasourceCode,
    qualifiers: fields,
  };
}

/**
 * Detect all active HBASE_LOOKUP assets in the catalog that expose >1 qualifier
 * (ambiguous FX candidates requiring manual disambiguation).
 */
export function detectAmbiguousFxLookupsInCatalog(
  lookups: readonly DatasourceAsset[] | null | undefined,
): Array<{ id: number; datasourceCode: string; version: number; qualifiers: string[] }> {
  if (!lookups || lookups.length === 0) return [];
  const out: Array<{ id: number; datasourceCode: string; version: number; qualifiers: string[] }> = [];
  for (const asset of lookups) {
    const fields = extractLookupQualifiers(asset);
    if (fields.length > 1) {
      out.push({
        id: asset.id,
        datasourceCode: asset.datasourceCode,
        version: asset.version,
        qualifiers: fields,
      });
    }
  }
  return out;
}

/**
 * Deterministic fingerprint of active HBASE_LOOKUP assets (id, version, qualifiers).
 * Changes immediately when a lookup table is added, removed, switched, or has schema drift.
 */
export function buildLookupFingerprint(lookups: readonly DatasourceAsset[] | null | undefined): string {
  if (!lookups || lookups.length === 0) return '';
  return [...lookups]
    .sort((a, b) => a.id - b.id)
    .map((h) => `${h.id}:v${h.version ?? ''}:${extractLookupQualifiers(h).join(',')}`)
    .join('|');
}

/**
 * Build a deterministic scope fingerprint for model consent and draft freshness.
 * Any change to source/sink/lookup identity, version, candidate dimensions, or target table
 * produces a new fingerprint and invalidates prior consent.
 */
export function buildConsentScopeFingerprint(params: {
  source?: Pick<DatasourceAsset, 'id' | 'version' | 'candidateDimensions'> | null;
  sink?: Pick<DatasourceAsset, 'id' | 'version'> | null;
  targetTable?: string;
  jobId?: number;
  lookups?: readonly DatasourceAsset[];
}): string {
  return JSON.stringify([
    params.source?.id,
    params.source?.version,
    params.source?.candidateDimensions ?? [],
    params.sink?.id,
    params.sink?.version,
    params.targetTable ?? '',
    params.jobId,
    buildLookupFingerprint(params.lookups),
  ]);
}

/**
 * Build the modelConsent payload for POST /api/v1/ai/sessions/{sid}/turns.
 * Includes datasourceVersion / sinkDatasourceVersion / lookupDatasourceVersion whenever present,
 * while omitting undefined fields for backward compatibility with minimal test fixtures.
 */
export function buildModelConsentPayload(params: {
  status: Pick<AiStatusResponse, 'environmentId' | 'optVersion' | 'providerId' | 'modelName'>;
  destination: string;
  sessionId: string;
  turnCount: number;
  source?: Pick<DatasourceAsset, 'id' | 'version'> | null;
  sink?: Pick<DatasourceAsset, 'id' | 'version'> | null;
  jobId?: number;
  lookups?: readonly Pick<DatasourceAsset, 'id' | 'version'>[];
}): ModelConsentPayload {
  const payload: ModelConsentPayload = {
    confirmed: true,
    environmentId: params.status.environmentId,
    optVersion: params.status.optVersion,
    providerId: params.status.providerId,
    modelName: params.status.modelName,
    destination: params.destination,
    sessionId: params.sessionId,
    turnCount: params.turnCount,
    datasourceId: params.source?.id,
    sinkDatasourceId: params.sink?.id,
    jobId: params.jobId,
  };
  if (params.source?.version != null) {
    payload.datasourceVersion = params.source.version;
  }
  if (params.sink?.version != null) {
    payload.sinkDatasourceVersion = params.sink.version;
  }
  if (params.lookups && params.lookups.length === 1 && params.lookups[0].version != null) {
    payload.lookupDatasourceId = params.lookups[0].id;
    payload.lookupDatasourceVersion = params.lookups[0].version;
  }
  return payload;
}

/**
 * Evaluate whether prior consent (model consent dialog & FX consent checkbox) must be
 * invalidated due to datasource/sink/lookup switch, datasource version drift,
 * invalidated dimensions, or ambiguous multi-FX qualifiers.
 */
export function reconcileConsentOnSchemaDrift(params: {
  previousScope?: string;
  nextScope: string;
  reviewSend?: string;
  fxAccepted: boolean;
  selectedDims?: readonly string[];
  candidateDimensions?: readonly string[];
  selectedLookup?: DatasourceAsset | null;
  fxQualifier?: string | null;
}): SchemaDriftCheckResult {
  const invalidatedDims = detectInvalidatedDimensions(params.selectedDims, params.candidateDimensions);
  const ambiguousFx = detectAmbiguousFxLookup(params.selectedLookup, params.fxQualifier);
  const scopeChanged = params.previousScope !== undefined && params.previousScope !== params.nextScope;
  const consentInvalidated = scopeChanged || invalidatedDims.length > 0 || ambiguousFx.ambiguous;
  return {
    invalidatedDims,
    ambiguousFx,
    scopeChanged,
    consentInvalidated,
    canSubmitDraft: invalidatedDims.length === 0 && !ambiguousFx.ambiguous,
    nextReviewSend: consentInvalidated ? undefined : params.reviewSend,
    nextFxAccepted: consentInvalidated ? false : params.fxAccepted,
  };
}
