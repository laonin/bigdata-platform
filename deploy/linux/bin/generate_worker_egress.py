#!/usr/bin/env python3
"""Render both Linux egress layers from the same host/port inventory."""
import argparse
from ipaddress import IPv4Address
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]


def host(raw):
    address = IPv4Address(raw)
    if (address.is_loopback or address.is_link_local or address.is_unspecified
            or address.is_multicast or address.is_reserved):
        raise ValueError("Expected a unicast DNS or storage host")
    return str(address)


def render(config):
    dns = [host(value) for value in config["dns"]]
    storage = {host(key): ports for key, ports in config["storage"].items()}
    if not dns or not storage:
        raise ValueError("Provide DNS and storage hosts")
    pairs = []
    for address, ports in storage.items():
        if not ports or any(type(port) is not int or not 1 <= port <= 65535 for port in ports):
            raise ValueError("Invalid TCP port list")
        pairs.extend(f"{address} . {port}" for port in ports)

    unit = ROOT / "systemd/bdp-backfill-worker.service"
    nft = ROOT / "systemd/bdp-worker-egress.nft"
    hosts = sorted(set(dns) | set(storage) | {"127.0.0.1"})
    rules = "".join(f"IPAddressAllow={address}/32\n" for address in hosts)
    service, count = re.subn(r"(?m)^(?:IPAddressAllow=.*\n)+", rules, unit.read_text(encoding="utf-8"))
    if count != 1:
        raise ValueError("Expected a single systemd allowlist")
    policy = nft.read_text(encoding="utf-8")
    for name, entries in [("dns", [ip + "/32" for ip in dns]), ("offline_storage", pairs)]:
        pattern = r"(set allowed_" + name + r"_v4 \{[^}]*?elements = )\{[^}]*\}"
        body = "{\n            " + ",\n            ".join(entries) + "\n        }"
        policy, count = re.subn(pattern, lambda match: match[1] + body, policy)
        if count != 1:
            raise ValueError("Expected a single nftables set")
    return {unit: service, nft: policy}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    config = json.loads((ROOT / "conf/worker-egress.json").read_text(encoding="utf-8"))
    for path, expected in render(config).items():
        if args.check:
            if path.read_bytes() != expected.encode():
                raise SystemExit(f"Regenerate {path.name} from worker-egress.json")
        else:
            path.write_bytes(expected.encode())
