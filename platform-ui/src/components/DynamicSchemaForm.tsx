import React, { useState } from 'react';
import { Eye, EyeOff, FlaskConical, KeyRound, Lock, Plus, RotateCcw, X } from 'lucide-react';
import type { JsonSchemaObject, JsonSchemaProperty } from '../types/api';
import { useI18n } from '../i18n/I18nContext';

export const SECRET_MASK = '******';

const EXPERIMENTAL_ENUM_VALUES = new Set([
  'YARN_APPLICATION',
  'KUBERNETES_APPLICATION',
  'KERBEROS',
  'GSSAPI',
  'SSL',
  'SASL_PLAINTEXT',
  'SASL_SSL',
]);

export function buildSchemaDefaults(schema?: JsonSchemaObject | null): Record<string, unknown> {
  const result: Record<string, unknown> = {};
  if (!schema?.properties) return result;
  for (const [key, prop] of Object.entries(schema.properties)) {
    if (prop.default !== undefined) {
      result[key] = prop.default;
    } else if (prop.type === 'boolean') {
      result[key] = false;
    } else if (prop.type === 'array') {
      result[key] = [];
    }
  }
  return result;
}

const hbaseLabels = {
  zkQuorum: 'ux.zkHosts', zkPort: 'ux.zkPort', znodeParent: 'ux.zkRoot',
  webUiUrl: 'ux.hbWeb', columnFamily: 'ux.hbFamily', authMode: 'ux.hbAuth',
  kerberosPrincipal:'ux.hbPrincipal', masterPrincipal:'ux.hbMaster', regionServerPrincipal:'ux.hbRegion',
  krb5ConfPath:'ux.hbConfig', rpcTimeoutMs:'ux.hbTimeout', keytabBase64:'ux.hbKeytab'
} as const;

interface DynamicSchemaFormProps {
  clusterKind?: string;
  schema?: JsonSchemaObject | null;
  values: Record<string, unknown>;
  onChange: (nextValues: Record<string, unknown>) => void;
  isSecret?: boolean;
  existingSecretKeys?: string[];
  testIdPrefix?: string;
}

export const DynamicSchemaForm: React.FC<DynamicSchemaFormProps> = ({
  schema,
  clusterKind,
  values,
  onChange,
  isSecret = false,
  existingSecretKeys = [],
  testIdPrefix = 'schema-field',
}) => {
  const { t } = useI18n();
  const [revealedKeys, setRevealedKeys] = useState<Record<string, boolean>>({});
  const [replacingSecretKeys, setReplacingSecretKeys] = useState<Record<string, boolean>>({});
  const [arrayDrafts, setArrayDrafts] = useState<Record<string, string>>({});

  const hbase = clusterKind === 'HBASE';
  const properties = schema?.properties || {};
  const entries = Object.entries(properties);
  const requiredSet = new Set(schema?.required || []);
  const storedSecretSet = new Set(existingSecretKeys);

  if (entries.length === 0) {
    return null;
  }

  const updateField = (key: string, val: unknown) => {
    const next = { ...values };
    if (val === undefined || val === '') {
      if (isSecret && storedSecretSet.has(key) && !replacingSecretKeys[key]) {
        next[key] = SECRET_MASK;
      } else if (!requiredSet.has(key) && properties[key]?.type !== 'boolean') {
        delete next[key];
      } else {
        next[key] = val;
      }
    } else {
      next[key] = val;
    }
    onChange(next);
  };

  const toggleReveal = (key: string) => {
    setRevealedKeys((prev) => ({ ...prev, [key]: !prev[key] }));
  };

  const beginReplaceSecret = (key: string) => {
    setReplacingSecretKeys((prev) => ({ ...prev, [key]: true }));
    const next = { ...values };
    delete next[key];
    onChange(next);
  };

  const restoreStoredSecret = (key: string) => {
    setReplacingSecretKeys((prev) => ({ ...prev, [key]: false }));
    onChange({ ...values, [key]: SECRET_MASK });
  };

  const addArrayItem = (key: string) => {
    const draft = (arrayDrafts[key] || '').trim();
    if (!draft) return;
    const parts = draft
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean);
    const current = Array.isArray(values[key]) ? (values[key] as unknown[]).map(String) : [];
    const merged = Array.from(new Set([...current, ...parts]));
    updateField(key, merged);
    setArrayDrafts((prev) => ({ ...prev, [key]: '' }));
  };

  const removeArrayItem = (key: string, target: string) => {
    const current = Array.isArray(values[key]) ? (values[key] as unknown[]).map(String) : [];
    updateField(
      key,
      current.filter((item) => item !== target),
    );
  };

  const inputClass =
    'min-h-[42px] w-full px-3 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/35 focus:border-sky-500';

  const renderField = (key: string, prop: JsonSchemaProperty) => {
    const isRequired = requiredSet.has(key);
    const translation = hbase && Object.prototype.hasOwnProperty.call(hbaseLabels, key) ? hbaseLabels[key as keyof typeof hbaseLabels] : undefined;
    const label = translation ? t(translation) : prop.title || key;
    const fieldId = testIdPrefix + '-' + key;
    const help = hbase && translation ? (
      key === 'zkQuorum' ? t('ux.zkList') :
      key === 'authMode' ? t('ux.hbExperimental') :
      key === 'krb5ConfPath' ? t('ux.krbRestriction') :
      key === 'webUiUrl' ? t('ux.webRestriction') :
      prop.minimum !== undefined && prop.maximum !== undefined ? prop.minimum + ' – ' + prop.maximum : null
    ) : prop.description;
    const rawVal = values[key];
    const hasExperimentalNote = Boolean(
      prop.description && prop.description.toLowerCase().includes('experimental') &&
        (!hbase || key !== 'authMode' || rawVal === 'KERBEROS'),
    );
    const hasStoredMask =
      isSecret && storedSecretSet.has(key) && rawVal === SECRET_MASK && !replacingSecretKeys[key];

    // 1. Boolean toggle
    if (prop.type === 'boolean') {
      const checked = rawVal !== undefined ? Boolean(rawVal) : Boolean(prop.default);
      return (
        <div
          key={key}
          className="sm:col-span-2 rounded-xl bg-white/85 dark:bg-slate-900/70 border border-slate-200/80 dark:border-slate-800 px-3.5 py-2.5 flex items-center justify-between gap-3"
        >
          <div className="min-w-0">
            <div className="text-[13px] font-semibold text-slate-800 dark:text-slate-100 flex items-center gap-1.5 flex-wrap">
              <span>{label}</span>
              <span className="text-[11px] font-mono text-slate-400">({key})</span>
              {hasExperimentalNote && (
                <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10px] font-semibold bg-amber-50 text-amber-700 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30">
                  <FlaskConical className="w-3 h-3" />
                  {t('badge.experimental')}
                </span>
              )}
            </div>
            {help && (
              <p className="text-xs text-slate-500 dark:text-slate-400 mt-0.5 break-words">{help}</p>
            )}
          </div>
          <input
            type="checkbox"
            checked={checked}
            onChange={(e) => updateField(key, e.target.checked)}
            id={fieldId} aria-label={label} data-testid={fieldId}
            className="w-4 h-4 rounded border-slate-300 dark:border-slate-600 accent-sky-500 shrink-0 cursor-pointer"
          />
        </div>
      );
    }

    // 2. Enum dropdown
    if (Array.isArray(prop.enum) && prop.enum.length > 0) {
      const strVal =
        rawVal !== undefined && rawVal !== null
          ? String(rawVal)
          : prop.default !== undefined
            ? String(prop.default)
            : '';
      return (
        <div key={key} className="space-y-1">
          <label htmlFor={fieldId} className="flex items-center gap-1.5 flex-wrap text-[13px] font-medium text-slate-700 dark:text-slate-200">
            <span>{label}</span>
            {isRequired ? (
              <span className="text-rose-500 font-bold">*</span>
            ) : (
              <span className="text-[11px] text-slate-400">({t('admin.schemaOptional')})</span>
            )}
            {hasExperimentalNote && (
              <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10px] font-semibold bg-amber-50 text-amber-700 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30">
                <FlaskConical className="w-3 h-3" />
                {t('badge.experimental')}
              </span>
            )}
          </label>
          <select
            required={isRequired}
            value={strVal}
            onChange={(e) => updateField(key, e.target.value)}
            id={fieldId} aria-label={label} data-testid={fieldId}
            className={`${inputClass} font-mono`}
          >
            {!isRequired && prop.default === undefined && <option value="">— {t('admin.schemaOptional')} —</option>}
            {prop.enum.map((opt) => (
              <option key={opt} value={opt}>
                {opt}
                {EXPERIMENTAL_ENUM_VALUES.has(opt) ? ` [${t('badge.experimental')}]` : ''}
              </option>
            ))}
          </select>
          {help && (
            <p className="text-[11px] text-slate-500 dark:text-slate-400 leading-snug break-words">
              {help}
            </p>
          )}
        </div>
      );
    }

    // 3. Array (tag/chip list)
    if (prop.type === 'array') {
      const list = Array.isArray(rawVal) ? rawVal.map(String) : [];
      return (
        <div key={key} className="sm:col-span-2 space-y-1.5">
          <label htmlFor={fieldId} className="flex items-center gap-1.5 flex-wrap text-[13px] font-medium text-slate-700 dark:text-slate-200">
            <span>{label}</span>
            <span className="text-[11px] font-mono text-slate-400">({key})</span>
            {isRequired && <span className="text-rose-500 font-bold">*</span>}
          </label>
          {help && (
            <p className="text-[11px] text-slate-500 dark:text-slate-400 leading-snug break-words">
              {help}
            </p>
          )}
          {list.length > 0 && (
            <div className="flex flex-wrap gap-1.5">
              {list.map((item) => (
                <span
                  key={item}
                  className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg bg-sky-50 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35 text-xs font-mono"
                >
                  <span>{item}</span>
                  <button
                    type="button"
                    onClick={() => removeArrayItem(key, item)}
                    className="hover:text-rose-500"
                    aria-label={t('common.delete')}
                  >
                    <X className="w-3.5 h-3.5" />
                  </button>
                </span>
              ))}
            </div>
          )}
          <div className="flex gap-2">
            <input
              type="text"
              value={arrayDrafts[key] || ''}
              onChange={(e) => setArrayDrafts((prev) => ({ ...prev, [key]: e.target.value }))}
              onKeyDown={(e) => {
                if (e.key === 'Enter') {
                  e.preventDefault();
                  addArrayItem(key);
                }
              }}
              placeholder={prop.items?.pattern ? 'host:port' : key}
              id={fieldId} aria-label={label} data-testid={fieldId}
              className={`${inputClass} font-mono flex-1 min-w-0`}
            />
            <button
              type="button"
              onClick={() => addArrayItem(key)}
              className="min-h-[42px] px-3.5 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:border-slate-700 dark:text-cyan-300 text-xs font-semibold inline-flex items-center gap-1 shrink-0"
            >
              <Plus className="w-3.5 h-3.5" />
              <span>{t('admin.schemaAddItem')}</span>
            </button>
          </div>
        </div>
      );
    }

    // 4. Integer / Number
    if (prop.type === 'integer' || prop.type === 'number') {
      const numVal = rawVal !== undefined && rawVal !== null ? String(rawVal) : '';
      return (
        <div key={key} className="space-y-1">
          <label htmlFor={fieldId} className="flex items-center gap-1.5 flex-wrap text-[13px] font-medium text-slate-700 dark:text-slate-200">
            <span>{label}</span>
            {isRequired ? (
              <span className="text-rose-500 font-bold">*</span>
            ) : (
              <span className="text-[11px] text-slate-400">({t('admin.schemaOptional')})</span>
            )}
          </label>
          <input
            type="number"
            required={isRequired}
            min={prop.minimum}
            max={prop.maximum}
            value={numVal}
            onChange={(e) => {
              const v = e.target.value;
              updateField(key, v === '' ? '' : Number(v));
            }}
            placeholder={prop.default !== undefined ? String(prop.default) : key}
            id={fieldId} aria-label={label} data-testid={fieldId}
            className={`${inputClass} font-mono`}
          />
          {help && (
            <p className="text-[11px] text-slate-500 dark:text-slate-400 leading-snug break-words">
              {help}
            </p>
          )}
        </div>
      );
    }

    // 5. Multi-line PEM / Base64 textarea (especially in secretSchema)
    if (prop.format === 'textarea') {
      return (
        <div key={key} className="sm:col-span-2 space-y-1.5">
          <div className="flex items-center justify-between gap-2 flex-wrap">
            <label htmlFor={fieldId} className="flex items-center gap-1.5 flex-wrap text-[13px] font-medium text-slate-700 dark:text-slate-200">
              {isSecret && <KeyRound className="w-3.5 h-3.5 text-amber-500 shrink-0" />}
              <span>{label}</span>
              <span className="text-[11px] font-mono text-slate-400">({key})</span>
              {hasExperimentalNote && (
                <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10px] font-semibold bg-amber-50 text-amber-700 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30">
                  <FlaskConical className="w-3 h-3" />
                  {t('badge.experimental')}
                </span>
              )}
            </label>
            {isSecret && storedSecretSet.has(key) && replacingSecretKeys[key] && (
              <button
                type="button"
                onClick={() => restoreStoredSecret(key)}
                className="text-xs font-medium text-sky-600 dark:text-cyan-300 hover:underline inline-flex items-center gap-1"
              >
                <RotateCcw className="w-3 h-3" />
                <span>{t('admin.secretKeepBtn')}</span>
              </button>
            )}
          </div>

          {hasStoredMask ? (
            <div className="rounded-xl bg-emerald-50/80 dark:bg-emerald-500/10 border border-emerald-200 dark:border-emerald-500/30 px-3.5 py-2.5 flex flex-wrap items-center justify-between gap-2">
              <div className="inline-flex items-center gap-2 text-xs font-mono text-emerald-800 dark:text-emerald-300">
                <Lock className="w-3.5 h-3.5 shrink-0" />
                <span>{t('admin.secretConfiguredBadge')}</span>
              </div>
              <button
                type="button"
                onClick={() => beginReplaceSecret(key)}
                data-testid={`${testIdPrefix}-replace-${key}`}
                className="min-h-[32px] px-3 rounded-lg bg-white dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-semibold text-slate-700 dark:text-slate-200 hover:border-sky-400 transition"
              >
                {t('admin.secretReplaceBtn')}
              </button>
            </div>
          ) : (
            <textarea
              rows={3}
              required={isRequired}
              value={typeof rawVal === 'string' ? rawVal : ''}
              onChange={(e) => updateField(key, e.target.value)}
              placeholder={isSecret ? '-----BEGIN CERTIFICATE----- / Base64...' : key}
              id={fieldId} aria-label={label} data-testid={fieldId}
              className="w-full p-3 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/35"
            />
          )}

          {help && (
            <p className="text-[11px] text-slate-500 dark:text-slate-400 leading-snug break-words">
              {help}
            </p>
          )}
        </div>
      );
    }

    // 6. Standard String or Masked Password field
    const isPasswordInput = isSecret || prop.format === 'password';
    const strVal = rawVal !== undefined && rawVal !== null ? String(rawVal) : '';
    const isRevealed = Boolean(revealedKeys[key]);

    return (
      <div key={key} className="space-y-1">
        <label htmlFor={fieldId} className="flex items-center gap-1.5 flex-wrap text-[13px] font-medium text-slate-700 dark:text-slate-200">
          {isSecret && <Lock className="w-3.5 h-3.5 text-amber-500 shrink-0" />}
          <span>{label}</span>
          {isRequired ? (
            <span className="text-rose-500 font-bold">*</span>
          ) : (
            <span className="text-[11px] text-slate-400">({t('admin.schemaOptional')})</span>
          )}
          {hasExperimentalNote && (
            <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10px] font-semibold bg-amber-50 text-amber-700 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30">
              <FlaskConical className="w-3 h-3" />
              {t('badge.experimental')}
            </span>
          )}
        </label>
        <div className="relative">
          <input
            type={isPasswordInput && !isRevealed ? 'password' : 'text'}
            required={isRequired}
            minLength={prop.minLength}
            maxLength={prop.maxLength}
            value={strVal}
            onChange={(e) => updateField(key, e.target.value)}
            placeholder={
              prop.default !== undefined ? String(prop.default) : isSecret ? SECRET_MASK : translation ? undefined : key
            }
            id={fieldId} aria-label={label} data-testid={fieldId}
            className={`${inputClass} font-mono ${isPasswordInput ? 'pr-10' : ''}`}
          />
          {isPasswordInput && (
            <button
              type="button"
              onClick={() => toggleReveal(key)}
              aria-label={isRevealed ? t('auth.hidePassword') : t('auth.showPassword')}
              className="absolute right-2 top-1/2 -translate-y-1/2 w-8 h-8 rounded-lg text-slate-400 hover:text-slate-700 dark:hover:text-slate-200 flex items-center justify-center"
            >
              {isRevealed ? <EyeOff className="w-4 h-4" /> : <Eye className="w-4 h-4" />}
            </button>
          )}
        </div>
        {isSecret && storedSecretSet.has(key) && strVal === SECRET_MASK && (
          <p className="text-[11px] text-emerald-700 dark:text-emerald-300 font-medium">
            {t('admin.secretPreservedHint')}
          </p>
        )}
        {help && (
          <p className="text-[11px] text-slate-500 dark:text-slate-400 leading-snug break-words">
            {help}
          </p>
        )}
      </div>
    );
  };

  const primaryKeys = ['zkQuorum','zkPort','znodeParent','authMode'];
  const basic = entries.filter(([key]) => !hbase || isSecret || requiredSet.has(key) || primaryKeys.includes(key));
  if (clusterKind) basic.sort(([a],[b]) => Number(requiredSet.has(b)) - Number(requiredSet.has(a))
    || (hbase ? primaryKeys.indexOf(a) - primaryKeys.indexOf(b) : 0));
  const advanced = entries.filter(entry => !basic.includes(entry));

  return (
    <div className="space-y-3">
      {!hbase && schema?.description && (
        <p className="text-xs text-slate-500 dark:text-slate-400 leading-relaxed">{schema.description}</p>
      )}
      <div className="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
        {basic.map(([key, prop]) => renderField(key, prop))}
      </div>
      {!!advanced.length && <details className="cluster-options" open={values.authMode === 'KERBEROS' || undefined}
        onInvalidCapture={event=>{event.currentTarget.open=true}}>
        <summary>{t('ux.moreConnection')} · {t('badge.experimental')} Kerberos</summary>
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
          {advanced.map(([key,prop]) => renderField(key,prop))}
        </div>
      </details>}
      {hbase && <details className="cluster-options" data-testid={testIdPrefix+'-reference'}>
        <summary>{t('ux.fieldDocs')}</summary>
        <p>{schema?.description}</p>
        <dl>{entries.map(([key, prop]) => <div key={key}>
          <dt>{key} · {prop.title}</dt>
          <dd>{prop.description} {prop.pattern && <code>{prop.pattern}</code>}</dd>
        </div>)}</dl>
      </details>}
    </div>
  );
};
