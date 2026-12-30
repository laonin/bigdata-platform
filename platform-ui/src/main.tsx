import React from 'react';
import ReactDOM from 'react-dom/client';
import App from './App';
import { I18nProvider } from './i18n/I18nContext';
import { ThemeProvider } from './theme/ThemeContext';
import { FontProvider } from './theme/FontSettings';
import './components/AiWithdrawalReview.css';
import './index.css';
import './workbench.css';
import './pages/JobDiagnostic.css';
import './theme/typography.css';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <ThemeProvider>
      <I18nProvider>
        <FontProvider><App /></FontProvider>
      </I18nProvider>
    </ThemeProvider>
  </React.StrictMode>,
);
