#!/usr/bin/env python3
"""Register and probe GPT's two live isolated-netns Doris 5.0 3FE+3BE clusters (soak4h :29030 & rolling5 :34030)."""
import argparse
import json
from pathlib import Path

if __package__:
    from .bdp_http_client import ROOT, BdpApiClient, add_client_options, client_password, settings
else:
    from bdp_http_client import ROOT, BdpApiClient, add_client_options, client_password, settings

LIVE_DORIS5_CLUSTERS = (
    (
        "doris-5-soak4h",
        "Doris 5.0 Soak4h (3FE+3BE :29030)",
        "GPT live Doris 5.0 pressure-guard soak4h 3FE+3BE cluster via passive netns bridge",
        29030,
        28030,
        28040,
        ".doris5_password",
    ),
    (
        "doris-5-rolling5",
        "Doris 5.0 Rolling5 (3FE+3BE :34030)",
        "GPT live Doris 5.0 changelog-alter rolling5 3FE+3BE cluster via passive netns bridge",
        34030,
        33030,
        33040,
        ".doris5_rolling5_password",
    ),
)


def main(argv=None) -> int:
    cfg = settings()
    parser = argparse.ArgumentParser(description=__doc__)
    add_client_options(parser, cfg)
    args = parser.parse_args(argv)

    admin_pwd = client_password(args, cfg)
    if not admin_pwd:
        parser.error("Set BDP_ADMIN_PASSWORD in environment/.env or pass --password-env ENV_VAR_NAME")

    api = BdpApiClient(args.base_url, args.environment)
    api.login(args.username, admin_pwd)
    try:
        by_code = {cl.get("clusterCode"): cl for cl in api.api("GET", "/clusters")}
        results = []
        for code, name, desc, qport, hport, bport, pw_file in LIVE_DORIS5_CLUSTERS:
            d5_pwd = (ROOT / pw_file).read_text(encoding="utf-8").strip()
            payload = {
                "clusterType": "DORIS",
                "clusterCode": code,
                "clusterName": name,
                "description": desc,
                "isDefault": False,
                "connectionConfig": {
                    "feHost": "127.0.0.1",
                    "queryPort": qport,
                    "feHttpPort": hport,
                    "beHttpPort": bport,
                    "username": "root",
                    "tlsEnabled": False,
                },
                "secretConfig": {"password": d5_pwd},
                "verifyNow": True,
            }
            saved = (
                api.api("PUT", f"/clusters/{by_code[code]['id']}", payload)
                if code in by_code
                else api.api("POST", "/clusters", payload)
            )
            probe = api.api("POST", f"/ops/components/{code}/probe")
            results.append({
                "clusterId": saved.get("id"),
                "clusterCode": saved.get("clusterCode"),
                "detectedVersion": saved.get("detectedVersion"),
                "physicalClusterId": saved.get("physicalClusterId"),
                "opsStatus": probe.get("status"),
            })
        print(json.dumps(results, indent=2, ensure_ascii=False))
        return 0
    finally:
        api.logout()


if __name__ == "__main__":
    raise SystemExit(main())
