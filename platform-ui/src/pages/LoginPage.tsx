import React, { useState } from 'react';
import {
  AlertTriangle,
  Eye,
  EyeOff,
  Globe,
  KeyRound,
  Layers,
  Loader2,
  Lock,
  ShieldCheck,
  User,
} from 'lucide-react';
import { bdpApi } from '../api/client';
import type { AuthUser } from '../types/api';
import { ThemeToggle } from '../components/ThemeToggle';
import { LOCALE_OPTIONS, useI18n, type Locale } from '../i18n/I18nContext';

interface LoginPageProps {
  sessionExpiredNotice?: boolean;
  onLoginSuccess: (user: AuthUser) => void;
}

export const LoginPage: React.FC<LoginPageProps> = ({ sessionExpiredNotice = false, onLoginSuccess }) => {
  const { locale, setLocale, t } = useI18n();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const cleanUser = username.trim();
    if (!cleanUser || !password) return;

    setSubmitting(true);
    setErrorMsg(null);
    try {
      const user = await bdpApi.login({ username: cleanUser, password });
      onLoginSuccess(user);
    } catch (err) {
      const msg = err instanceof Error && err.message ? err.message : t('auth.loginFailed');
      setErrorMsg(msg);
    } finally {
      setSubmitting(false);
    }
  };

  const inputClass =
    'min-h-[46px] w-full pl-10 pr-11 rounded-xl bg-white dark:bg-slate-950/80 border border-slate-300/85 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/35 focus:border-sky-500 transition';

  return (
    <div
      data-testid="login-page"
      className="min-h-screen app-canvas text-slate-900 dark:text-slate-100 flex flex-col justify-between overflow-x-clip px-4 py-5 sm:px-6"
    >
      {/* Top Bar: Brand Mini + Day/Night + 4-Language Switcher */}
      <header className="w-full max-w-5xl mx-auto flex items-center justify-between gap-2">
        <div className="flex items-center gap-2.5 min-w-0">
          <span className="w-9 h-9 rounded-xl bg-gradient-to-br from-sky-500 via-indigo-500 to-cyan-400 flex items-center justify-center text-white shadow-md shadow-sky-500/25 shrink-0">
            <Layers className="w-5 h-5" />
          </span>
          <div className="min-w-0">
            <div className="text-sm font-bold tracking-tight text-slate-900 dark:text-white truncate">
              {t('app.title')}
            </div>
            <div className="text-[10px] font-mono uppercase tracking-[0.04em] text-sky-600 dark:text-cyan-400 truncate">
              {t('app.subtitle')}
            </div>
          </div>
        </div>

        <div className="flex items-center gap-1.5 sm:gap-2 shrink-0">
          <ThemeToggle compact className="sm:hidden" />
          <ThemeToggle className="hidden sm:inline-flex" />

          <label className="relative inline-flex items-center">
            <Globe className="w-3.5 h-3.5 text-slate-500 dark:text-slate-400 pointer-events-none absolute left-2.5" />
            <select
              aria-label={t('app.language')}
              data-testid="login-locale-selector"
              value={locale}
              onChange={(e) => setLocale(e.target.value as Locale)}
              className="min-h-[36px] pl-8 pr-2.5 py-1 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500/30 cursor-pointer"
            >
              {LOCALE_OPTIONS.map((opt) => (
                <option
                  key={opt.code}
                  value={opt.code}
                  className="bg-white dark:bg-slate-900 text-slate-900 dark:text-slate-100"
                >
                  {opt.label}
                </option>
              ))}
            </select>
          </label>
        </div>
      </header>

      {/* Center Login Card */}
      <main className="w-full max-w-md mx-auto my-8">
        <div className="surface-card rounded-3xl overflow-hidden shadow-2xl border border-slate-200/90 dark:border-slate-700/80">
          <div className="h-1.5 bg-gradient-to-r from-sky-500 via-indigo-500 to-emerald-400" />

          <div className="p-6 sm:p-8 space-y-6">
            {/* Title & Security Chip */}
            <div className="text-center space-y-2.5">
              <div className="inline-flex items-center gap-1.5 px-3 py-1 rounded-full text-[11px] font-mono font-semibold bg-sky-50 text-sky-700 border border-sky-200/90 dark:bg-cyan-500/10 dark:text-cyan-300 dark:border-cyan-500/30">
                <ShieldCheck className="w-3.5 h-3.5 shrink-0" />
                <span>{t('auth.securityBadge')}</span>
              </div>
              <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-slate-900 dark:text-white">
                {t('auth.signInTitle')}
              </h1>
              <p className="text-xs sm:text-sm text-slate-500 dark:text-slate-400 leading-relaxed">
                {t('auth.signInSubtitle')}
              </p>
            </div>

            {/* Session Expired Info Alert */}
            {sessionExpiredNotice && !errorMsg && (
              <div
                role="status"
                className="rounded-2xl bg-amber-50 dark:bg-amber-500/10 border border-amber-300/80 dark:border-amber-500/35 px-3.5 py-3 flex items-start gap-2.5 text-xs sm:text-[13px] text-amber-900 dark:text-amber-200"
              >
                <Lock className="w-4 h-4 text-amber-600 dark:text-amber-400 shrink-0 mt-0.5" />
                <span className="leading-snug break-words">{t('auth.sessionExpired')}</span>
              </div>
            )}

            {/* Login Error Alert */}
            {errorMsg && (
              <div
                role="alert"
                data-testid="login-error-alert"
                className="rounded-2xl bg-rose-50 dark:bg-rose-500/15 border border-rose-300/80 dark:border-rose-500/40 px-3.5 py-3 flex items-start gap-2.5 text-xs sm:text-[13px] text-rose-900 dark:text-rose-200"
              >
                <AlertTriangle className="w-4 h-4 text-rose-600 dark:text-rose-400 shrink-0 mt-0.5" />
                <div className="min-w-0">
                  <div className="font-semibold">{t('auth.loginFailed')}</div>
                  <div className="text-xs opacity-90 mt-0.5 break-words font-mono">{errorMsg}</div>
                </div>
              </div>
            )}

            {/* Credentials Form */}
            <form onSubmit={handleSubmit} className="space-y-4">
              <div>
                <label
                  htmlFor="bdp-login-username"
                  className="block text-[13px] font-semibold text-slate-700 dark:text-slate-300 mb-1.5"
                >
                  {t('auth.username')}
                </label>
                <div className="relative">
                  <User className="w-4 h-4 text-slate-400 pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2" />
                  <input
                    id="bdp-login-username"
                    type="text"
                    required
                    autoFocus
                    autoComplete="username"
                    value={username}
                    onChange={(e) => setUsername(e.target.value)}
                    placeholder={t('auth.usernamePlaceholder')}
                    data-testid="login-username-input"
                    className={inputClass}
                  />
                </div>
              </div>

              <div>
                <label
                  htmlFor="bdp-login-password"
                  className="block text-[13px] font-semibold text-slate-700 dark:text-slate-300 mb-1.5"
                >
                  {t('auth.password')}
                </label>
                <div className="relative">
                  <KeyRound className="w-4 h-4 text-slate-400 pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2" />
                  <input
                    id="bdp-login-password"
                    type={showPassword ? 'text' : 'password'}
                    required
                    autoComplete="current-password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    placeholder={t('auth.passwordPlaceholder')}
                    data-testid="login-password-input"
                    className={inputClass}
                  />
                  <button
                    type="button"
                    onClick={() => setShowPassword((prev) => !prev)}
                    aria-label={showPassword ? t('auth.hidePassword') : t('auth.showPassword')}
                    className="absolute right-2 top-1/2 -translate-y-1/2 w-8 h-8 rounded-lg text-slate-400 hover:text-slate-700 dark:hover:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center transition"
                  >
                    {showPassword ? <EyeOff className="w-4 h-4" /> : <Eye className="w-4 h-4" />}
                  </button>
                </div>
              </div>

              <button
                type="submit"
                disabled={submitting || !username.trim() || !password}
                data-testid="login-submit-btn"
                className="w-full min-h-[48px] px-5 rounded-xl bg-gradient-to-r from-sky-500 via-indigo-500 to-cyan-500 hover:from-sky-400 hover:to-cyan-400 text-white text-sm font-semibold inline-flex items-center justify-center gap-2 shadow-lg shadow-sky-500/25 transition disabled:opacity-60"
              >
                {submitting ? (
                  <>
                    <Loader2 className="w-4 h-4 animate-spin" />
                    <span>{t('auth.signingIn')}</span>
                  </>
                ) : (
                  <>
                    <Lock className="w-4 h-4" />
                    <span>{t('auth.signInBtn')}</span>
                  </>
                )}
              </button>
            </form>
          </div>
        </div>
      </main>

      {/* Footer Stack Strip */}
      <footer className="w-full max-w-5xl mx-auto text-center text-[11px] font-mono text-slate-500 dark:text-slate-400">
        Kafka · HBase · Flink · Doris · Multi-Environment RBAC Control Plane
      </footer>
    </div>
  );
};
