#!/usr/bin/env python3
"""
Continuous Real-Time On-Chain DEX Swap Crawler -> Kafka `bdp_onchain_dex_trades_rt` (& optional Doris sync).
Polls live Solana & Ethereum pools tracked in `seed_manifest.json`, deduplicates by `tx_id`,
and streams new mainnet swap events in BDP `flat-json` format (`table_name="onchain_dex_trades"`).
"""
from __future__ import annotations

import argparse
import json
import math
import re
import shlex
import subprocess
import sys
import time
from pathlib import Path

from backtest_and_seed import (
    KAFKA_TOPIC,
    ONCHAIN_DB,
    SEED_MANIFEST,
    batch_insert,
    classify_trader_tier,
    http_get_json,
    parse_iso_ms,
    sql_str,
    wsl_home_path,
)

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from bdp_http_client import settings, sql_rows  # noqa: E402


def produce_kafka_batch(cfg: dict, events: list[dict]) -> None:
    if not events:
        return
    kafka_home = wsl_home_path(cfg, "BDP_WSL_KAFKA_HOME", "bigdata/kafka")
    producer = f"{kafka_home}/bin/kafka-console-producer.sh"
    bootstrap = shlex.quote(cfg.get("BDP_KAFKA_BOOTSTRAP", "127.0.0.1:9092"))
    payload = ("\n".join(json.dumps(e, separators=(",", ":")) for e in events) + "\n").encode("utf-8")
    proc = subprocess.run(
        ["wsl", "-e", "bash", "-lc", f"{producer} --bootstrap-server {bootstrap} --topic {shlex.quote(KAFKA_TOPIC)}"],
        input=payload,
        capture_output=True,
        timeout=90,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"Kafka produce failed: {proc.stderr.decode('utf-8', errors='replace')[-300:]}")


def sync_doris_trades(cfg: dict, events: list[dict]) -> None:
    if not events:
        return
    vals = [
        f"({sql_str(t['tx_id'])},{sql_str(t['tx_hash'])},{sql_str(t['chain'])},{sql_str(t['currency'])},"
        f"{sql_str(t['pool_address'])},{sql_str(t['dex_id'])},{sql_str(t['wallet_address'])},"
        f"{sql_str(t['trader_tier'])},{sql_str(t['biz_type'])},{t['volume_usd']:.8f},"
        f"{t['liq_impact_bps']:.8f},{t['price_usd']},{t['block_number']},{t['is_anomalous']},{t['event_time']})"
        for t in events
    ]
    batch_insert(cfg, f"{ONCHAIN_DB}.onchain_dex_trades", vals)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--interval-sec", type=int, default=45)
    parser.add_argument("--max-cycles", type=int, default=0, help="0 = run indefinitely as daemon")
    parser.add_argument("--sync-doris", action="store_true", help="Also upsert newly crawled trades into Doris")
    args = parser.parse_args()

    if not SEED_MANIFEST.is_file():
        raise SystemExit(f"Run backtest_and_seed.py first ({SEED_MANIFEST} missing)")

    cfg = settings()
    manifest = json.loads(SEED_MANIFEST.read_text(encoding="utf-8"))
    pools = manifest["pools"]

    # Load recent tx_ids from Doris so we only emit genuinely new mainnet swaps
    existing = sql_rows(cfg, f"SELECT tx_id FROM {ONCHAIN_DB}.onchain_dex_trades ORDER BY event_time DESC LIMIT 200000;", timeout=90)
    seen_tx = {r[0] for r in existing if r}
    for t in manifest.get("realtimeTradesAfterT0", []):
        seen_tx.add(t["tx_id"])

    print(f"[OnChainCrawler] Watching {len(pools)} live Solana/ETH pools (known tx={len(seen_tx)}) -> Kafka `{KAFKA_TOPIC}`")
    cycle = 0
    while True:
        cycle += 1
        fresh_events: list[dict] = []
        now_ms = int(time.time() * 1000)
        for p in pools:
            chain = p["chain"]
            addr = p["pool_address"]
            token_key = p["currency"]
            reserve_usd = max(float(p["reserve_usd"]), 500.0)
            try:
                url = f"https://api.geckoterminal.com/api/v2/networks/{chain}/pools/{addr}/trades"
                data = http_get_json(url, retries=4)
                for tr in (data.get("data") or [])[:40]:
                    t_id = re.sub(r"[^A-Za-z0-9_.-]+", "_", str(tr.get("id") or ""))[:96]
                    if not t_id or t_id in seen_tx:
                        continue
                    t_attr = tr.get("attributes") or {}
                    vol_usd = float(t_attr.get("volume_in_usd") or 0.0)
                    if not math.isfinite(vol_usd) or vol_usd <= 0.01:
                        continue
                    seen_tx.add(t_id)
                    kind = str(t_attr.get("kind") or "buy").upper()
                    biz_type = "SELL" if kind == "SELL" else "BUY"
                    ev_ms = parse_iso_ms(t_attr.get("block_timestamp")) if t_attr.get("block_timestamp") else now_ms
                    impact_bps = max(0.0001, min(round((vol_usd / reserve_usd) * 10000.0, 6), 999999.0))
                    wallet = re.sub(r"[^A-Za-z0-9]+", "", str(t_attr.get("tx_from_address") or "unknown"))[:64] or "unknown"
                    tx_hash = re.sub(r"[^A-Za-z0-9]+", "", str(t_attr.get("tx_hash") or t_id))[:88]
                    block_num = int(t_attr.get("block_number") or 0)
                    t_price = float(
                        t_attr.get("price_to_in_usd")
                        if biz_type == "BUY"
                        else (t_attr.get("price_from_in_usd") or p["price_usd"]) or p["price_usd"]
                    )
                    if not math.isfinite(t_price) or t_price <= 0:
                        t_price = float(p["price_usd"])
                    fresh_events.append({
                        "table_name": "onchain_dex_trades",
                        "tx_id": t_id,
                        "tx_hash": tx_hash,
                        "chain": chain,
                        "currency": token_key,
                        "pool_address": addr,
                        "dex_id": p["dex_id"],
                        "wallet_address": wallet,
                        "trader_tier": classify_trader_tier(vol_usd),
                        "biz_type": biz_type,
                        "volume_usd": round(vol_usd, 4),
                        "liq_impact_bps": round(impact_bps, 4),
                        "price_usd": round(min(t_price, 1e12), 10),
                        "block_number": block_num,
                        "is_anomalous": 1 if t_attr.get("is_anomalous") else 0,
                        "event_time": ev_ms,
                    })
            except Exception as err:
                print(f"  [WARN] Poll {token_key} error: {err}", flush=True)
            time.sleep(2.15)

        fresh_events.sort(key=lambda r: (r["event_time"], r["tx_id"]))
        if fresh_events:
            try:
                produce_kafka_batch(cfg, fresh_events)
                if args.sync_doris:
                    sync_doris_trades(cfg, fresh_events)
                print(f"[Cycle #{cycle}] Emitted {len(fresh_events)} new live on-chain swaps to Kafka `{KAFKA_TOPIC}`", flush=True)
            except Exception as err:
                for ev in fresh_events:
                    seen_tx.discard(ev["tx_id"])
                print(f"[Cycle #{cycle}] [WARN] Transient sink write error (will retry next cycle): {err}", flush=True)
        else:
            print(f"[Cycle #{cycle}] Emitted 0 new live on-chain swaps to Kafka `{KAFKA_TOPIC}`", flush=True)

        if args.max_cycles > 0 and cycle >= args.max_cycles:
            break
        time.sleep(max(5, args.interval_sec))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
