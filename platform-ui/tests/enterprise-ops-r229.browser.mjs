import assert from 'node:assert/strict';
import { isolatedReview } from './isolated-review-site.mjs';

const jobPermissions = ['menu:jobs', 'tab:jobs:job', 'jobs:job:view'];
const dsPermissions = [
  'menu:datasources',
  'tab:datasources:datasource',
  'datasources:datasource:view',
  'admin:cluster:view',
  'datasources:datasource:edit',
  'button:datasources:datasource:edit',
  'datasources:datasource:delete',
  'button:datasources:datasource:delete',
];

const longCjkLine = `A229 ${'0123456789abcdef'.repeat(80)} エラー：訂單轉換失敗 · NEEDLE_SEG2`;
const attempt1Log = Array.from({ length: 48 }, (_, i) => {
  if (i === 4) return 'INFO startup NEEDLE_COMMON stage-1';
  if (i === 26) return longCjkLine;
  if (i === 44) return 'WARN retry NEEDLE_COMMON stage-3';
  return `trace ${i + 1}`;
}).join('\n');
const attempt1Appended = `${attempt1Log}\nINFO late NEEDLE_COMMON stage-4`;
const attempt2Log = ['B229 fresh attempt', 'plain trace only', 'done'].join('\n');

const makeJob = (activeAttemptId, attemptNo, errorMessage, errorSource = 'ATTEMPT', errorAttemptId = activeAttemptId) => ({
  id: 229,
  environmentId: 1,
  jobCode: 'qa229',
  jobName: 'QA 229 Enterprise Log',
  engineType: 'FLINK',
  flinkClusterId: 13,
  flinkClusterCode: 'QA',
  flinkJobId: '',
  datasourceIds: [],
  sinkIds: [],
  parallelism: 1,
  jobConfig: {},
  updatedAt: '2026-01-01T00:00:00Z',
  status: 'FAILED',
  activeAttemptId,
  attemptNo,
  errorAttemptId,
  errorSource,
  attemptStatus: 'FAILED',
  errorMessage,
});

// 1. Verify #12: Attempt provenance badge + cross-segment arbitrary substring search + scroll preservation + attempt switch reset
await isolatedReview('r229-logs', '/jobs', async (visit) => {
  for (const width of [1366, 375]) {
    let current = makeJob(2291, 1, attempt1Log, 'ATTEMPT', 2291);
    const api = async ({ req, path, reply }) => {
      assert.equal(req.method(), 'GET');
      if (path === '/clusters') {
        return reply([
          {
            id: 13,
            clusterType: 'FLINK',
            clusterCode: 'QA',
            clusterName: 'QA',
            status: 'ACTIVE',
            environmentId: 1,
            healthStatus: 'UP',
            deploymentMode: 'SESSION_REST',
          },
        ]);
      }
      if (path === '/datasources' || path === '/cluster-plugins') return reply([]);
      assert.equal(path, '/jobs');
      return reply([current]);
    };

    await visit(width, jobPermissions, api, async ({ p, id, click }) => {
      const ref = p.locator('#job-ref-229');
      const log = id('job-diagnostic');
      const pane = log.locator('.excerpt-lines');
      const search = id('job-log-search');
      const searchNext = id('job-log-search-next');
      const searchPrev = id('job-log-search-prev');
      const searchCount = id('job-log-search-count');
      const provenance = id('job-log-provenance');
      const refresh = p.locator('.jobs-tools button[aria-label]').first();
      const frames = () => p.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));

      await click(ref);
      await search.waitFor();

      // Explicit attempt provenance badge is shown for ATTEMPT-attributed excerpt
      assert.equal(await provenance.getAttribute('data-provenance'), 'attempt');
      assert.match(await provenance.innerText(), /#2291/);

      // Cross-segment substring search finds matches in segments 1 (line 5) and 3 (line 45)
      await search.fill('NEEDLE_COMMON');
      await searchCount.waitFor();
      assert.equal(await searchCount.innerText(), '0 / 2');

      // Jump to first match (line 5 in segment 1)
      await click(searchNext);
      await log.locator('mark[data-line="5"]:focus').waitFor();
      assert.equal(await searchCount.innerText(), '1 / 2');

      // Jump across segment boundary to line 45 in segment 3 (lines 41-60)
      await click(searchNext);
      await log.locator('mark[data-line="45"]:focus').waitFor();
      assert.equal(await searchCount.innerText(), '2 / 2');

      // Prev jumps back across segments to line 5
      await click(searchPrev);
      await log.locator('mark[data-line="5"]:focus').waitFor();
      assert.equal(await searchCount.innerText(), '1 / 2');

      // Search Japanese/CJK substring deep inside long wrapped line 27 (segment 2)
      await search.fill('エラー：訂單轉換失敗');
      assert.equal(await searchCount.innerText(), '0 / 1');
      await search.press('Enter');
      await log.locator('mark[data-line="27"]:focus').waitFor();
      await frames();
      assert.equal(await searchCount.innerText(), '1 / 1');
      const scrollBefore = await pane.evaluate((e) => e.scrollTop);
      assert.ok(scrollBefore > 0, 'Expected deep wrapped CJK hit to scroll into view');
      assert.ok(await log.evaluate((el) => el.scrollWidth <= el.clientWidth + 1), 'Zero horizontal overflow');

      // Append-only refresh on same attempt preserves scrollTop, mark, and search query
      current = makeJob(2291, 1, attempt1Appended, 'ATTEMPT', 2291);
      await click(refresh);
      await log.waitFor();
      await frames();
      assert.equal(await pane.evaluate((e) => e.scrollTop), scrollBefore);
      assert.equal(await search.inputValue(), 'エラー：訂單轉換失敗');
      assert.equal(await log.locator('mark[data-line="27"]').count(), 1);

      // Switching attempt clears stale search query, highlights, and resets scrollTop to 0
      current = makeJob(2292, 2, attempt2Log, 'JOB_SUMMARY', null);
      await click(refresh);
      await log.waitFor();
      await frames();
      assert.equal(await provenance.getAttribute('data-provenance'), 'job-summary');
      assert.equal(await search.inputValue(), '');
      assert.equal(await log.locator('mark[data-line]').count(), 0);
      assert.equal(await pane.evaluate((e) => e.scrollTop), 0);
      console.log('r229-logs passed width=' + width);
    });
  }
}, { ephemeral: true });

// 2. Verify #7: Datasource 409 conflict displays structured where-used impacted consumers in both Delete dialog & Edit modal
await isolatedReview('r229-where-used', '/datasources', async (visit) => {
  const cluster = {
    id: 1,
    clusterName: 'Lab',
    clusterCode: 'lab',
    clusterType: 'KAFKA',
    environmentId: 1,
    healthStatus: 'UP',
    status: 'ACTIVE',
    physicalClusterId: 'lab-229',
    connectionConfig: { bootstrapServers: 'fixture.invalid:9092' },
  };
  const asset = {
    id: 229,
    datasourceType: 'KAFKA',
    datasourceName: 'Orders Stream',
    datasourceCode: 'orders_rt',
    environmentId: 1,
    environmentCode: 'lab',
    clusterCode: 'lab',
    clusterId: 1,
    status: 'ACTIVE',
    physicalVerified: true,
    version: 2,
    schemaMetadata: { fields: { user_id: 'BIGINT' }, tableName: 'orders_src' },
    candidateDimensions: ['user_id'],
    tableName: 'orders_topic',
    eventFormat: 'canal-json',
    connectionConfig: { topic: 'orders_topic' },
  };

  for (const width of [1366, 375]) {
    await visit(
      width,
      dsPermissions,
      async ({ path, req, reply }) => {
        assert.equal(req.method(), 'GET');
        if (path === '/datasources') return reply([asset]);
        if (path === '/clusters') return reply([cluster]);
        throw Error('Unexpected GET ' + path);
      },
      async ({ p, id, click }) => {
        await p.route('**/api/v1/datasources/229', async (route) => {
          const method = route.request().method();
          if (method === 'DELETE') {
            return route.fulfill({
              status: 409,
              json: {
                success: false,
                code: 'DATASOURCE_IN_USE',
                message: 'In use',
                data: {
                  consumers: [
                    { type: 'STREAMING_JOB', id: 101, code: 'ledger_job', name: 'Ledger Job', state: 'RUNNING' },
                    { type: 'FEATURE', id: 55, code: 'withdraw_sum', name: 'Withdraw Sum', state: 'ONLINE' },
                  ],
                },
              },
            });
          }
          if (method === 'PUT') {
            return route.fulfill({
              status: 409,
              json: {
                success: false,
                code: 'DATASOURCE_JOB_IN_USE',
                message: 'Job in use',
                data: {
                  consumers: [
                    { type: 'STREAMING_JOB', id: 101, code: 'ledger_job', name: 'Ledger Job', state: 'RUNNING' },
                  ],
                },
              },
            });
          }
          return route.abort();
        });

        const row = id('asset-row-229');
        await click(row.locator('.asset-title'));

        // Delete dialog renders impacted consumers list
        await click(row.getByRole('button', { name: /^(刪除|删除|削除|Delete)$/ }));
        await click(id('confirm-dialog-confirm'));
        const delConsumers = id('confirm-dialog-overlay').getByTestId('ds-impacted-consumers');
        await delConsumers.waitFor();
        const delText = await delConsumers.innerText();
        assert.match(delText, /#101.*ledger_job/);
        assert.match(delText, /#55.*withdraw_sum/);
        assert.ok(await id('confirm-dialog-confirm').isDisabled());
        await click(id('confirm-dialog-cancel'));

        // Edit modal renders impacted consumers list on 409 DATASOURCE_JOB_IN_USE
        await click(row.locator('.asset-detail button').first());
        await click(id('ds-modal-save'));
        const editConsumers = id('ds-conflict').getByTestId('ds-impacted-consumers');
        await editConsumers.waitFor();
        assert.match(await editConsumers.innerText(), /#101.*ledger_job[\s\S]*RUNNING/);
        console.log('r229-where-used passed width=' + width);
      },
    );
  }
}, { ephemeral: true });
