import type { Locale } from '../i18n/I18nContext';

export const fontKey = 'bdp.console.typography.v1';
export const interfaces = {
  tc: 'Noto Sans TC', sc: 'Noto Sans SC', jp: 'Noto Sans JP',
  jheng: 'Microsoft JhengHei', yahei: 'Microsoft YaHei', deng: 'DengXian',
  segoe: 'Segoe UI',
};
export const editors = { consolas: 'Consolas', cascadia: 'Cascadia Mono', courier: 'Courier New', menlo: 'Menlo' };
export type Fonts = { ui: 'auto' | keyof typeof interfaces; code: 'auto' | keyof typeof editors };
export const automatic: Fonts = {ui:'auto', code:'auto'};
export function readFonts(raw: string | null): Fonts {
  try {
    const prefs = JSON.parse(raw ?? '{}');
    return {
      ui: typeof prefs?.ui === 'string' && Object.prototype.hasOwnProperty.call(interfaces,prefs.ui) ? prefs.ui : 'auto',
      code: typeof prefs?.code === 'string' && Object.prototype.hasOwnProperty.call(editors,prefs.code) ? prefs.code : 'auto',
    };
  } catch { return automatic; }
}

export function stacks({ui,code}: Fonts, locale: Locale) {
  const cjk = {
    'zh-TW': '"Noto Sans TC", "Microsoft JhengHei", "PingFang TC"',
    'zh-CN': '"Noto Sans SC", "Microsoft YaHei", "PingFang SC"',
    ja: '"Noto Sans JP", "Yu Gothic UI", "Hiragino Sans"',
    en: '"Noto Sans TC", "Microsoft JhengHei", "Noto Sans JP"',
  }[locale];
  return {
    ui: (ui === 'auto' ? '' : '"'+interfaces[ui]+'", ') + '"Segoe UI", '+cjk+', system-ui, sans-serif',
    code: (code === 'auto' ? '' : '"'+editors[code]+'", ') + 'ui-monospace, Consolas, "Cascadia Mono", Menlo, "Liberation Mono", "DejaVu Sans Mono", monospace',
  };
}
