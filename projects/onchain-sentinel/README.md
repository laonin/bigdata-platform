# On-Chain Risk Sentinel & Early Alpha Radar (`onchain-sentinel`)

> **End-to-End Quantitative Streaming Strategy Project built on `bigdata-platform`**  
> Real-time Solana (`Raydium` / `PumpSwap`) & Ethereum (`Uniswap v3/v4`) DEX swap ingestion, historical Doris SQL factor backtesting, HBase liquidity-risk hot lookup, and Flink 2.3.1 + Groovy T0 offline-to-online stitched feature computation.

---

## 1. Architecture & Data Flow

```text
Public Mainnet DEX Feeds (Solana Raydium/PumpSwap + Ethereum Uniswap)
   │
   ├── [1] backtest_and_seed.py ──► Doris `onchain_analytics`
   │       • dim_onchain_pool_meta (12 live pools, reserve_usd, fdv_liq_ratio, risk_tier)
   │       • dim_token_liq_weight  (T0 offline lookup mirror for exact 0.00 reconciliation)
   │       • fact_pool_ohlcv_15m   (1,425 real 15-minute candles for factor backtesting)
   │       • onchain_dex_trades    (3,579+ real mainnet swaps with block_number & tx_hash)
   │       • ads_factor_backtest_summary & v_onchain_risk_alpha_radar
   │
   ├── [2] HBase 3.0.1 (`dim_onchain_token_profile`)
   │       • Dynamic pool depth safety weight (`cf:liq_weight`: 0.15 thin rug pool -> 1.00 deep pool)
   │       • Hot-loaded in Flink 2.3.1 without job restart (60s TTL cache)
   │
   ├── [3] realtime_crawler.py ──► Kafka 4.4.0 (`bdp_onchain_dex_trades_rt`, flat-json)
   │       • Continuous incremental mainnet swap streaming deduplicated by `tx_id`
   │
   └── [4] onboard_platform_features.py ──► BigData Platform (`http://127.0.0.1:18080`)
           • Isolated HTTPS+mTLS Python T0 Backfill (`<= cutoffT0`)
           • Flink 2.3.1 Streaming Engine (`bdp_onchain_sentinel_rt_job`) + Groovy Sandbox
           • Real-time feature sink in HBase (`bdp_onchain_rt_features`) + Online/Offline Verify
```

---

## 2. Empirical Historical Factor Backtest (`Doris SQL`)

Before deploying real-time streaming resources, `backtest_and_seed.py` crawled **12 active Solana & Ethereum DEX pools**, **1,425 historical 15-minute OHLCV candles** (`1,269` scored windows with full lookback + 3h forward horizon), and **3,579 real mainnet swap transactions**, evaluating **6 candidate factors** in Doris (`onchain_analytics.ads_factor_backtest_summary`):

| Factor Code | Category | Signals / Bars | Avg Fwd 1h Return | Avg Fwd 3h Return | 2h Crash (`<=-10%`) Rate | Signal Spread | Decision & Real-Time Feature Mapping |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| `F1_LIQ_WEIGHTED_BUY_INFLOW` | `ALPHA_POTENTIAL` | `508 / 1269` | `+10.83%` | `+33.16%` | **`46.65%`** | `+2.45%` | **SELECTED** -> `onchain_token_liq_weighted_buy_lifetime_sum` (`LIFETIME SUM` + HBase `liq_weight`) |
| `F2_VOL_ACCELERATION_SURGE` | `ALPHA_POTENTIAL` | `52 / 1269` | `+13.89%` | **`+43.42%`** | `50.00%` | **`+12.71%`** | **SELECTED** -> `onchain_chain_tier_buy_dod` (`PERIOD_COMPARE DOD`) |
| `F3_SELL_LIQUIDITY_IMPACT_BPS` | `ONCHAIN_RISK` | `346 / 1269` | `+19.03%` | `+52.07%` | **`52.02%`** | `+13.88%` | **SELECTED** -> `onchain_pool_sell_impact_bps_24h_sum` (`ROLLING 24h SUM`) |
| `F4_TRADE_DISPERSION_STDDEV` | `WASH_VS_WHALE` | `698 / 1269` | `+14.31%` | `+39.90%` | **`45.55%`** | `+9.67%` | **SELECTED** -> `onchain_token_trade_usd_24h_stddev` (`ROLLING 24h STDDEV`) |
| `F5_UNWEIGHTED_THIN_POOL_VOL` | `REJECTED_NOISE` | `31 / 1269` | `+2.13%` | **`-0.89%`** | **`74.19%`** | **`-31.61%`** | **REJECTED** — Raw volume without HBase pool-depth weighting suffers `74.19%` thin-pool rug/crash rate |
| `F6_NAIVE_15M_PRICE_CHASE` | `REJECTED_MEAN_REV` | `256 / 1269` | `+13.85%` | `+45.62%` | **`63.28%`** | `+14.91%` | **REJECTED** — Chasing `>= +8%` vertical 15m candles without whale dispersion incurs `63.28%` crash hazard |

### Key Quantitative Findings
1. **Why HBase Hot Liquidity Weighting (`F1` vs `F5`) Is Essential**: Raw buy volume spikes on thin pools (`reserve_usd < $50k`, `F5`) exhibit negative 3-hour expected return (`-0.89%`) and a **`74.19%` crash probability** within 2 hours. Weighting each swap dynamically by HBase `dim_onchain_token_profile` (`cf:liq_weight` from `0.15` to `1.00`) cuts crash incidence by **`27.54` percentage points** (`74.19% -> 46.65%`) while capturing `+33.16%` 3-hour upside.
2. **Bot Wash-Trading vs Genuine Whale Accumulation (`F4`)**: Uniform micro-swaps (`stddev ~ $0`) on newly launched pools (e.g., `SOL_JESUS_6RNU` with 150 swaps across 62 wallets and `$0` whale volume) indicate automated volume bots (`SUSPECT_BOT_WASH`), whereas high swap-size dispersion (`F4`) yields the lowest crash hazard (`45.55%`).
3. **Pool-Depth Sell Impact Basis Points (`F3`)**: Measuring sell volume normalized by pool USD reserve (`(volume_usd / reserve_usd) * 10,000 bps`) directly detects asymmetric dump pressure (`> 7,000` cumulative bps on `ETH_PEPEMAS_0X61` and `ETH_RIZOMAS_0X6C`) before price liquidity collapses.

---

## 3. Real-Time Streaming Features Deployed on `bigdata-platform`

| Feature Code | Window & Metric | Dimensions | HBase Hot Lookup | Quantitative Signal Role |
| :--- | :--- | :--- | :---: | :--- |
| `onchain_token_liq_weighted_buy_lifetime_sum` | `LIFETIME` / `SUM` (T0 Doris + Flink RT Delta) | `chain`, `currency` | `dim_onchain_token_profile` (`cf:liq_weight`) | Cumulative rug-filtered capital inflow per token |
| `onchain_pool_sell_impact_bps_24h_sum` | `ROLLING 24h` / `SUM` | `chain`, `currency` | None | Real-time dump & liquidity drain early warning (bps) |
| `onchain_token_trade_usd_24h_stddev` | `ROLLING 24h` / `STDDEV` (Welford state) | `currency` | None | Distinguishes uniform wash-trading bots from whale entries |
| `onchain_chain_tier_buy_dod` | `PERIOD_COMPARE` / `DOD` | `chain`, `trader_tier` | None | Cross-chain `WHALE` / `SMART_SIZED` / `RETAIL` momentum |

### Live Online-vs-Offline Reconciliation (`17,430` Mainnet Swaps, `CUTOVER_ACCEPTANCE`)

Verified via `POST /api/v1/features/{id}/verify` (`live_feature_verification.json`, Flink 2.3.1 + HBase 3.0.1 vs Doris 4.2.0 SQL recalculation):

| Feature Code | Lifecycle Stage | Backfill Status | Sample Keys Verified | Mismatches | Verification Result |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `onchain_token_liq_weighted_buy_lifetime_sum` | `ONLINE` | `READY` (mTLS T0) | `12 / 12` | **`0`** (`tolerance=0`) | **`PASSED`** |
| `onchain_pool_sell_impact_bps_24h_sum` | `ONLINE` | `NONE` | `12 / 12` | **`0`** (`tolerance=0`) | **`PASSED`** |
| `onchain_token_trade_usd_24h_stddev` | `ONLINE` | `NONE` | `12 / 12` | **`0`** | **`PASSED`** |
| `onchain_chain_tier_buy_dod` | `ONLINE` | `NONE` | `6 / 6` | **`0`** | **`PASSED`** |

---

## 4. Interactive Data Explorer Worksheet Queries

Paste the entire multi-SQL worksheet below into **Data Explorer -> Doris SQL** (`onchain_analytics` database) and press **`Ctrl+Enter`** on any statement (or highlight a statement to **Run Selected SQL** with full Doris SQL autocomplete):

```sql
-- 1. Empirical 6-Factor Historical Backtest Leaderboard
SELECT
    factor_code,
    category,
    sample_bars,
    top_signal_count,
    avg_fwd_1h_ret_pct,
    avg_fwd_3h_ret_pct,
    crash_10pct_hit_rate,
    signal_spread_pct,
    selected_for_realtime,
    realtime_feature_mapping
FROM onchain_analytics.ads_factor_backtest_summary
ORDER BY selected_for_realtime DESC, factor_code ASC;

-- 2. Live On-Chain Risk Sentinel & Early Alpha Radar
SELECT
    chain,
    token_key,
    pair_name,
    dex_id,
    sentinel_signal,
    risk_tier,
    reserve_usd,
    liq_weight,
    sampled_swaps,
    unique_wallets,
    liq_weighted_buy_usd,
    smart_whale_buy_usd,
    net_flow_usd,
    dump_impact_bps,
    swap_size_stddev_usd
FROM onchain_analytics.v_onchain_risk_alpha_radar
ORDER BY liq_weighted_buy_usd DESC;

-- 3. Whale & Smart-Money Order Flow Breakdown by Chain
SELECT
    chain,
    trader_tier,
    biz_type,
    COUNT(*) AS swap_count,
    ROUND(SUM(volume_usd), 2) AS total_usd,
    ROUND(AVG(liq_impact_bps), 2) AS avg_impact_bps
FROM onchain_analytics.onchain_dex_trades
GROUP BY chain, trader_tier, biz_type
ORDER BY total_usd DESC;
```

### HBase SQL Console Queries (**Data Explorer -> HBase -> SQL Console**)

```sql
-- Inspect dynamic token liquidity weights & risk tiers hot-loaded by Flink
SELECT * FROM dim_onchain_token_profile LIMIT 20

-- Inspect real-time stitched feature states written by Flink 2.3.1
SELECT * FROM bdp_onchain_rt_features LIMIT 50
```

---

## 5. Reproduction & Operations Commands

```bash
# 1. Crawl live Solana & Ethereum pools, 15m OHLCV, and mainnet swaps; run Doris backtest & seed HBase/Kafka
python projects/onchain-sentinel/backtest_and_seed.py

# 2. Onboard datasources, compile Groovy + Python T0 scripts, launch Flink job, and verify online/offline parity
#    (Requires BDP_ADMIN_USERNAME and BDP_ADMIN_PASSWORD set in .env or environment)
python projects/onchain-sentinel/onboard_platform_features.py --parallelism 2

# 3. Run continuous real-time DEX swap crawler into Kafka `bdp_onchain_dex_trades_rt` (& Doris sync)
python projects/onchain-sentinel/realtime_crawler.py --interval-sec 45 --sync-doris
```
