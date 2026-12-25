import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(__dirname, '..');
const OUT_DIR = path.join(REPO_ROOT, 'platform-ui', 'verification-report');
const SHOT_DIR = path.join(OUT_DIR, 'screenshots');
fs.mkdirSync(SHOT_DIR, { recursive: true });

const PREVIEW_URL = process.env.BDP_PREVIEW_URL || 'http://127.0.0.1:18180';
const CDP_PORT = 19222;
const EDGE_PATHS = [
  'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
];
const BROWSER_BIN = EDGE_PATHS.find((p) => fs.existsSync(p));
if (!BROWSER_BIN) {
  throw new Error('No Chromium/Edge executable found on this machine.');
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

class CdpClient {
  constructor(wsUrl) {
    this.ws = new WebSocket(wsUrl);
    this.nextId = 1;
    this.pending = new Map();
    this.listeners = new Map();
  }

  async connect() {
    await new Promise((resolve, reject) => {
      this.ws.addEventListener('open', resolve, { once: true });
      this.ws.addEventListener('error', reject, { once: true });
    });
    this.ws.addEventListener('message', (evt) => {
      const msg = JSON.parse(String(evt.data));
      if (msg.id && this.pending.has(msg.id)) {
        const { resolve, reject } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) reject(new Error(`${msg.error.code}: ${msg.error.message}`));
        else resolve(msg.result);
      } else if (msg.method && this.listeners.has(msg.method)) {
        for (const fn of this.listeners.get(msg.method)) {
          Promise.resolve(fn(msg.params)).catch((e) => console.error('CDP listener error:', e));
        }
      }
    });
  }

  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }

  on(method, fn) {
    if (!this.listeners.has(method)) this.listeners.set(method, []);
    this.listeners.get(method).push(fn);
  }

  async eval(expression) {
    const res = await this.send('Runtime.evaluate', {
      expression,
      awaitPromise: true,
      returnByValue: true,
    });
    if (res.exceptionDetails) {
      throw new Error(`JS Eval error: ${res.exceptionDetails.text} ${JSON.stringify(res.exceptionDetails.exception || '')}`);
    }
    return res.result?.value;
  }

  async screenshot(filename) {
    const { data } = await this.send('Page.captureScreenshot', { format: 'png' });
    const fullPath = path.join(SHOT_DIR, filename);
    fs.writeFileSync(fullPath, Buffer.from(data, 'base64'));
    return fullPath;
  }

  close() {
    try {
      this.ws.close();
    } catch {
      // ignore
    }
  }
}

async function waitForCdp(port, retries = 40) {
  for (let i = 0; i < retries; i++) {
    try {
      const res = await fetch(`http://127.0.0.1:${port}/json/list`);
      if (res.ok) {
        const targets = await res.json();
        const page = targets.find((t) => t.type === 'page' && t.webSocketDebuggerUrl);
        if (page) return page.webSocketDebuggerUrl;
      }
    } catch {
      // retry
    }
    await sleep(250);
  }
  throw new Error('Timed out waiting for headless Edge CDP target.');
}

async function setViewport(cdp, width, height, mobile) {
  await cdp.send('Emulation.setDeviceMetricsOverride', {
    width,
    height,
    deviceScaleFactor: mobile ? 2 : 1,
    mobile,
  });
  if (mobile) {
    await cdp.send('Emulation.setUserAgentOverride', {
      userAgent:
        'Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1',
    });
  } else {
    await cdp.send('Emulation.setUserAgentOverride', {
      userAgent:
        'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0',
    });
  }
  await sleep(250);
}

async function navigateAndWait(cdp, url) {
  await cdp.send('Page.navigate', { url });
  await sleep(1000);
  for (let i = 0; i < 30; i++) {
    const ready = await cdp.eval(
      `document.readyState === 'complete' && Boolean(document.querySelector('[data-testid="component-row-kafka"]'))`,
    );
    if (ready) break;
    await sleep(250);
  }
  await sleep(350);
}

async function switchNav(cdp, tabId, mobile) {
  if (mobile) {
    await cdp.eval(`(() => {
      const el = document.querySelector('[data-testid="mobile-nav-${tabId}"]');
      if (!el) throw new Error('Missing mobile nav ${tabId}');
      el.click();
    })()`);
  } else {
    const idxMap = { ops: 0, datasources: 1, jobs: 2, features: 3 };
    const idx = idxMap[tabId];
    await cdp.eval(`(() => {
      const btns = Array.from(document.querySelectorAll('aside nav button'));
      if (!btns[${idx}]) throw new Error('Missing desktop nav index ${idx}');
      btns[${idx}].click();
    })()`);
  }
  await sleep(450);
}

async function measureLayout(cdp) {
  return cdp.eval(`(() => {
    const doc = document.documentElement;
    const main = document.querySelector('main');
    const mobileNav = document.querySelector('[data-testid="mobile-bottom-nav"]');
    const sidebar = document.querySelector('aside');
    const mobileNavVisible = mobileNav ? getComputedStyle(mobileNav).display !== 'none' : false;
    const sidebarVisible = sidebar ? getComputedStyle(sidebar).display !== 'none' : false;

    const buttons = Array.from(document.querySelectorAll('main button, [data-testid="mobile-bottom-nav"] button'))
      .filter((b) => {
        const st = getComputedStyle(b);
        const r = b.getBoundingClientRect();
        return st.display !== 'none' && st.visibility !== 'hidden' && r.width > 0 && r.height > 0;
      });
    const minButtonHeight = buttons.length ? Math.round(Math.min(...buttons.map((b) => b.getBoundingClientRect().height))) : 0;

    // Collect visible leaf text font sizes
    const leafSizes = [];
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    let node;
    while ((node = walker.nextNode())) {
      if (!node.textContent || !node.textContent.trim()) continue;
      const el = node.parentElement;
      if (!el) continue;
      const st = getComputedStyle(el);
      const r = el.getBoundingClientRect();
      if (st.display === 'none' || st.visibility === 'hidden' || r.width === 0 || r.height === 0) continue;
      leafSizes.push(parseFloat(st.fontSize));
    }
    const le12 = leafSizes.filter((s) => s <= 12.1).length;
    const ge14 = leafSizes.filter((s) => s >= 13.9).length;

    return {
      clientWidth: doc.clientWidth,
      scrollWidth: doc.scrollWidth,
      overflowX: doc.scrollWidth > doc.clientWidth,
      mainWidth: main ? Math.round(main.getBoundingClientRect().width) : 0,
      mobileNavVisible,
      sidebarVisible,
      minButtonHeight,
      leafTextCount: leafSizes.length,
      leafTextLe12: le12,
      leafTextGe14: ge14,
    };
  })()`);
}

async function run() {
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'bdp-edge-cdp-'));
  const proc = spawn(
    BROWSER_BIN,
    [
      '--headless=new',
      `--remote-debugging-port=${CDP_PORT}`,
      `--user-data-dir=${userDataDir}`,
      '--disable-gpu',
      '--no-first-run',
      '--no-default-browser-check',
      'about:blank',
    ],
    { stdio: 'ignore' },
  );

  const report = {
    previewUrl: PREVIEW_URL,
    browser: path.basename(BROWSER_BIN),
    executedAt: new Date().toISOString(),
    viewports: [],
    firstScreen390: null,
    mobileSingleRefresh390: null,
    sidebarCollapse1440: null,
    overlays390: null,
    i18n: null,
    liveQuery: null,
    remoteLocalOnlyLinks: null,
    mockedWriteAndStopConfirm: null,
    consoleErrors: [],
    screenshots: [],
    allPassed: true,
  };

  let cdp;
  try {
    const wsUrl = await waitForCdp(CDP_PORT);
    cdp = new CdpClient(wsUrl);
    await cdp.connect();
    await cdp.send('Page.enable');
    await cdp.send('Runtime.enable');
    await cdp.send('Network.enable');

    cdp.on('Runtime.exceptionThrown', (p) => {
      report.consoleErrors.push(p.exceptionDetails?.text || JSON.stringify(p));
    });

    // Clear any leftover localStorage before starting
    await navigateAndWait(cdp, PREVIEW_URL);
    await cdp.eval(`window.localStorage.clear()`);

    // 1. Multi-Viewport Matrix (320 / 390 / 430 / 768 / 1440) across ALL 4 pages
    const matrix = [
      { width: 320, height: 667, mobile: true },
      { width: 390, height: 844, mobile: true },
      { width: 430, height: 932, mobile: true },
      { width: 768, height: 1024, mobile: false },
      { width: 1440, height: 900, mobile: false },
    ];
    const pages = ['ops', 'datasources', 'jobs', 'features'];

    for (const vp of matrix) {
      await setViewport(cdp, vp.width, vp.height, vp.mobile);
      await navigateAndWait(cdp, PREVIEW_URL);

      for (const page of pages) {
        await switchNav(cdp, page, vp.mobile);
        const metrics = await measureLayout(cdp);
        const passed =
          !metrics.overflowX &&
          (vp.mobile ? metrics.mobileNavVisible && !metrics.sidebarVisible : !metrics.mobileNavVisible && metrics.sidebarVisible);
        if (!passed) report.allPassed = false;

        report.viewports.push({
          viewport: `${vp.width}x${vp.height}`,
          page,
          ...metrics,
          passed,
        });

        // Capture key screenshots
        if (
          vp.width === 390 ||
          vp.width === 1440 ||
          (page === 'ops' && (vp.width === 320 || vp.width === 430 || vp.width === 768))
        ) {
          const fname = `after-${page}-${vp.width}.png`;
          await cdp.screenshot(fname);
          report.screenshots.push(fname);
        }

        // First-screen & single-refresh-button check on 390x844 Ops
        if (vp.width === 390 && page === 'ops') {
          const fsCheck = await cdp.eval(`(() => {
            const types = ['kafka', 'hbase', 'flink', 'doris'];
            const rows = types.map((t) => {
              const el = document.querySelector('[data-testid="component-row-' + t + '"]');
              if (!el) return { type: t, found: false, inFirstScreen: false };
              const r = el.getBoundingClientRect();
              return { type: t, found: true, top: Math.round(r.top), bottom: Math.round(r.bottom), inFirstScreen: r.bottom <= 790 };
            });
            return { rows, allFourInFirstScreen: rows.every((r) => r.found && r.inFirstScreen) };
          })()`);
          report.firstScreen390 = fsCheck;
          if (!fsCheck.allFourInFirstScreen) report.allPassed = false;

          const refreshCheck = await cdp.eval(`(() => {
            const isVis = (el) => {
              if (!el) return false;
              const st = getComputedStyle(el);
              const r = el.getBoundingClientRect();
              return st.display !== 'none' && st.visibility !== 'hidden' && r.width > 0 && r.height > 0;
            };
            const headerBtn = document.querySelector('[data-testid="header-refresh-btn"]');
            const heroBtn = document.querySelector('[data-testid="ops-hero-refresh"]');
            const headerVisible = isVis(headerBtn);
            const heroVisible = isVis(heroBtn);
            const headerRect = headerBtn ? headerBtn.getBoundingClientRect() : null;
            return {
              headerVisible,
              heroVisible,
              headerHeight: headerRect ? Math.round(headerRect.height) : 0,
              passed: headerVisible && !heroVisible && headerRect && headerRect.height >= 44,
            };
          })()`);
          report.mobileSingleRefresh390 = refreshCheck;
          if (!refreshCheck.passed) report.allPassed = false;
        }

        // Desktop 1440 collapsed sidebar check
        if (vp.width === 1440 && page === 'ops') {
          await cdp.eval(`document.querySelector('aside button[aria-label]').click()`);
          await sleep(250);
          await cdp.screenshot('after-ops-1440-collapsed.png');
          report.screenshots.push('after-ops-1440-collapsed.png');
          const collapseCheck = await cdp.eval(`(() => {
            const aside = document.querySelector('aside');
            const w = Math.round(aside.getBoundingClientRect().width);
            const navText = Array.from(aside.querySelectorAll('nav button')).map((b) => b.innerText.trim()).filter(Boolean);
            return { collapsedWidth: w, visibleTextInCollapsedNav: navText, clean: w <= 80 && navText.length === 0 };
          })()`);
          await cdp.eval(`document.querySelector('aside button[aria-label]').click()`);
          await sleep(200);
          report.sidebarCollapse1440 = collapseCheck;
          if (!collapseCheck.clean) report.allPassed = false;
        }
      }
    }

    // 2. Overlay Geometry & Bottom Reachability on 390x844 + Real Read-Only Live Feature Query
    await setViewport(cdp, 390, 844, true);
    await navigateAndWait(cdp, PREVIEW_URL);

    // 2a. Datasource create modal overlay (top=0, bottom=844, bottom save button scrollable into view)
    await switchNav(cdp, 'datasources', true);
    await cdp.eval(`document.querySelector('[data-testid="ds-add-btn"]').click()`);
    await sleep(250);
    const dsOverlay = await cdp.eval(`(() => {
      const ov = document.querySelector('[data-testid="ds-modal-overlay"]');
      const form = ov?.querySelector('form');
      if (form) form.scrollTop = form.scrollHeight;
      const r = ov?.getBoundingClientRect();
      const saveBtn = document.querySelector('[data-testid="ds-modal-save"]');
      const br = saveBtn?.getBoundingClientRect();
      return {
        top: r ? Math.round(r.top) : -1,
        bottom: r ? Math.round(r.bottom) : -1,
        saveBtnBottom: br ? Math.round(br.bottom) : -1,
        passed: Boolean(r && Math.round(r.top) === 0 && Math.round(r.bottom) === 844 && br && br.bottom <= 844),
      };
    })()`);
    await cdp.screenshot('after-ds-modal-390.png');
    report.screenshots.push('after-ds-modal-390.png');
    await cdp.eval(`document.querySelector('[data-testid="ds-modal-overlay"] button[aria-label]')?.click()`);
    await sleep(200);

    // 2b. Jobs new-job drawer overlay (top=0, bottom=844, submit button reachable after scroll)
    await switchNav(cdp, 'jobs', true);
    await cdp.eval(`document.querySelector('[data-testid="jobs-new-btn"]').click()`);
    await sleep(250);
    const jobsOverlay = await cdp.eval(`(() => {
      const ov = document.querySelector('[data-testid="jobs-drawer-overlay"]');
      const form = ov?.querySelector('form');
      if (form) form.scrollTop = form.scrollHeight;
      const r = ov?.getBoundingClientRect();
      const btn = document.querySelector('[data-testid="jobs-submit-launch"]');
      const br = btn?.getBoundingClientRect();
      return {
        top: r ? Math.round(r.top) : -1,
        bottom: r ? Math.round(r.bottom) : -1,
        submitBtnBottom: br ? Math.round(br.bottom) : -1,
        passed: Boolean(r && Math.round(r.top) === 0 && Math.round(r.bottom) === 844 && br && br.bottom <= 844),
      };
    })()`);
    await cdp.screenshot('after-jobs-drawer-390.png');
    report.screenshots.push('after-jobs-drawer-390.png');
    await cdp.eval(`document.querySelector('[data-testid="jobs-drawer-overlay"] button[aria-label]')?.click()`);
    await sleep(200);

    // 2c. Feature inspect query drawer overlay + Real Read-Only Live Value Query (U1001+BTC)
    await switchNav(cdp, 'features', true);
    await cdp.eval(`document.querySelector('[data-testid="feature-query-btn-1"]').click()`);
    await sleep(300);
    await cdp.eval(`document.querySelector('[data-testid="inspect-query-submit"]').click()`);
    await sleep(900);
    const liveQueryResult = await cdp.eval(`(() => {
      const totalEl = document.querySelector('[data-testid="inspect-total-val"]');
      const drawer = document.querySelector('[data-testid="feature-inspect-drawer"]');
      const r = drawer?.getBoundingClientRect();
      const doc = document.documentElement;
      return {
        drawerOpen: Boolean(drawer),
        overlayTop: r ? Math.round(r.top) : -1,
        overlayBottom: r ? Math.round(r.bottom) : -1,
        totalValText: totalEl ? totalEl.innerText.trim() : null,
        overflowX: doc.scrollWidth > doc.clientWidth,
        passed: Boolean(
          totalEl &&
          totalEl.innerText.includes('150,000') &&
          r && Math.round(r.top) === 0 && Math.round(r.bottom) === 844 &&
          doc.scrollWidth <= doc.clientWidth
        ),
      };
    })()`);
    await cdp.screenshot('after-query-390.png');
    report.screenshots.push('after-query-390.png');
    report.liveQuery = liveQueryResult;
    if (!liveQueryResult.passed) report.allPassed = false;

    // Close drawer
    await cdp.eval(`document.querySelector('[data-testid="inspect-drawer-close"]').click()`);
    await sleep(250);

    // 3. Four-Language Switching & Persistence Across Reload (on 390x844)
    await switchNav(cdp, 'ops', true);
    const i18nSteps = [];
    const expectedLocales = [
      { code: 'zh-TW', htmlLang: 'zh-Hant-TW', expectSubstr: 'BDP 數據平台', shot: null },
      { code: 'zh-CN', htmlLang: 'zh-Hans-CN', expectSubstr: 'BDP 数据平台', shot: 'after-ops-390-zhCN.png' },
      { code: 'ja', htmlLang: 'ja', expectSubstr: 'BDP データ基盤', shot: 'after-ops-390-ja.png' },
      { code: 'en', htmlLang: 'en', expectSubstr: 'BDP Console', shot: 'after-ops-390-en.png' },
    ];

    for (const item of expectedLocales) {
      await cdp.eval(`(() => {
        const sel = document.querySelector('[data-testid="locale-selector"]');
        const setter = Object.getOwnPropertyDescriptor(window.HTMLSelectElement.prototype, 'value').set;
        setter.call(sel, '${item.code}');
        sel.dispatchEvent(new Event('change', { bubbles: true }));
      })()`);
      await sleep(300);
      const snap = await cdp.eval(`(() => {
        const h1 = document.querySelector('h1');
        const h1Rect = h1 ? h1.getBoundingClientRect() : null;
        return {
          htmlLang: document.documentElement.lang,
          title: document.title,
          stored: window.localStorage.getItem('bdp.console.locale'),
          headerText: document.querySelector('header')?.innerText || '',
          headingText: h1?.innerText?.trim() || '',
          headingHeight: h1Rect ? Math.round(h1Rect.height) : 0,
          overflowX: document.documentElement.scrollWidth > document.documentElement.clientWidth,
        };
      })()`);
      const singleLineOk = snap.headingHeight > 0 && snap.headingHeight <= 44;
      const ok =
        snap.htmlLang === item.htmlLang &&
        snap.stored === item.code &&
        snap.headerText.includes(item.expectSubstr) &&
        singleLineOk &&
        !snap.overflowX;
      if (!ok) report.allPassed = false;
      i18nSteps.push({ locale: item.code, ...snap, passed: ok });
      if (item.shot) {
        await cdp.screenshot(item.shot);
        report.screenshots.push(item.shot);
      }
    }

    // Switch to 'ja' and RELOAD to verify persistence!
    await cdp.eval(`(() => {
      const sel = document.querySelector('[data-testid="locale-selector"]');
      const setter = Object.getOwnPropertyDescriptor(window.HTMLSelectElement.prototype, 'value').set;
      setter.call(sel, 'ja');
      sel.dispatchEvent(new Event('change', { bubbles: true }));
    })()`);
    await sleep(250);
    await navigateAndWait(cdp, PREVIEW_URL);
    const reloadSnap = await cdp.eval(`(() => ({
      htmlLang: document.documentElement.lang,
      stored: window.localStorage.getItem('bdp.console.locale'),
      selectorValue: document.querySelector('[data-testid="locale-selector"]')?.value,
      heading: document.querySelector('h1')?.innerText || '',
    }))()`);
    const reloadPersisted = reloadSnap.htmlLang === 'ja' && reloadSnap.selectorValue === 'ja';
    if (!reloadPersisted) report.allPassed = false;
    report.i18n = { steps: i18nSteps, reloadCheckJa: { ...reloadSnap, passed: reloadPersisted } };

    // Reset back to default zh-TW for remaining checks
    await cdp.eval(`(() => {
      const sel = document.querySelector('[data-testid="locale-selector"]');
      const setter = Object.getOwnPropertyDescriptor(window.HTMLSelectElement.prototype, 'value').set;
      setter.call(sel, 'zh-TW');
      sel.dispatchEvent(new Event('change', { bubbles: true }));
    })()`);
    await sleep(250);

    // 4. Remote Local-Only Link Protection (`?remotePreview=1`)
    await navigateAndWait(cdp, `${PREVIEW_URL}/?remotePreview=1`);
    await cdp.eval(`document.querySelector('[data-testid="component-row-hbase"] button').click()`);
    await sleep(250);
    const opsRemoteBlocked = await cdp.eval(`(() => {
      const el = document.querySelector('[data-testid="local-only-link-hbase"]');
      return {
        found: Boolean(el),
        ariaDisabled: el?.getAttribute('aria-disabled'),
        text: el?.innerText?.trim() || '',
      };
    })()`);
    await switchNav(cdp, 'jobs', true);
    await cdp.eval(`document.querySelector('[data-testid="job-more-btn-1"]').click()`);
    await sleep(250);
    const jobsRemoteBlocked = await cdp.eval(`(() => {
      const el = document.querySelector('[data-testid="job-flink-ui-disabled-1"]');
      return {
        found: Boolean(el),
        ariaDisabled: el?.getAttribute('aria-disabled'),
        text: el?.innerText?.trim() || '',
      };
    })()`);
    const remotePassed =
      opsRemoteBlocked.found &&
      opsRemoteBlocked.ariaDisabled === 'true' &&
      jobsRemoteBlocked.found &&
      jobsRemoteBlocked.ariaDisabled === 'true';
    if (!remotePassed) report.allPassed = false;
    report.remoteLocalOnlyLinks = { opsHBase: opsRemoteBlocked, jobsFlink: jobsRemoteBlocked, passed: remotePassed };

    // 5. Mocked Write & Stop-Job Two-Step Confirmation Tests (STRICT CDP Network Interception — ZERO live mutations!)
    let mockedCancelCalls = 0;
    let mockedLaunchCalls = 0;
    let mockedDraftCalls = 0;

    await cdp.send('Fetch.enable', {
      patterns: [
        { urlPattern: '*/api/v1/jobs/*/cancel', requestStage: 'Request' },
        { urlPattern: '*/api/v1/jobs', requestStage: 'Request' },
        { urlPattern: '*/api/v1/features/draft', requestStage: 'Request' },
      ],
    });

    cdp.on('Fetch.requestPaused', async (params) => {
      const { requestId, request } = params;
      const method = request.method.toUpperCase();
      const url = request.url;

      if (method === 'POST' && url.includes('/cancel')) {
        mockedCancelCalls++;
        const body = JSON.stringify({
          code: 'OK',
          message: 'mocked cancel',
          data: { id: 1, jobCode: 'bdp_rt_feature_engine_prod', jobName: 'Mocked', status: 'CANCELED' },
        });
        await cdp.send('Fetch.fulfillRequest', {
          requestId,
          responseCode: 200,
          responseHeaders: [{ name: 'Content-Type', value: 'application/json' }],
          body: Buffer.from(body).toString('base64'),
        });
        return;
      }

      if (method === 'POST' && url.endsWith('/api/v1/jobs')) {
        mockedLaunchCalls++;
        const body = JSON.stringify({
          code: 'OK',
          message: 'mocked launch',
          data: { id: 99, jobCode: 'mock_job', jobName: 'Mock Job', flinkJobId: 'mock-flink-id', status: 'RUNNING' },
        });
        await cdp.send('Fetch.fulfillRequest', {
          requestId,
          responseCode: 200,
          responseHeaders: [{ name: 'Content-Type', value: 'application/json' }],
          body: Buffer.from(body).toString('base64'),
        });
        return;
      }

      if (method === 'POST' && url.endsWith('/api/v1/features/draft')) {
        mockedDraftCalls++;
        const body = JSON.stringify({
          code: 'OK',
          message: 'mocked draft',
          data: {
            draftId: 'draft-mock-1',
            stage: 'DRAFT_REVIEW',
            revision: 1,
            datasourceId: 1,
            lookupDatasourceIds: [4],
            coreLogicSummary: {
              featureCode: 'mock_user_usd_sum',
              featureName: 'Mock USD Sum',
              sourceDatasourceCode: 'kafka_fin_ledger_rt',
              sourceTable: 'fin_ledger',
              dimensions: ['user_id', 'currency'],
              filterConditions: ["biz_type == 'WITHDRAW'"],
              hbaseLookups: ['dim_fx_rate'],
              metricType: 'SUM',
              accumulatorType: 'SUM',
              windowType: 'LIFETIME',
              windowDescription: 'Lifetime',
              formulaDescription: 'SUM(amount * fx)',
              cutoffStrategy: 'T0 stitching',
              requiresOfflineBackfill: true,
              targetStorage: 'HBASE',
              targetTable: 'bdp_rt_feature_store',
              generationMode: 'RULE_TEMPLATE_ENGINE',
            },
            groovyScript: '// Mock Groovy\nboolean filter(row) { true }',
            pythonScript: '# Mock Python\nCONFIG_HEADER = {}',
            validationResult: { valid: true, violations: [] },
          },
        });
        await cdp.send('Fetch.fulfillRequest', {
          requestId,
          responseCode: 200,
          responseHeaders: [{ name: 'Content-Type', value: 'application/json' }],
          body: Buffer.from(body).toString('base64'),
        });
        return;
      }

      // Allow read-only GETs through normally
      await cdp.send('Fetch.continueRequest', { requestId });
    });

    // 5a. Stop Job: Open More -> Click Stop -> Verify default focus on Cancel -> Click Cancel -> 0 requests!
    await navigateAndWait(cdp, PREVIEW_URL);
    await switchNav(cdp, 'jobs', true);
    await cdp.eval(`document.querySelector('[data-testid="job-more-btn-1"]').click()`);
    await sleep(200);
    await cdp.eval(`document.querySelector('[data-testid="job-stop-menu-item-1"]').click()`);
    await sleep(250);
    const defaultFocusOnCancel = await cdp.eval(
      `document.activeElement?.getAttribute('data-testid') === 'confirm-dialog-cancel'`,
    );
    const confirmOverlay = await cdp.eval(`(() => {
      const ov = document.querySelector('[data-testid="confirm-dialog-overlay"]');
      const r = ov?.getBoundingClientRect();
      const cancelBtn = document.querySelector('[data-testid="confirm-dialog-cancel"]');
      const cr = cancelBtn?.getBoundingClientRect();
      return {
        top: r ? Math.round(r.top) : -1,
        bottom: r ? Math.round(r.bottom) : -1,
        cancelBtnBottom: cr ? Math.round(cr.bottom) : -1,
        passed: Boolean(r && Math.round(r.top) === 0 && Math.round(r.bottom) === 844 && cr && cr.bottom <= 844),
      };
    })()`);
    report.overlays390 = {
      datasourceModal: dsOverlay,
      jobsDrawer: jobsOverlay,
      featureInspectDrawer: { top: liveQueryResult.overlayTop, bottom: liveQueryResult.overlayBottom, passed: liveQueryResult.overlayTop === 0 && liveQueryResult.overlayBottom === 844 },
      confirmDialog: confirmOverlay,
      passed: dsOverlay.passed && jobsOverlay.passed && liveQueryResult.overlayTop === 0 && liveQueryResult.overlayBottom === 844 && confirmOverlay.passed,
    };
    if (!report.overlays390.passed) report.allPassed = false;
    await cdp.screenshot('after-jobs-stop-confirm-390.png');
    report.screenshots.push('after-jobs-stop-confirm-390.png');
    await cdp.eval(`document.querySelector('[data-testid="confirm-dialog-cancel"]').click()`);
    await sleep(300);
    const cancelCallsAfterDismiss = mockedCancelCalls;

    // 5b. Stop Job: Re-open -> Click Confirm (MOCKED) -> 1 request!
    await cdp.eval(`document.querySelector('[data-testid="job-more-btn-1"]').click()`);
    await sleep(200);
    await cdp.eval(`document.querySelector('[data-testid="job-stop-menu-item-1"]').click()`);
    await sleep(200);
    await cdp.eval(`document.querySelector('[data-testid="confirm-dialog-confirm"]').click()`);
    await sleep(500);
    const cancelCallsAfterConfirm = mockedCancelCalls;

    // 5c. Launch New Job Drawer (MOCKED)
    await cdp.eval(`document.querySelector('[data-testid="jobs-new-btn"]').click()`);
    await sleep(250);
    await cdp.eval(`document.querySelector('[data-testid="jobs-submit-launch"]').click()`);
    await sleep(500);

    // 5d. Desktop 1440 Template Studio: verify staged disclosure (no review panel before draft, appears after mocked draft!)
    await setViewport(cdp, 1440, 900, false);
    await switchNav(cdp, 'features', false);
    await cdp.eval(`document.querySelector('[data-testid="features-tab-studio"]').click()`);
    await sleep(300);
    await cdp.screenshot('after-studio-1440.png');
    report.screenshots.push('after-studio-1440.png');
    const reviewVisibleBeforeDraft = await cdp.eval(`Boolean(document.querySelector('[data-testid="studio-confirm-btn"]'))`);
    await cdp.eval(`document.querySelector('[data-testid="studio-generate-btn"]').click()`);
    await sleep(500);
    const reviewVisibleAfterDraft = await cdp.eval(`Boolean(document.querySelector('[data-testid="studio-confirm-btn"]'))`);
    await cdp.screenshot('after-studio-review-1440.png');
    report.screenshots.push('after-studio-review-1440.png');

    await cdp.send('Fetch.disable');

    const mockPassed =
      defaultFocusOnCancel &&
      cancelCallsAfterDismiss === 0 &&
      cancelCallsAfterConfirm === 1 &&
      mockedLaunchCalls === 1 &&
      !reviewVisibleBeforeDraft &&
      reviewVisibleAfterDraft &&
      mockedDraftCalls === 1;
    if (!mockPassed) report.allPassed = false;

    report.mockedWriteAndStopConfirm = {
      defaultFocusOnCancel,
      cancelCallsAfterDismiss,
      cancelCallsAfterConfirm,
      mockedLaunchCalls,
      reviewVisibleBeforeDraft,
      reviewVisibleAfterDraft,
      mockedDraftCalls,
      passed: mockPassed,
    };

    if (report.consoleErrors.length > 0) report.allPassed = false;

    fs.writeFileSync(path.join(OUT_DIR, 'results.json'), JSON.stringify(report, null, 2), 'utf-8');

    // Write human-readable Markdown report
    const mdLines = [
      '# BDP Console UI 改造與四語支援自動化驗證報告',
      '',
      `- 測試時間：${report.executedAt}`,
      `- 預覽位址：${report.previewUrl}（僅本機 loopback，代理 /api/* 至 127.0.0.1:18080）`,
      `- 測試瀏覽器：${report.browser} (Headless CDP，含行動裝置模擬；尚待真機 iPhone Safari 實測覆核)`,
      `- 總體結果：**${report.allPassed ? 'ALL PASSED' : 'HAS ISSUES'}**`,
      `- Console / Runtime 錯誤數：${report.consoleErrors.length}`,
      '',
      '## 1. 多斷點版面與無橫滾檢查（320 / 390 / 430 / 768 / 1440）',
      '',
      '| Viewport | Page | clientWidth | scrollWidth | 橫滾 | mainWidth | 底部導航 | 側欄 | 最小按鈕高 | ≤12px文字/總數 | ≥14px文字 | 結果 |',
      '|---|---|---:|---:|:---:|---:|:---:|:---:|---:|---:|---:|:---:|',
      ...report.viewports.map(
        (v) =>
          `| ${v.viewport} | ${v.page} | ${v.clientWidth} | ${v.scrollWidth} | ${v.overflowX ? 'YES' : 'NO'} | ${v.mainWidth} | ${v.mobileNavVisible ? 'Y' : 'N'} | ${v.sidebarVisible ? 'Y' : 'N'} | ${v.minButtonHeight}px | ${v.leafTextLe12}/${v.leafTextCount} | ${v.leafTextGe14} | ${v.passed ? 'PASS' : 'FAIL'} |`,
      ),
      '',
      '## 2. 關鍵互動與安全驗證',
      '',
      `- **390×844 首屏四組件可見**：${report.firstScreen390?.allFourInFirstScreen ? 'PASS' : 'FAIL'} (${JSON.stringify(report.firstScreen390?.rows)})`,
      `- **390×844 手機概覽單一刷新鍵**：${report.mobileSingleRefresh390?.passed ? 'PASS' : 'FAIL'} (headerVisible=${report.mobileSingleRefresh390?.headerVisible}, heroVisible=${report.mobileSingleRefresh390?.heroVisible}, height=${report.mobileSingleRefresh390?.headerHeight}px)`,
      `- **390×844 全四個 Overlay 幾何檢查（y=0..844 且底部可滾動點擊）**：${report.overlays390?.passed ? 'PASS' : 'FAIL'} (ds=${JSON.stringify(report.overlays390?.datasourceModal)}, jobs=${JSON.stringify(report.overlays390?.jobsDrawer)}, inspect=${JSON.stringify(report.overlays390?.featureInspectDrawer)}, confirm=${JSON.stringify(report.overlays390?.confirmDialog)})`,
      `- **1440 側欄收合無截字**：${report.sidebarCollapse1440?.clean ? 'PASS' : 'FAIL'} (collapsedWidth=${report.sidebarCollapse1440?.collapsedWidth}px)`,
      `- **實時查值（真實唯讀 API）**：${report.liveQuery?.passed ? 'PASS' : 'FAIL'} (U1001+BTC totalVal=${report.liveQuery?.totalValText}, overflowX=${report.liveQuery?.overflowX})`,
      `- **四語切換、390px 單行標題與刷新持久化（zh-TW / zh-CN / ja / en）**：${report.i18n?.reloadCheckJa?.passed && report.i18n?.steps?.every((s) => s.passed) ? 'PASS' : 'FAIL'} (ja="${report.i18n?.steps?.find((s) => s.locale === 'ja')?.headingText}" h=${report.i18n?.steps?.find((s) => s.locale === 'ja')?.headingHeight}px, en="${report.i18n?.steps?.find((s) => s.locale === 'en')?.headingText}" h=${report.i18n?.steps?.find((s) => s.locale === 'en')?.headingHeight}px, 刷新維持=${report.i18n?.reloadCheckJa?.htmlLang})`,
      `- **遠端本機 127.0.0.1 連結禁用保護**：${report.remoteLocalOnlyLinks?.passed ? 'PASS' : 'FAIL'}`,
      `- **停止作業二次確認與 Mock 寫入驗證**：${report.mockedWriteAndStopConfirm?.passed ? 'PASS' : 'FAIL'} (預設聚焦取消=${report.mockedWriteAndStopConfirm?.defaultFocusOnCancel}, 點取消請求數=${report.mockedWriteAndStopConfirm?.cancelCallsAfterDismiss}, 點確認Mock請求數=${report.mockedWriteAndStopConfirm?.cancelCallsAfterConfirm}, 新建作業Mock=${report.mockedWriteAndStopConfirm?.mockedLaunchCalls}, 工作台漸進展開=${!report.mockedWriteAndStopConfirm?.reviewVisibleBeforeDraft && report.mockedWriteAndStopConfirm?.reviewVisibleAfterDraft})`,
      '',
      '## 3. 產出截圖清單（`platform-ui/verification-report/screenshots/`）',
      '',
      ...report.screenshots.map((s) => `- \`${s}\``),
      '',
    ];
    fs.writeFileSync(path.join(OUT_DIR, 'REPORT.md'), mdLines.join('\n'), 'utf-8');
    console.log(JSON.stringify({ allPassed: report.allPassed, viewportsCount: report.viewports.length, screenshotsCount: report.screenshots.length, consoleErrors: report.consoleErrors }, null, 2));
    if (!report.allPassed) {
      process.exitCode = 1;
    }
  } finally {
    if (cdp) cdp.close();
    try {
      proc.kill();
    } catch {
      // ignore
    }
    try {
      fs.rmSync(userDataDir, { recursive: true, force: true });
    } catch {
      // ignore
    }
  }
}

run().catch((err) => {
  console.error('Verification script failed:', err);
  process.exit(1);
});
