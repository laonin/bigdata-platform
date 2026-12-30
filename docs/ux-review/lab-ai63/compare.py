"""R63. Exercise the BDP HTTP API against an isolated MySQL fixture and local Ollama only.

Run from the project root. The only argument is a trusted local build directory.
No real database URL, credentials, prompts or Worker metadata are accepted as arguments.
"""

import hashlib
import json
import os
import re
import secrets
import socket
import sys
from pathlib import Path
from urllib.request import HTTPCookieProcessor, ProxyHandler, build_opener

if __name__ != "__main__" or not __debug__ or len(sys.argv) != 2:
    raise SystemExit(
        "Use an unoptimized interpreter, one bundle path and a disposable test MySQL binary."
    )
if Path.cwd().resolve() != Path(__file__).resolve().parents[3]:
    raise SystemExit("Run from repository root")
sys.path[:0] = [
    str(Path.cwd() / name) for name in ["scripts", "offline-backfill-runner"]
]
import bdp_http_client as b
from run_ui_only_fixture import assert_closed, assert_quiet, serve, ui_database

bundle = Path(sys.argv[1]).resolve(strict=True)
assert re.fullmatch("r(62|63)-[a-z0-9]+|bundle-[a-f0-9]+", bundle.name)
assert bundle.parent in [
    (Path(os.environ["LOCALAPPDATA"]) / "BDP/workspace-18080").resolve(),
    (Path.cwd() / "target/qa").resolve(),
]
assert (bundle / "ui/index.html").is_file()
print(
    "Testing isolated bundle",
    bundle.name,
    hashlib.sha256((bundle / "platform.jar").read_bytes()).hexdigest()[:14],
)
with ui_database() as (conn, db), socket.socket() as reserve:
    reserve.bind(("127.0.0.1", 0))
    with socket.socket() as port_choice:
        port_choice.bind(("127.0.0.1", 0))
        port = port_choice.getsockname()[1]
    config = {
        k: v
        for k, v in os.environ.items()
        if not k.startswith(
            (
                "BDP_",
                "SPRING_",
                "MYSQL",
                "PYTHON",
                "UI_",
                "QA_",
                "JAVA_TOOL_OPTIONS",
                "JDK_JAVA_OPTIONS",
                "_JAVA_OPTIONS",
            )
        )
    }
    name = "ui_ai_" + secrets.token_hex(5)
    password = secrets.token_urlsafe(25)
    config.update(
        db,
        BDP_ADMIN_USERNAME=name,
        BDP_ADMIN_PASSWORD=password,
        BDP_BACKFILL_WORKER_SHARED_SECRET=secrets.token_urlsafe(32),
        BDP_BACKFILL_WORKER_URL="https://127.0.0.1:" + str(reserve.getsockname()[1]),
        BDP_SERVER_PORT=str(port),
        BDP_SECURITY_ENABLED="true",
        BDP_SECURITY_DEV_MODE="true",
        BDP_SECURITY_MASTER_KEY=secrets.token_hex(16),
        BDP_PYTHON_EXE=sys.executable,
        BDP_AI_PROVIDER="ollama",
        BDP_AI_OLLAMA_BASE_URL="http://127.0.0.1:11434",
        BDP_AI_OLLAMA_ALLOWED_HOSTS="127.0.0.1",
        BDP_AI_OLLAMA_MODEL="qwen3.5:9b",
        BDP_AI_OLLAMA_TIMEOUT_SECONDS="180",
        BDP_AI_OLLAMA_NUM_CTX="8192",
        BDP_AI_OLLAMA_THINK="false",
    )
    app = serve(bundle, port, config)
    print("QA signature", app.pid, port)
    try:
        with conn.cursor() as cur:
            cur.execute("USE uimeta")
            conn.begin()
            fixture = (
                Path.cwd() / "offline-backfill-runner/ui_only_fixture.sql"
            ).read_text(encoding="utf8")
            fixture = (
                fixture.replace("qa_kafka", "kafka_fin_ledger_rt")
                .replace("qa_events", "fin_ledger")
                .replace("qa_sink", "fin_ledger")
            )
            for sql in fixture.split(";"):
                if sql.strip():
                    cur.execute(sql)
            cur.execute(
                """update bdp_datasource set schema_metadata=json_set(schema_metadata,'$.fields.tx_id','STRING','$.fields.biz_type','STRING') where id=92 and datasource_code='kafka_fin_ledger_rt'"""
            )
            cur.execute(
                "select id from bdp_datasource where id in (5,85,92,521) order by id"
            )
            assert cur.fetchall() == ((5,), (85,), (92,), (521,))
            conn.commit()
        assert_quiet(conn)
        c = b.BdpApiClient("http://127.0.0.1:" + str(port), "default")
        c.opener = build_opener(
            ProxyHandler({}), b.NoRedirect(), HTTPCookieProcessor(c.jar)
        )
        c.login(name, password)
        try:
            state = c.api("GET", "/ai/status", timeout=22)
            print(
                "provider",
                [
                    (k, v)
                    for k, v in state.items()
                    if k
                    in (
                        "provider",
                        "providerId",
                        "available",
                        "modelName",
                        "model",
                        "enabled",
                        "status",
                        "skillVersion",
                    )
                ],
            )
            opts = {
                "datasourceId": 92,
                "sinkDatasourceId": 5,
                "storageType": "DORIS",
                "targetTable": "fin_ledger",
                "locale": "zh-CN",
            }
            signals = []
            cases = [
                ["我需要统计最近3天用户出金的最大金额"],
                ["最近三天每位用戶出金的最大金額"],
                ["近3天按用户统计出金最大金额"],
                ["过去3天，每个用户单笔出金最高是多少？"],
                ["帮我做一个特征：按 user_id 分组，取近 3 天出金的 amount 最大值"],
                ["按用户看这三天最大的那笔出金"],
                ["按用户统计最近3天出金最大金额，只看成功订单"],
                ["近3天按用户统计出金最大金额，仅统计大于5000的交易"],
                ["seedLegacy", "按照现有字段，纬度为userid，求amount的最大值"],
            ]
            for case, group in enumerate(cases, 1):
                sd = c.api("POST", "/ai/sessions", opts)
                sid = sd["sessionId"]
                if group[0] == "seedLegacy":
                    with conn.cursor() as hist:
                        hist.execute("SELECT DATABASE()")
                        assert hist.fetchone() == ("uimeta",)
                        hist.execute(
                            "SELECT turn_count FROM bdp_feature_ai_session WHERE session_id=%s",
                            (sid,),
                        )
                        assert hist.fetchone() == (0,)
                        for num, utterance in enumerate([cases[0][0], group[1]], 1):
                            hist.execute(
                                """INSERT INTO bdp_feature_ai_turn (session_id,turn_index,user_message,status,assistant_reply,clarification_questions_json,unsupported_constraints_json,validation_issues_json,model_name,skill_version,latency_ms,provider_id) VALUES (%s,%s,%s,'NEEDS_CLARIFICATION',%s,'[]','[]',%s,'qwen3.5:9b','bdp-feature-dev@1.1.0',1,'ollama')""",
                                (
                                    sid,
                                    num,
                                    utterance,
                                    "Please confirm the source fields.",
                                    json.dumps(
                                        [
                                            "Model targetTable does not match the selected sink"
                                        ]
                                    ),
                                ),
                            )
                        hist.execute(
                            """UPDATE bdp_feature_ai_session SET turn_count=2,current_intent_json=NULL, current_draft_id=NULL, skill_version='bdp-feature-dev@1.1.0' WHERE session_id=%s AND turn_count=0""",
                            (sid,),
                        )
                        assert hist.rowcount == 1
                        conn.commit()
                        print(
                            "Seeded two failed turns with no intent for this new QA session"
                        )
                    group = group[1:]
                for message in group:
                    result = c.api(
                        "POST",
                        "/ai/sessions/" + sid + "/turns",
                        dict(opts, message=message),
                        timeout=198,
                    )
                    intent = result.get("structuredIntent") or {}
                    draft = result.get("draft") or {}
                    metrics = [
                        intent.get(k)
                        for k in (
                            "metricType",
                            "amountField",
                            "dimensions",
                            "windowType",
                            "windowSizeSeconds",
                            "filterBizType",
                            "storageType",
                            "targetTable",
                            "sinkDatasourceId",
                            "useFxConversion",
                        )
                    ]
                    control = case in (7, 8)
                    ok = (
                        result["status"] == "READY_FOR_DRAFT"
                        and bool(draft)
                        and metrics
                        == [
                            "MAX",
                            "amount",
                            ["user_id"],
                            "ROLLING",
                            259200,
                            "WITHDRAW",
                            "DORIS",
                            "fin_ledger",
                            5,
                            False,
                        ]
                    )
                    print(
                        "case",
                        case,
                        "model",
                        result.get("modelName"),
                        "status",
                        result["status"],
                        "latency",
                        result["latencyMs"],
                        "ms",
                        "exact match",
                        ok,
                        "validation",
                        result.get("validationIssues"),
                    )
                    assert (
                        result["modelName"] == "qwen3.5:9b"
                        and result["providerId"] == "ollama"
                    )
                    if control:
                        assert not draft and result["status"] == "NEEDS_CLARIFICATION"
                    else:
                        signals.append(ok)
                    if draft:
                        assert (
                            draft.get("stage") == "DRAFT_REVIEW"
                            and draft.get("sinkDatasourceId") == 5
                        )
                        assert not control and ok, "silent semantic drift"
                        sql = draft.get("pythonScript", "")
                        assert (
                            draft["datasourceId"] == 92
                            and draft.get("scriptOrigin") == "COMPILER_TEMPLATE"
                        )
                        match = re.search('sql = f"""(.*?)"""', sql, re.DOTALL)
                        assert (
                            match
                            and '"bucket_duration_ms": 86400000' in sql
                            and '"window_size_seconds": 259200' in sql
                        )
                        form = " ".join(match[1].split())
                        assert (
                            form
                            == "SELECT '{CONFIG_HEADER['feature_code']}' AS feature_code, {composite_key_expr} AS composite_key, {dim_select_clause}, CAST(MAX(CAST(t.amount AS DECIMAL(38, 8))) AS DECIMAL(38, 8)) AS base_val, CAST(0 AS DECIMAL(38, 8)) AS rt_delta, {int(cutoff_ts)} AS cutoff_ts FROM {source} AS t WHERE t.event_time <= {int(cutoff_ts)} AND t.event_time >= {min_bucket} {dim_not_null_clause} AND UPPER(t.biz_type) = 'WITHDRAW' AND t.amount IS NOT NULL AND t.amount > 0 GROUP BY {dim_group_clause}"
                        ), form[:700]
                        print(
                            "compiler query matches the reviewed SELECT with UTC day buckets"
                        )
            print(
                "fresh exact matches",
                sum(signals[:6]),
                "/6",
                "legacy recovery",
                signals[-1],
            )
        finally:
            c.logout()
        with conn.cursor() as cur:
            cur.execute("select stage,count(*) from bdp_feature_draft group by stage")
            stages = cur.fetchall()
            assert all(row[0] == "DRAFT_REVIEW" for row in stages)
            print("draft check", stages)
            assert sum(row[1] for row in stages) == sum(signals)
        if bundle.name.startswith("r63-") or bundle.name.startswith("bundle-"):
            assert len(signals) == 7 and all(signals), (
                "one or more expected drafts failed"
            )
    finally:
        if app.poll() is None:
            app.terminate()
        app.wait(20)
        assert_closed(port)
print("AI QA and database closed")
