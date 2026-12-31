#!/usr/bin/env python3
"""
Step 4 & Step 5: Onboard the 4 Backtest-Selected Real-Time On-Chain Risk & Alpha Features
onto BDP (`http://127.0.0.1:18080`), launch Flink 2.3.1 streaming job `bdp_onchain_sentinel_rt_job`,
execute mTLS T0 offline backfill + real-time replay stitching, and verify live feature outputs.
"""
from __future__ import annotations

import argparse
import json
import shlex
import sys
import time
from pathlib import Path

from backtest_and_seed import (
    HBASE_LOOKUP_TABLE,
    HBASE_SINK_TABLE,
    KAFKA_TOPIC,
    ONCHAIN_DB,
    SEED_MANIFEST,
    batch_insert,
    sql_str,
    wsl_exec,
    wsl_home_path,
)

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from bdp_http_client import BdpApiClient, add_client_options, client_password, settings, sql_rows  # noqa: E402

JOB_CODE = "bdp_onchain_sentinel_rt_job"
DS_SINK = "hbase_onchain_rt_features"
DS_DORIS = "doris_onchain_dex_trades"
DS_LOOKUP = "hbase_dim_onchain_token_profile"
DS_KAFKA = "kafka_onchain_dex_trades_rt"
LIVE_VERIFY_REPORT = Path(__file__).resolve().parent / "live_feature_verification.json"

# The 4 empirical winning real-time features selected by the historical Doris factor backtest
WINNING_FEATURES = (
    {
        "featureCode": "onchain_token_liq_weighted_buy_lifetime_sum",
        "featureName": "潛力幣流動性加權累計買入資金 (T0離線+實時拼接)",
        "prompt": "計算各公鏈代幣歷史至今的流動性加權買入總金額（關聯HBase池深權重過濾薄池假量）",
        "dimensions": ["chain", "currency"],
        "metricType": "SUM",
        "windowType": "LIFETIME",
        "windowSizeSeconds": None,
        "amountField": "volume_usd",
        "filterTypeValue": "BUY",
        "useLookup": True,
    },
    {
        "featureCode": "onchain_pool_sell_impact_bps_24h_sum",
        "featureName": "鏈上砸盤與撤池風險指數 (近24h累計賣壓池深衝擊bps)",
        "prompt": "計算各公鏈代幣近24小時賣單對流動性池的累計衝擊基點bps，預警薄池砸盤與Rug風險",
        "dimensions": ["chain", "currency"],
        "metricType": "SUM",
        "windowType": "ROLLING",
        "windowSizeSeconds": 86400,
        "amountField": "liq_impact_bps",
        "filterTypeValue": "SELL",
        "useLookup": False,
    },
    {
        "featureCode": "onchain_token_trade_usd_24h_stddev",
        "featureName": "鏈上單筆成交額標準差 (近24h刷量機器人vs巨鯨異動識別)",
        "prompt": "計算各代幣近24小時買單成交金額標準差以區分機器人均勻刷量與巨鯨突發掃貨",
        "dimensions": ["currency"],
        "metricType": "STDDEV",
        "windowType": "ROLLING",
        "windowSizeSeconds": 86400,
        "amountField": "volume_usd",
        "filterTypeValue": "BUY",
        "useLookup": False,
    },
    {
        "featureCode": "onchain_chain_tier_buy_dod",
        "featureName": "跨鏈巨鯨與聰明錢買盤日環比爆發度 (DoD)",
        "prompt": "按公鏈與交易者層級(WHALE/SMART_SIZED/RETAIL)計算買盤成交額日環比增長率",
        "dimensions": ["chain", "trader_tier"],
        "metricType": "DOD",
        "windowType": "PERIOD_COMPARE",
        "windowSizeSeconds": None,
        "amountField": "volume_usd",
        "filterTypeValue": "BUY",
        "useLookup": False,
    },
)


def wait_until(label: str, fn, timeout_sec: int = 180):
    deadline = time.monotonic() + timeout_sec
    while True:
        val = fn()
        if val:
            return val
        if time.monotonic() >= deadline:
            raise TimeoutError(f"Timed out waiting for {label}")
        time.sleep(2.5)


def upsert_datasource(api: BdpApiClient, existing_by_code: dict, payload: dict) -> int:
    code = payload["datasourceCode"]
    if code in existing_by_code:
        ds = api.api("PUT", f"/datasources/{existing_by_code[code]['id']}", payload, timeout=90)
    else:
        ds = api.api("POST", "/datasources", payload, timeout=90)
    if ds.get("status") != "ACTIVE" or not ds.get("physicalVerified"):
        raise RuntimeError(f"Datasource {code} failed physical verification: {ds}")
    return int(ds["id"])


def main() -> int:
    cfg = settings()
    parser = argparse.ArgumentParser(description=__doc__)
    add_client_options(parser, cfg)
    parser.add_argument("--parallelism", type=int, default=1)
    args = parser.parse_args()

    pwd = client_password(args, cfg)
    if not pwd:
        parser.error("Set BDP_ADMIN_PASSWORD in .env / environment or pass --password-env ENV_VAR_NAME")

    if not SEED_MANIFEST.is_file():
        raise SystemExit("Run backtest_and_seed.py first!")
    manifest = json.loads(SEED_MANIFEST.read_text(encoding="utf-8"))
    cutoff_t0 = int(manifest["cutoffT0"])
    pools = manifest["pools"]
    realtime_trades = manifest["realtimeTradesAfterT0"]

    api = BdpApiClient(args.base_url, args.environment)
    api.login(args.username, pwd)
    try:
        clusters = api.api("GET", "/clusters")
        default_by_type = {}
        for c in clusters:
            if c["status"] == "ACTIVE":
                ctype = c["clusterType"]
                if ctype not in default_by_type or c.get("defaultCluster"):
                    default_by_type[ctype] = c

        for req_type in ("KAFKA", "HBASE", "FLINK", "DORIS"):
            if req_type not in default_by_type:
                raise RuntimeError(f"Missing ACTIVE {req_type} cluster in environment {args.environment}")

        existing_ds = {d["datasourceCode"]: d for d in api.api("GET", "/datasources")}

        print("=== [1/4] Registering & verifying 4 On-Chain Sentinel datasources ===")
        sink_id = upsert_datasource(api, existing_ds, {
            "datasourceCode": DS_SINK,
            "datasourceName": "On-Chain Real-Time Feature Store (HBase)",
            "datasourceType": "HBASE_SINK",
            "clusterId": default_by_type["HBASE"]["id"],
            "tableName": HBASE_SINK_TABLE,
            "status": "ACTIVE",
            "verifyConnectivity": True,
            "connectionConfig": {
                "tableName": HBASE_SINK_TABLE,
                "columnFamily": "cf",
                "timeoutMs": 30000,
                "rpcTimeoutMs": 30000,
            },
            "schemaMetadata": {"tableName": HBASE_SINK_TABLE, "columnFamily": "cf"},
        })

        doris_id = upsert_datasource(api, existing_ds, {
            "datasourceCode": DS_DORIS,
            "datasourceName": "On-Chain DEX Historical Swap Warehouse (Doris)",
            "datasourceType": "DORIS",
            "clusterId": default_by_type["DORIS"]["id"],
            "tableName": "onchain_dex_trades",
            "status": "ACTIVE",
            "verifyConnectivity": True,
            "connectionConfig": {"database": ONCHAIN_DB, "tableName": "onchain_dex_trades"},
            "schemaMetadata": {"tableName": "onchain_dex_trades"},
        })

        lookup_id = upsert_datasource(api, existing_ds, {
            "datasourceCode": DS_LOOKUP,
            "datasourceName": "On-Chain Pool Liquidity & Risk Profile (HBase Hot Lookup)",
            "datasourceType": "HBASE_LOOKUP",
            "clusterId": default_by_type["HBASE"]["id"],
            "tableName": HBASE_LOOKUP_TABLE,
            "status": "ACTIVE",
            "verifyConnectivity": True,
            "connectionConfig": {
                "tableName": HBASE_LOOKUP_TABLE,
                "columnFamily": "cf",
                "cacheTtlSeconds": 60,
                "negativeCacheTtlSeconds": 10,
                "timeoutMs": 30000,
                "lookupTimeoutMs": 30000,
                "rpcTimeoutMs": 30000,
            },
            "storageBinding": {"offlineTable": "dim_token_liq_weight"},
            "schemaMetadata": {
                "tableName": HBASE_LOOKUP_TABLE,
                "rowKeyRule": "${currency}",
                "columnFamily": "cf",
                "qualifiers": ["liq_weight"],
                "offlineDorisTable": "dim_token_liq_weight",
            },
        })

        kafka_id = upsert_datasource(api, existing_ds, {
            "datasourceCode": DS_KAFKA,
            "datasourceName": "On-Chain DEX Real-Time Swap Stream (Kafka)",
            "datasourceType": "KAFKA",
            "clusterId": default_by_type["KAFKA"]["id"],
            "eventFormat": "flat-json",
            "discriminatorField": "table_name",
            "candidateDimensions": ["chain", "currency", "trader_tier", "pool_address", "dex_id"],
            "status": "ACTIVE",
            "verifyConnectivity": True,
            "connectionConfig": {"topic": KAFKA_TOPIC},
            "storageBinding": {"offlineDatasourceId": doris_id},
            "schemaMetadata": {
                "tableName": "onchain_dex_trades",
                "fields": {
                    "tx_id": "STRING",
                    "chain": "STRING",
                    "currency": "STRING",
                    "pool_address": "STRING",
                    "dex_id": "STRING",
                    "wallet_address": "STRING",
                    "trader_tier": "STRING",
                    "biz_type": "STRING",
                    "volume_usd": "DECIMAL",
                    "liq_impact_bps": "DECIMAL",
                    "price_usd": "DECIMAL",
                    "event_time": "BIGINT",
                },
            },
        })
        print(f"  Datasources ACTIVE: sink={sink_id}, doris={doris_id}, lookup={lookup_id}, kafka={kafka_id}")

        def job_payload(with_cutover: bool) -> dict:
            jcfg = {
                "checkpointIntervalMs": 3000,
                "checkpointMinPauseMs": 1000,
                "pollIntervalMs": 2000,
                "maxOutOfOrdernessMs": 60000,
            }
            if with_cutover:
                jcfg["cutoverTs"] = cutoff_t0
            return {
                "jobCode": JOB_CODE,
                "jobName": "On-Chain Risk Sentinel & Early Alpha Engine",
                "flinkClusterId": default_by_type["FLINK"]["id"],
                "submissionMode": "SESSION_REST",
                "datasourceIds": [kafka_id],
                "sinkIds": [sink_id],
                "parallelism": args.parallelism,
                "jobConfig": jcfg,
            }

        def cancel_active_onchain_jobs() -> None:
            for j in api.api("GET", "/jobs"):
                if j["jobCode"] == JOB_CODE and j["status"] not in ("CANCELED", "FAILED", "FINISHED"):
                    api.api("POST", f"/jobs/{j['id']}/cancel")
                    wait_until(
                        "onchain job cancel",
                        lambda jid=j["id"]: api.api("POST", f"/jobs/{jid}/sync")["status"] in ("CANCELED", "FAILED", "FINISHED"),
                        timeout_sec=90,
                    )

        cancel_active_onchain_jobs()

        # Reset HBase sink table cleanly before T0 baseline write & replay so no partial attempt rows remain
        hbase_home = wsl_home_path(cfg, "BDP_WSL_HBASE_HOME", "bigdata/hbase")
        wsl_exec(
            f"{hbase_home}/bin/hbase shell -n <<'HBASE_EOF'\n"
            f"truncate '{HBASE_SINK_TABLE}'\n"
            f"exit\n"
            f"HBASE_EOF",
            timeout=120,
        )

        print(f"=== [2/4] Preparing Flink Job `{JOB_CODE}` & compiling/backfilling 4 On-Chain features ===")
        existing_jobs = {j["jobCode"]: j for j in api.api("GET", "/jobs")}
        existing_features = {f["featureCode"]: f for f in api.api("GET", "/features")}
        if JOB_CODE in existing_jobs:
            job_id = int(existing_jobs[JOB_CODE]["id"])
            print(f"  Reusing existing Flink Job #{job_id} (`{JOB_CODE}`) for rebackfill & T0 replay")
        else:
            init_job = api.api("POST", "/jobs", job_payload(with_cutover=False), timeout=180)
            job_id = int(init_job["id"])
            wait_until(
                "initial Flink job RUNNING",
                lambda: api.api("POST", f"/jobs/{job_id}/sync")["status"] == "RUNNING",
                timeout_sec=90,
            )
            print(f"  Initial Flink Job #{job_id} RUNNING (flinkJobId={init_job.get('flinkJobId')}) for dynamic feature binding")
        feature_ids: list[int] = []
        for spec in WINNING_FEATURES:
            code = spec["featureCode"]
            if code in existing_features:
                fid = int(existing_features[code]["id"])
                cur = existing_features[code]
                if spec["windowType"] == "LIFETIME" or cur.get("status") == 2 or cur.get("lifecycleStage") == "FAILED":
                    rebuilt = api.api("POST", f"/features/{fid}/rebackfill",
                                      {"expectedVersion": cur["version"], "cutoffTs": cutoff_t0}, timeout=180)
                    print(f"  Re-published existing {code} (#{fid}) -> backfill={rebuilt.get('backfillStatus')} stage={rebuilt.get('lifecycleStage')}")
                feature_ids.append(fid)
                continue

            draft_req = {
                "prompt": spec["prompt"],
                "featureCode": code,
                "featureName": spec["featureName"],
                "datasourceId": kafka_id,
                "sinkDatasourceId": sink_id,
                "jobId": job_id,
                "sourceTable": "onchain_dex_trades",
                "dimensions": spec["dimensions"],
                "metricType": spec["metricType"],
                "windowType": spec["windowType"],
                "amountField": spec["amountField"],
                "filterTypeValue": spec["filterTypeValue"],
                "lookupDatasourceIds": [lookup_id] if spec["useLookup"] else [],
            }
            if spec["windowSizeSeconds"]:
                draft_req["windowSizeSeconds"] = spec["windowSizeSeconds"]

            draft = api.api("POST", "/features/draft", draft_req)
            if not draft.get("validationResult", {}).get("valid"):
                raise RuntimeError(f"Draft preflight failed for {code}: {draft}")
            confirmed = api.api(
                "POST",
                f"/features/draft/{draft['draftId']}/confirm",
                {"expectedRevision": draft["revision"], "jobId": job_id, "cutoffTs": cutoff_t0,
                 "dryRunBackfill": False, "confirmedBy": args.username},
                timeout=180,
            )
            fid = int(confirmed["id"])
            feature_ids.append(fid)
            print(f"  Confirmed {code} (#{fid}) -> backfill={confirmed.get('backfillStatus')} stage={confirmed.get('lifecycleStage')}")

        print(f"=== [3/4] Redeploying Flink 2.3.1 Job `{JOB_CODE}` with T0 cutoverTs={cutoff_t0} for baseline replay ===")
        cancel_active_onchain_jobs()
        job = api.api("POST", "/jobs", job_payload(with_cutover=True), timeout=180)
        job_id = int(job["id"])
        print(f"  Submitted Replay Flink Job #{job_id} flinkJobId={job.get('flinkJobId')} attempt={job.get('activeAttemptId')}")

        def all_online():
            synced = api.api("POST", f"/jobs/{job_id}/sync")
            if synced["status"] in ("FAILED", "CANCELED"):
                raise RuntimeError(f"Flink job entered {synced['status']}: {synced.get('errorMessage')}")
            feats = [f for f in api.api("GET", "/features") if f["id"] in feature_ids]
            if len(feats) == len(feature_ids) and all(f.get("status") == 1 and f.get("lifecycleStage") == "ONLINE" for f in feats):
                return feats
            return None

        online_feats = wait_until("all 4 On-Chain features ONLINE after replay + checkpoint", all_online, timeout_sec=180)
        print(f"  ALL {len(online_feats)} ON-CHAIN FEATURES ARE ONLINE!")

        # Commit all post-T0 trades from Kafka + manifest into Doris (idempotent UNIQUE KEY(tx_id))
        # so Doris warehouse & online-vs-offline reconciliation reflect every live swap consumed by Flink!
        kafka_home = wsl_home_path(cfg, "BDP_WSL_KAFKA_HOME", "bigdata/kafka")
        bootstrap = shlex.quote(cfg.get("BDP_KAFKA_BOOTSTRAP", "127.0.0.1:9092"))
        raw_kafka = wsl_exec(
            f"{kafka_home}/bin/kafka-console-consumer.sh --bootstrap-server {bootstrap} "
            f"--topic '{KAFKA_TOPIC}' --from-beginning --timeout-ms 6000 2>/dev/null || true",
            timeout=60,
        )
        by_tx: dict[str, dict] = {t["tx_id"]: t for t in realtime_trades if int(t["event_time"]) > cutoff_t0}
        for line in raw_kafka.splitlines():
            line = line.strip()
            if not line.startswith("{"):
                continue
            try:
                ev = json.loads(line)
                if ev.get("tx_id") and int(ev.get("event_time", 0)) > cutoff_t0:
                    by_tx[ev["tx_id"]] = ev
            except Exception:
                continue
        post_t0_all = list(by_tx.values())
        if post_t0_all:
            vals = [
                f"({sql_str(t['tx_id'])},{sql_str(t['tx_hash'])},{sql_str(t['chain'])},{sql_str(t['currency'])},"
                f"{sql_str(t['pool_address'])},{sql_str(t['dex_id'])},{sql_str(t['wallet_address'])},"
                f"{sql_str(t['trader_tier'])},{sql_str(t['biz_type'])},{float(t['volume_usd']):.8f},"
                f"{float(t['liq_impact_bps']):.8f},{t['price_usd']},{int(t['block_number'])},{int(t['is_anomalous'])},{int(t['event_time'])})"
                for t in post_t0_all
            ]
            batch_insert(cfg, f"{ONCHAIN_DB}.onchain_dex_trades", vals)
            max_ev = max(int(t["event_time"]) for t in post_t0_all)
            sql_rows(cfg, f"INSERT INTO {ONCHAIN_DB}.bdp_etl_watermark VALUES ('onchain_dex_trades', {max_ev});")

        # Sync Feature Knowledge Base so AI Dialogue Studio knows all 4 new On-Chain features
        api.api("POST", "/knowledge/features/rebuild")

        print("=== [4/4] Querying live real-time feature values & running online-vs-offline verification ===")
        sample_queries = []
        by_code = {f["featureCode"]: f for f in online_feats}

        for p in pools[:6]:
            ck = f"chain={p['chain']}#currency={p['currency']}"
            buy_val = api.api(
                "POST",
                f"/features/{by_code['onchain_token_liq_weighted_buy_lifetime_sum']['id']}/query-value",
                {"dimensions": {"chain": p["chain"], "currency": p["currency"]}},
            )
            risk_val = api.api(
                "POST",
                f"/features/{by_code['onchain_pool_sell_impact_bps_24h_sum']['id']}/query-value",
                {"dimensions": {"chain": p["chain"], "currency": p["currency"]}},
            )
            std_val = api.api(
                "POST",
                f"/features/{by_code['onchain_token_trade_usd_24h_stddev']['id']}/query-value",
                {"dimensions": {"currency": p["currency"]}},
            )
            sample_queries.append({
                "pool": p["pair_name"],
                "chain": p["chain"],
                "tokenKey": p["currency"],
                "riskTier": p["risk_tier"],
                "reserveUsd": p["reserve_usd"],
                "liqWeight": p["liq_weight"],
                "compositeKey": ck,
                "liqWeightedBuyLifetime": {
                    "baseVal": buy_val.get("baseVal"),
                    "rtDelta": buy_val.get("rtDelta"),
                    "totalVal": buy_val.get("totalVal"),
                },
                "sellImpactBps24h": risk_val.get("totalVal"),
                "buyTradeStddev24h": std_val.get("totalVal"),
            })

        verify_summary = []
        for f in online_feats:
            vres = api.api("POST", f"/features/{f['id']}/verify", {"tolerance": 0.01, "sampleLimit": 15}, timeout=120)
            verify_summary.append({
                "featureCode": f["featureCode"],
                "verifyStatus": vres.get("verifyStatus"),
                "sampleCount": vres.get("sampleCount"),
                "mismatchCount": vres.get("mismatchCount"),
            })
            print(
                f"  Verify {f['featureCode']}: {vres.get('verifyStatus')} "
                f"(samples={vres.get('sampleCount')}, mismatches={vres.get('mismatchCount')})"
            )

        out = {
            "jobId": job_id,
            "jobCode": JOB_CODE,
            "flinkJobId": job.get("flinkJobId"),
            "cutoffT0": cutoff_t0,
            "onlineFeatures": [
                {
                    "id": f["id"],
                    "featureCode": f["featureCode"],
                    "featureName": f["featureName"],
                    "lifecycleStage": f["lifecycleStage"],
                    "backfillStatus": f["backfillStatus"],
                }
                for f in online_feats
            ],
            "reconciliation": verify_summary,
            "liveTokenSignals": sample_queries,
        }
        LIVE_VERIFY_REPORT.write_text(json.dumps(out, indent=2, ensure_ascii=False), encoding="utf-8")
        print(f"=== Saved live verification report to {LIVE_VERIFY_REPORT.name} ===")
        return 0
    finally:
        api.logout()


if __name__ == "__main__":
    raise SystemExit(main())
