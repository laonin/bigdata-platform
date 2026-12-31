import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  buildConsentScopeFingerprint,
  buildLookupFingerprint,
  buildModelConsentPayload,
  detectAmbiguousFxLookup,
  detectAmbiguousFxLookupsInCatalog,
  detectInvalidatedDimensions,
  reconcileConsentOnSchemaDrift,
} from '../src/utils/featureSchemaConsent.ts';
import { selectRate, selectedRate } from '../src/utils/featureLookups.ts';

const kafkaV1 = {
  id: 11,
  datasourceCode: 'kafka_fin_ledger_rt',
  datasourceName: 'Ledger RT',
  datasourceType: 'KAFKA',
  connectionConfig: {},
  schemaMetadata: { tableName: 'fin_ledger' },
  candidateDimensions: ['user_id', 'channel', 'currency'],
  storageBinding: {},
  physicalVerified: true,
  version: 1,
  status: 'ACTIVE',
};

const sinkV1 = {
  id: 22,
  datasourceCode: 'hbase_rt_feature_store',
  datasourceName: 'Feature Store',
  datasourceType: 'HBASE_SINK',
  tableName: 'bdp_rt_feature_store',
  connectionConfig: {},
  schemaMetadata: {},
  candidateDimensions: [],
  storageBinding: {},
  physicalVerified: true,
  version: 1,
  status: 'ACTIVE',
};

const fxSingleV1 = {
  id: 33,
  datasourceCode: 'dim_fx_rate',
  datasourceName: 'FX Single',
  datasourceType: 'HBASE_LOOKUP',
  connectionConfig: {},
  schemaMetadata: { qualifiers: ['usd_rate'] },
  candidateDimensions: [],
  storageBinding: {},
  physicalVerified: true,
  version: 1,
  status: 'ACTIVE',
};

const fxAmbiguousV2 = {
  ...fxSingleV1,
  schemaMetadata: { qualifiers: ['usd_rate', 'eur_rate'] },
  version: 2,
};

test('ambiguous multi-FX qualifiers require explicit selection and invalidate prior consent', () => {
  const singleCheck = detectAmbiguousFxLookup(fxSingleV1, 'usd_rate');
  assert.equal(singleCheck.ambiguous, false);
  assert.deepEqual(singleCheck.qualifiers, ['usd_rate']);

  // Multi-qualifier table without explicit selection is flagged ambiguous and blocks submission
  const multiUnselected = detectAmbiguousFxLookup(fxAmbiguousV2, undefined);
  assert.equal(multiUnselected.ambiguous, true);
  assert.deepEqual(multiUnselected.qualifiers, ['usd_rate', 'eur_rate']);
  assert.equal(selectRate(fxAmbiguousV2), undefined);

  // Explicit choice resolves ambiguity
  const chosen = selectRate(fxAmbiguousV2, 'usd_rate');
  assert.equal(chosen?.qualifier, 'usd_rate');
  assert.equal(selectedRate(fxAmbiguousV2, chosen), 'usd_rate');
  assert.equal(detectAmbiguousFxLookup(fxAmbiguousV2, chosen?.qualifier).ambiguous, false);

  // Advancing lookup version invalidates previously selected qualifier
  const fxV3 = { ...fxAmbiguousV2, version: 3 };
  assert.equal(selectedRate(fxV3, chosen), undefined);

  const catalogAmbiguous = detectAmbiguousFxLookupsInCatalog([fxSingleV1, fxAmbiguousV2]);
  assert.equal(catalogAmbiguous.length, 1);
  assert.equal(catalogAmbiguous[0].datasourceCode, 'dim_fx_rate');
  assert.deepEqual(catalogAmbiguous[0].qualifiers, ['usd_rate', 'eur_rate']);
});

test('removed/invalidated dimensions after datasource update block draft creation and clear consent', () => {
  const scopeV1 = buildConsentScopeFingerprint({
    source: kafkaV1,
    sink: sinkV1,
    targetTable: 'bdp_rt_feature_store',
    lookups: [fxSingleV1],
  });

  // Kafka datasource updated: "channel" removed and version bumped 1 -> 2
  const kafkaV2 = {
    ...kafkaV1,
    candidateDimensions: ['user_id', 'currency'],
    version: 2,
  };
  const scopeV2 = buildConsentScopeFingerprint({
    source: kafkaV2,
    sink: sinkV1,
    targetTable: 'bdp_rt_feature_store',
    lookups: [fxSingleV1],
  });

  assert.notEqual(scopeV1, scopeV2);
  assert.deepEqual(detectInvalidatedDimensions(['user_id', 'channel'], kafkaV2.candidateDimensions), ['channel']);

  const drift = reconcileConsentOnSchemaDrift({
    previousScope: scopeV1,
    nextScope: scopeV2,
    reviewSend: scopeV1,
    fxAccepted: true,
    selectedDims: ['user_id', 'channel'],
    candidateDimensions: kafkaV2.candidateDimensions,
    selectedLookup: fxSingleV1,
    fxQualifier: 'usd_rate',
  });
  assert.deepEqual(drift.invalidatedDims, ['channel']);
  assert.equal(drift.scopeChanged, true);
  assert.equal(drift.consentInvalidated, true);
  assert.equal(drift.canSubmitDraft, false);
  assert.equal(drift.nextReviewSend, undefined);
  assert.equal(drift.nextFxAccepted, false);

  // After re-selecting valid dimensions and refreshing consent scope, submission is allowed again
  const recovered = reconcileConsentOnSchemaDrift({
    previousScope: scopeV2,
    nextScope: scopeV2,
    reviewSend: scopeV2,
    fxAccepted: true,
    selectedDims: ['user_id', 'currency'],
    candidateDimensions: kafkaV2.candidateDimensions,
    selectedLookup: fxSingleV1,
    fxQualifier: 'usd_rate',
  });
  assert.deepEqual(recovered.invalidatedDims, []);
  assert.equal(recovered.consentInvalidated, false);
  assert.equal(recovered.canSubmitDraft, true);
  assert.equal(recovered.nextReviewSend, scopeV2);
  assert.equal(recovered.nextFxAccepted, true);
});

test('switching datasource, sink, or lookup invalidates prior consent and updates consent payload versions', () => {
  const baseScope = buildConsentScopeFingerprint({
    source: kafkaV1,
    sink: sinkV1,
    targetTable: 'bdp_rt_feature_store',
    lookups: [fxSingleV1],
  });

  // Switch source datasource
  const otherKafka = { ...kafkaV1, id: 99, datasourceCode: 'kafka_alt' };
  const switchedSourceScope = buildConsentScopeFingerprint({
    source: otherKafka,
    sink: sinkV1,
    targetTable: 'bdp_rt_feature_store',
    lookups: [fxSingleV1],
  });
  assert.notEqual(baseScope, switchedSourceScope);
  const afterSourceSwitch = reconcileConsentOnSchemaDrift({
    previousScope: baseScope,
    nextScope: switchedSourceScope,
    reviewSend: baseScope,
    fxAccepted: true,
  });
  assert.equal(afterSourceSwitch.consentInvalidated, true);
  assert.equal(afterSourceSwitch.nextReviewSend, undefined);
  assert.equal(afterSourceSwitch.nextFxAccepted, false);

  // Switch sink datasource
  const otherSink = { ...sinkV1, id: 44, tableName: 'bdp_rt_feature_store_v2' };
  const switchedSinkScope = buildConsentScopeFingerprint({
    source: kafkaV1,
    sink: otherSink,
    targetTable: 'bdp_rt_feature_store_v2',
    lookups: [fxSingleV1],
  });
  assert.notEqual(baseScope, switchedSinkScope);

  // Switch or mutate lookup datasource
  assert.notEqual(buildLookupFingerprint([fxSingleV1]), buildLookupFingerprint([fxAmbiguousV2]));
  const switchedLookupScope = buildConsentScopeFingerprint({
    source: kafkaV1,
    sink: sinkV1,
    targetTable: 'bdp_rt_feature_store',
    lookups: [fxAmbiguousV2],
  });
  assert.notEqual(baseScope, switchedLookupScope);

  // Model consent payload binds datasourceVersion, sinkDatasourceVersion, and single lookup version
  const payload = buildModelConsentPayload({
    status: { environmentId: 1, optVersion: 7, providerId: 'ollama', modelName: 'qwen3.5:9b' },
    destination: 'MAY_LEAVE',
    sessionId: 'ai-123',
    turnCount: 0,
    source: kafkaV1,
    sink: sinkV1,
    lookups: [fxSingleV1],
  });
  assert.equal(payload.datasourceVersion, 1);
  assert.equal(payload.sinkDatasourceVersion, 1);
  assert.equal(payload.lookupDatasourceId, 33);
  assert.equal(payload.lookupDatasourceVersion, 1);

  // Backward compatibility: omit optional version fields when minimal fixtures omit version
  const minimalPayload = buildModelConsentPayload({
    status: { environmentId: 1, optVersion: 7, providerId: 'ollama', modelName: 'Synthetic A' },
    destination: 'UNKNOWN',
    sessionId: 'demo1',
    turnCount: 0,
    source: { id: 9001, version: undefined },
    sink: { id: 22, version: undefined },
    lookups: [],
  });
  assert.equal('datasourceVersion' in minimalPayload, false);
  assert.equal('sinkDatasourceVersion' in minimalPayload, false);
  assert.equal('lookupDatasourceId' in minimalPayload, false);
  assert.equal('lookupDatasourceVersion' in minimalPayload, false);
});

test('AiModelConsent.tsx provides localized schemaDrift notices for all four locales', () => {
  const src = readFileSync(new URL('../src/components/AiModelConsent.tsx', import.meta.url), 'utf8');
  const matches = [...src.matchAll(/schemaDrift:'([^']+)'/g)].map((m) => m[1]);
  assert.equal(matches.length, 4);
  assert.equal(new Set(matches).size, 4);
});
