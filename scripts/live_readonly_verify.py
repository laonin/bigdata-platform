#!/usr/bin/env python3
"""Reconcile the live fin_ledger demo via read-only APIs and independent Doris SELECTs."""
import argparse
from decimal import Decimal

if __package__:
    from .bdp_http_client import CORE_FEATURES, BdpApiClient, add_client_options, client_password, identifier, settings, sql_rows
else:
    from bdp_http_client import CORE_FEATURES, BdpApiClient, add_client_options, client_password, identifier, settings, sql_rows


def parse_composite_key(ck: str) -> dict:
    dims = {}
    for part in ck.split("#"):
        if "=" in part:
            k, v = part.split("=", 1)
            dims[k.strip()] = v.strip()
    return dims


def build_readonly_doris_sql(feature: dict, database="bdp_demo") -> str:
    database = identifier(database)
    dims = [identifier(d) for d in feature["dimensions"]]
    if not dims:
        raise ValueError("Missing feature dimensions")
    metric = (feature.get("metricType") or "SUM").upper()
    window_type = (feature.get("windowType") or "LIFETIME").upper()
    win_sec = int(feature.get("windowSizeSeconds") or 0)
    has_fx = bool(feature.get("lookupDatasourceIds"))

    ck_expr = "CONCAT_WS('#', " + ", ".join(f"CONCAT('{d}=', CAST(t.{d} AS STRING))" for d in dims) + ")"
    val_expr = (
        "CAST(t.amount AS DECIMAL(38, 8)) * (CASE WHEN UPPER(t.currency) IN ('USD','USDT') "
        "THEN 1 ELSE COALESCE(CAST(fx.usd_rate AS DECIMAL(38, 8)), 0) END)"
        if has_fx
        else "CAST(t.amount AS DECIMAL(38, 8))"
    )
    join_sql = f"LEFT JOIN {database}.dim_fx_rate AS fx ON UPPER(t.currency) = UPPER(fx.currency)" if has_fx else ""
    where_sql = "WHERE UPPER(t.biz_type) = 'WITHDRAW' AND t.amount IS NOT NULL AND t.amount > 0"

    if metric in ("DOD", "MOM", "YOY"):
        bucket_ms = 86_400_000 if metric == "DOD" else 30 * 86_400_000
        offset_ms = bucket_ms * (12 if metric == "YOY" else 1)
        return (
            f"WITH filtered AS ("
            f"  SELECT {ck_expr} AS composite_key, FLOOR(t.event_time / {bucket_ms}) * {bucket_ms} AS bucket_epoch, {val_expr} AS metric_val "
            f"  FROM {database}.fin_ledger AS t {join_sql} {where_sql}"
            f"), bucketed AS ("
            f"  SELECT composite_key, bucket_epoch, SUM(metric_val) AS bucket_sum FROM filtered GROUP BY composite_key, bucket_epoch"
            f"), key_latest AS ("
            f"  SELECT composite_key, MAX(bucket_epoch) AS curr_bucket FROM bucketed GROUP BY composite_key"
            f") SELECT l.composite_key, "
            f"  CAST(CASE WHEN COALESCE(p.bucket_sum, 0) = 0 THEN 0.000000 "
            f"       ELSE ROUND((c.bucket_sum - p.bucket_sum) / p.bucket_sum, 6) END AS DECIMAL(38, 8)) AS expected_val "
            f"FROM key_latest AS l "
            f"INNER JOIN bucketed AS c ON l.composite_key = c.composite_key AND l.curr_bucket = c.bucket_epoch "
            f"LEFT JOIN bucketed AS p ON l.composite_key = p.composite_key AND (l.curr_bucket - {offset_ms}) = p.bucket_epoch "
            f"ORDER BY l.composite_key"
        )

    if window_type == "ROLLING" and win_sec > 0:
        bucket_ms = 60_000 if win_sec <= 3600 else (3_600_000 if win_sec <= 86400 else 86_400_000)
        span_minus = max(0, win_sec * 1000 - bucket_ms)
        agg = "COALESCE(STDDEV_POP(f.metric_val), 0)" if metric == "STDDEV" else "SUM(f.metric_val)"
        return (
            f"WITH filtered AS ("
            f"  SELECT {ck_expr} AS composite_key, {val_expr} AS metric_val, "
            f"         FLOOR(t.event_time / {bucket_ms}) * {bucket_ms} AS bucket_epoch "
            f"  FROM {database}.fin_ledger AS t {join_sql} {where_sql}"
            f"), key_anchors AS ("
            f"  SELECT composite_key, MAX(bucket_epoch) AS curr_bucket FROM filtered GROUP BY composite_key"
            f") SELECT f.composite_key, CAST({agg} AS DECIMAL(38, 8)) AS expected_val "
            f"FROM filtered AS f INNER JOIN key_anchors AS a ON f.composite_key = a.composite_key "
            f"WHERE f.bucket_epoch >= a.curr_bucket - {span_minus} AND f.bucket_epoch <= a.curr_bucket "
            f"GROUP BY f.composite_key ORDER BY f.composite_key"
        )

    group_by = ", ".join(f"t.{d}" for d in dims)
    agg = "COALESCE(STDDEV_POP(" + val_expr + "), 0)" if metric == "STDDEV" else f"SUM({val_expr})"
    return (
        f"SELECT {ck_expr} AS composite_key, CAST({agg} AS DECIMAL(38, 8)) AS expected_val "
        f"FROM {database}.fin_ledger AS t {join_sql} {where_sql} "
        f"GROUP BY {group_by} ORDER BY composite_key"
    )


def verify(client, cfg, tolerance, expected_features=CORE_FEATURES):
    reports = client.api("GET", "/ops/components")
    required = {"KAFKA", "HBASE", "FLINK", "DORIS"}
    healthy = required.issubset({r["componentType"] for r in reports if r["status"] == "UP"})
    for report in reports:
        print(f"{report['componentType']} {report['instanceCode']} {report['status']}")
        healthy &= report["status"] == "UP"

    features = client.api("GET", "/features")
    online = [f for f in features
              if type(f.get("status")) is int and f["status"] == 1 and f.get("lifecycleStage") == "ONLINE"]
    missing = set(expected_features) - {f["featureCode"] for f in online}
    if missing:
        print("Missing or not ONLINE: " + ", ".join(sorted(missing)))
    passed = (healthy and bool(online) and not missing and len(online) == len(features)
              and not any("FAILED" in str(f.get(key, "")).upper() for f in features
                          for key in ("lifecycleStage", "backfillStatus", "latestVerifyStatus", "verifyStatus")))
    for feature in online:
        fid = int(feature["id"])
        sql = build_readonly_doris_sql(feature, cfg.get("BDP_DORIS_DB", "bdp_demo"))
        rows = sql_rows(cfg, sql)
        mismatches = 0
        for key, expected in rows:
            value = client.api("POST", f"/features/{fid}/query-value",
                               {"dimensions": parse_composite_key(key)})
            actual = Decimal(str(value["totalVal"])) if value["found"] else None
            if actual is None or abs(actual - Decimal(expected)) > tolerance:
                mismatches += 1
                print(f"  DIFF {key} online={actual} expected={expected}")
        print(f"{feature['featureCode']} samples={len(rows)} mismatches={mismatches}")
        passed &= bool(rows) and mismatches == 0
    print(f"Components healthy={healthy}, online features={len(online)}/{len(features)}")
    return passed


def main(argv=None):
    cfg = settings()
    parser = argparse.ArgumentParser(description=__doc__)
    add_client_options(parser, cfg)
    parser.add_argument("--expected-features", default=",".join(CORE_FEATURES),
                        help="Comma-separated required codes. Empty checks all returned features only.")
    parser.add_argument("--tolerance", type=Decimal, default=cfg.get("BDP_VERIFY_TOLERANCE", "0.001"))
    args = parser.parse_args(argv)
    if not args.tolerance.is_finite() or args.tolerance < 0:
        parser.error("Expected a finite, non-negative tolerance")
    client = BdpApiClient(args.base_url, args.environment)
    expected = {code.strip() for code in args.expected_features.split(",") if code.strip()}
    client.login(args.username, client_password(args, cfg))
    try:
        return 0 if verify(client, cfg, args.tolerance, expected) else 1
    finally:
        client.logout()


if __name__ == "__main__":
    raise SystemExit(main())
