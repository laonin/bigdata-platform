import React from 'react';
import { Sun, Moon } from 'lucide-react';
import { useTheme } from '../theme/ThemeContext';
import { useI18n } from '../i18n/I18nContext';

interface ThemeToggleProps {
  compact?: boolean;
  className?: string;
}

/**
 * Prominent animated segmented pill toggle for Day (Light) / Night (Dark) mode.
 */
export const ThemeToggle: React.FC<ThemeToggleProps> = ({ compact = false, className = '' }) => {
  const { isDark, setTheme } = useTheme();
  const { t } = useI18n();

  return (
    <div
      role="group"
      aria-label={isDark ? t('theme.switchToDay') : t('theme.switchToNight')}
      data-testid="theme-toggle"
      className={`inline-flex items-center p-1 rounded-full bg-slate-200/80 dark:bg-slate-800/90 border border-slate-300/70 dark:border-slate-700/80 shadow-inner ${className}`}
    >
      <button
        type="button"
        onClick={() => setTheme('light')}
        aria-pressed={!isDark}
        aria-label={t('theme.switchToDay')}
        data-testid="theme-btn-light"
        className={`inline-flex items-center justify-center gap-1.5 rounded-full font-medium transition-all duration-200 ${
          compact ? 'min-h-[32px] px-2.5 text-xs' : 'min-h-[32px] px-3 text-xs'
        } ${
          !isDark
            ? 'bg-white text-amber-600 shadow-sm ring-1 ring-amber-400/30'
            : 'text-slate-400 hover:text-slate-200'
        }`}
      >
        <Sun className={`w-3.5 h-3.5 shrink-0 ${!isDark ? 'text-amber-500' : ''}`} />
        {!compact && <span>{t('theme.day')}</span>}
      </button>
      <button
        type="button"
        onClick={() => setTheme('dark')}
        aria-pressed={isDark}
        aria-label={t('theme.switchToNight')}
        data-testid="theme-btn-dark"
        className={`inline-flex items-center justify-center gap-1.5 rounded-full font-medium transition-all duration-200 ${
          compact ? 'min-h-[32px] px-2.5 text-xs' : 'min-h-[32px] px-3 text-xs'
        } ${
          isDark
            ? 'bg-gradient-to-r from-sky-500/90 to-indigo-500/90 text-white shadow-sm'
            : 'text-slate-500 hover:text-slate-800'
        }`}
      >
        <Moon className="w-3.5 h-3.5 shrink-0" />
        {!compact && <span>{t('theme.night')}</span>}
      </button>
    </div>
  );
};
