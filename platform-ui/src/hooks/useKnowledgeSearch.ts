import { useLayoutEffect, useRef, useState } from 'react';
import { bdpApi } from '../api/client';
import type { FeatureKnowledgeItem } from '../types/api';

type Search = { query: string; status: string; debounce: boolean };
type Result =
  | { phase: 'loading' }
  | { phase: 'error' }
  | { phase: 'ready'; items: FeatureKnowledgeItem[] };

const initial: Search = { query: '', status: 'ALL', debounce: false };

export function useKnowledgeSearch(active: boolean) {
  const [search, setSearch] = useState(initial);
  const [result, setResult] = useState<Result>({ phase: 'loading' });
  const wasActive = useRef(false);

  // Retire the previous read at commit, before painting the new filters or waiting for debounce.
  useLayoutEffect(() => {
    const delay = wasActive.current && search.debounce;
    wasActive.current = active;
    if (!active) return;
    let current = true;
    setResult({ phase: 'loading' });
    const read = async () => {
      try {
        const status = search.status === 'ALL' ? undefined : Number(search.status);
        const items = await bdpApi.searchFeatureKnowledge(search.query.trim(), status);
        if (!current) return;
        const valid = Array.isArray(items) && items.every(item =>
          typeof item?.featureCode === 'string' && item.featureCode.trim() &&
          (item.dimensions == null || Array.isArray(item.dimensions)) &&
          (item.filterConditions == null || Array.isArray(item.filterConditions)));
        setResult(valid ? { phase: 'ready', items } : { phase: 'error' });
      } catch {
        if (current) setResult({ phase: 'error' });
      }
    };
    let timer: number | undefined;
    if (delay) timer = window.setTimeout(read, 220);
    else void read();
    return () => {
      current = false;
      if (timer !== undefined) window.clearTimeout(timer);
    };
  }, [active, search]);

  return {
    query: search.query,
    status: search.status,
    filtered: Boolean(search.query.trim()) || search.status !== 'ALL',
    result,
    setQuery: (query: string) => setSearch(prev => ({ ...prev, query, debounce: !!query.trim() })),
    setStatus: (status: string) => setSearch(prev => ({ ...prev, status, debounce: false })),
    clear: () => setSearch(initial),
    // Async rebuild handlers can hold an old callback. Only refresh the latest state.
    refresh: () => setSearch(prev => ({ ...prev, debounce: false })),
  };
}
