import React, { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import { zhTW, type TranslationKey } from './locales/zhTW';
import { zhCN } from './locales/zhCN';
import { ja } from './locales/ja';
import { en } from './locales/en';

export type Locale = 'zh-TW' | 'zh-CN' | 'ja' | 'en';

export const LOCALE_STORAGE_KEY = 'bdp.console.locale';

export const LOCALE_OPTIONS: Array<{ code: Locale; label: string; shortLabel: string; htmlLang: string }> = [
  { code: 'zh-TW', label: '繁體中文', shortLabel: '繁中', htmlLang: 'zh-Hant-TW' },
  { code: 'zh-CN', label: '简体中文', shortLabel: '简中', htmlLang: 'zh-Hans-CN' },
  { code: 'ja', label: '日本語', shortLabel: '日本語', htmlLang: 'ja' },
  { code: 'en', label: 'English', shortLabel: 'EN', htmlLang: 'en' },
];

const DICTIONARIES: Record<Locale, Record<TranslationKey, string>> = {
  'zh-TW': zhTW,
  'zh-CN': zhCN,
  ja,
  en,
};

function resolveInitialLocale(): Locale {
  try {
    const saved = window.localStorage.getItem(LOCALE_STORAGE_KEY);
    if (saved === 'zh-TW' || saved === 'zh-CN' || saved === 'ja' || saved === 'en') {
      return saved;
    }
  } catch {
    // ignore storage restrictions
  }
  return 'zh-TW';
}

export interface I18nContextValue {
  locale: Locale;
  setLocale: (next: Locale) => void;
  t: (key: TranslationKey, vars?: Record<string, string | number>) => string;
  formatNumber: (value: number | string | null | undefined, options?: Intl.NumberFormatOptions) => string;
  formatDateTime: (value: number | string | Date | null | undefined) => string;
  formatTime: (value: number | string | Date | null | undefined) => string;
}

const I18nContext = createContext<I18nContextValue | null>(null);

export const I18nProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [locale, setLocaleState] = useState<Locale>(resolveInitialLocale);

  const setLocale = useCallback((next: Locale) => {
    setLocaleState(next);
    try {
      window.localStorage.setItem(LOCALE_STORAGE_KEY, next);
    } catch {
      // ignore storage errors
    }
  }, []);

  const t = useCallback(
    (key: TranslationKey, vars?: Record<string, string | number>) => {
      const dict = DICTIONARIES[locale] || zhTW;
      let template = dict[key] ?? zhTW[key] ?? key;
      if (vars) {
        for (const [k, v] of Object.entries(vars)) {
          template = template.replace(new RegExp(`\\{${k}\\}`, 'g'), String(v));
        }
      }
      return template;
    },
    [locale],
  );

  useEffect(() => {
    const meta = LOCALE_OPTIONS.find((o) => o.code === locale);
    document.documentElement.lang = meta?.htmlLang || locale;
  }, [locale]);

  const formatNumber = useCallback(
    (value: number | string | null | undefined, options?: Intl.NumberFormatOptions) => {
      if (value === null || value === undefined || value === '') return '—';
      const num = typeof value === 'number' ? value : Number(value);
      if (!Number.isFinite(num)) return String(value);
      return new Intl.NumberFormat(locale, options).format(num);
    },
    [locale],
  );

  const formatDateTime = useCallback(
    (value: number | string | Date | null | undefined) => {
      if (value === null || value === undefined || value === '') return '—';
      const date = value instanceof Date ? value : new Date(value);
      if (Number.isNaN(date.getTime())) return '—';
      return new Intl.DateTimeFormat(locale, {
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
        hour12: false,
      }).format(date);
    },
    [locale],
  );

  const formatTime = useCallback(
    (value: number | string | Date | null | undefined) => {
      if (value === null || value === undefined || value === '') return '—';
      const date = value instanceof Date ? value : new Date(value);
      if (Number.isNaN(date.getTime())) return '—';
      return new Intl.DateTimeFormat(locale, {
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
        hour12: false,
      }).format(date);
    },
    [locale],
  );

  const value = useMemo(
    () => ({ locale, setLocale, t, formatNumber, formatDateTime, formatTime }),
    [locale, setLocale, t, formatNumber, formatDateTime, formatTime],
  );

  return <I18nContext.Provider value={value}>{children}</I18nContext.Provider>;
};

export function useI18n(): I18nContextValue {
  const ctx = useContext(I18nContext);
  if (!ctx) {
    throw new Error('useI18n must be used within I18nProvider');
  }
  return ctx;
}

export type { TranslationKey };
