import React, { useRef, useState } from 'react';
import { Eye, EyeOff, Layers, Loader2 } from 'lucide-react';
import { ApiError, bdpApi } from '../api/client';
import type { AuthUser } from '../types/api';
import { ThemeToggle } from '../components/ThemeToggle';
import { FontButton } from '../theme/FontSettings';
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
  const [error, setError] = useState<'credentials'|'service'>();
  const [checked,setChecked]=useState(false);
  const account=useRef<HTMLInputElement>(null);
  const secret=useRef<HTMLInputElement>(null);
  const missingUser=checked && !username.trim();
  const missingPass=checked && !password;

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if(submitting)return;
    setChecked(true);
    if (!username.trim()) return account.current?.focus();
    if (!password) return secret.current?.focus();
    setSubmitting(true);
    setError(undefined);
    try {
      const user = await bdpApi.login({ username: username.trim(), password });
      onLoginSuccess(user);
    } catch (err) {
      const rejected=err instanceof ApiError && [400,401,403].includes(err.status ?? 0);
      setError(rejected?'credentials':'service');
      setShowPassword(false);
      if(rejected)secret.current?.select();
    } finally {
      setSubmitting(false);
    }
  };

  return <div className="sign-page" data-testid="login-page">
    <header>
      <div className="sign-brand"><Layers size={23} aria-hidden/>BDP</div>
      <FontButton compact/>
      <ThemeToggle compact/>
      <select aria-label={t('app.language')} data-testid="login-locale-selector" value={locale}
        onChange={e=>setLocale(e.target.value as Locale)}>
        {LOCALE_OPTIONS.map(opt=><option key={opt.code} value={opt.code}>{opt.label}</option>)}
      </select>
    </header>
    <main>
      <h1>{t('auth.signInTitle')}</h1>
      {sessionExpiredNotice && !error && <p role="status">{t('auth.sessionExpired')}</p>}
      <form onSubmit={handleSubmit} noValidate aria-busy={submitting}>
        <label htmlFor="bdp-login-username">{t('auth.username')}</label>
        <input id="bdp-login-username" ref={account} type="text" required autoFocus autoComplete="username"
          autoCapitalize="none" spellCheck={false} value={username} readOnly={submitting}
          onChange={e=>{setUsername(e.target.value);setError(undefined);}}
          aria-invalid={missingUser} aria-describedby={missingUser?'missing-account':undefined}
          data-testid="login-username-input"/>
        {missingUser && <p role="alert" id="missing-account">{t('auth.usernamePlaceholder')}</p>}
        <label htmlFor="bdp-login-password">{t('auth.password')}</label>
        <div className="sign-password">
          <input id="bdp-login-password" ref={secret} type={showPassword?'text':'password'} required
            autoComplete="current-password" value={password} readOnly={submitting}
            onChange={e=>{setPassword(e.target.value);setError(undefined);}}
            aria-invalid={missingPass || error==='credentials'} aria-describedby={missingPass?'missing-password':error?'sign-error':undefined}
            data-testid="login-password-input"/>
          <button type="button" onClick={()=>setShowPassword(v=>!v)}
            aria-label={showPassword?t('auth.hidePassword'):t('auth.showPassword')}>
            {showPassword?<EyeOff size={18}/>:<Eye size={18}/>}
          </button>
        </div>
        {missingPass && <p role="alert" id="missing-password">{t('auth.passwordPlaceholder')}</p>}
        {error && <p role="alert" data-testid="login-error-alert" id="sign-error">
          {t(error==='credentials'?'auth.loginFailed':'ux.signUnavailable')}
        </p>}
        <button type="submit" className="type-primary" disabled={submitting} data-testid="login-submit-btn">
          {submitting && <Loader2 className="animate-spin" size={17}/>}
          {t(submitting?'auth.signingIn':'auth.signInBtn')}
        </button>
      </form>
    </main>
  </div>;
};
