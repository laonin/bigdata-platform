#!/usr/bin/env python3
"""
Static, Structural, Syntax & Security Verification for BDP Deployment Packaging Artifacts
(deploy/verify_deploy_artifacts.py — OpenSpec Task 8.4)

Verifies:
1. All .sh, .nft, and .service files use strict LF line endings (no CRLF) and all .sh
   scripts pass POSIX `sh -n` syntax validation.
2. deploy/docker/Dockerfile defines multi-stage targets (ui-builder, maven-builder,
   bdp-server, bdp-backfill-worker) with non-root runtime users and mandatory --require-tls.
3. deploy/docker/docker-compose.yml strictly enforces the 3-network topology:
   - bdp-control-net (internal: true) -> ONLY mysql + bdp-server (worker NOT attached!)
   - bdp-server-egress-net (internal: false) -> ONLY bdp-server
   - bdp-worker-egress-net (internal: false, 172.28.240.0/24) -> bdp-server (172.28.240.2)
     and bdp-backfill-worker (172.28.240.10)
   - bdp-backfill-worker hardened (read_only, tmpfs /tmp, cap_drop ALL, no-new-privileges)
     and receives ZERO BDP_MASTER_KEY / BDP_MYSQL_PASSWORD / BDP_ADMIN_PASSWORD.
4. deploy/docker/enforce-worker-egress.sh targets ONLY -s 172.28.240.10/32 on BOTH
   DOCKER-USER (FORWARD) and INPUT (host local ports) chains, drops 169.254.169.254/32,
   has default DROP on both chains, supports --apply/--cleanup/--verify with idempotent
   tag `bdp-worker-egress`, and NEVER restricts -s 172.28.240.2 or -s 172.28.240.0/24.
5. deploy/linux/ assembly.xml, bin/*.sh, conf/*.example, systemd/*.service, and
   bdp-worker-egress.nft enforce IPAddressDeny=any, NoNewPrivileges=true, MemoryMax=,
   CPUQuota=, meta skuid "bdp-worker", and strict secret separation.
6. deploy/helm/bdp-platform/ templates enforce automountServiceAccountToken: false,
   readOnlyRootFilesystem: true, secret separation, default-deny worker-networkpolicy.yaml
   (Ingress server:8443 + Egress whitelist blocking 169.254.169.254/32), flink-rbac.yaml,
   NOTES.txt 4-way network test checklist, plus yarn-cdh/README.md & DEPENDENCY_MATRIX.md.
"""
from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any, Dict, List, Optional

import yaml


DEPLOY_DIR = Path(__file__).resolve().parent
REPO_ROOT = DEPLOY_DIR.parent


def find_posix_sh() -> Optional[str]:
    git_exe = shutil.which("git")
    git_root = Path(git_exe).resolve().parent.parent if git_exe else None
    candidates = [
        os.environ.get("BDP_GIT_BASH", ""),
        shutil.which("sh"),
        str(git_root / "bin" / "sh.exe") if git_root else "",
        str(git_root / "usr" / "bin" / "sh.exe") if git_root else "",
        r"C:\Program Files\Git\bin\sh.exe",
        r"C:\Program Files\Git\usr\bin\sh.exe",
    ]
    for cand in candidates:
        if cand and Path(cand).is_file():
            return cand
    return None


class ShellSyntaxAndLineEndingTests(unittest.TestCase):
    SHELL_SCRIPTS = [
        DEPLOY_DIR / "docker" / "enforce-worker-egress.sh",
        DEPLOY_DIR / "linux" / "bin" / "start.sh",
        DEPLOY_DIR / "linux" / "bin" / "stop.sh",
        DEPLOY_DIR / "linux" / "bin" / "status.sh",
    ]

    UNIX_CONFIG_FILES = [
        *SHELL_SCRIPTS,
        DEPLOY_DIR / "linux" / "systemd" / "bdp-platform.service",
        DEPLOY_DIR / "linux" / "systemd" / "bdp-backfill-worker.service",
        DEPLOY_DIR / "linux" / "systemd" / "bdp-worker-egress.nft",
    ]

    def test_strict_lf_line_endings(self) -> None:
        for path in self.UNIX_CONFIG_FILES:
            self.assertTrue(path.is_file(), f"Missing expected artifact: {path}")
            raw = path.read_bytes()
            self.assertNotIn(b"\r", raw, f"CRLF/CR detected in {path}; must use strict LF line endings!")

    def test_shell_scripts_pass_sh_n_syntax_validation(self) -> None:
        sh_bin = find_posix_sh()
        self.assertIsNotNone(sh_bin, "POSIX sh binary not found on host to run `sh -n` validation")
        assert sh_bin is not None
        for script in self.SHELL_SCRIPTS:
            proc = subprocess.run(
                [sh_bin, "-n", str(script)],
                capture_output=True,
                text=True,
                encoding="utf-8",
                timeout=10,
            )
            self.assertEqual(
                proc.returncode,
                0,
                f"`sh -n` failed for {script}: {proc.stderr or proc.stdout}",
            )


class DockerArtifactsVerificationTests(unittest.TestCase):
    def test_docker_build_context_allowlist(self):
        ignore = REPO_ROOT / ".dockerignore"
        self.assertTrue(ignore.is_file())
        rules = [s.strip() for s in ignore.read_text(encoding="utf-8").splitlines()
                 if s.strip() and not s.startswith("#")]
        self.assertEqual(rules[0], "**")
        last_include = max(i for i, rule in enumerate(rules) if rule.startswith("!"))
        for item in (".env", ".env.*", "**/.env*", "**/*.env", "backups/", "flink-share/", "**/target/",
                     "openspec/", "scripts/", ".git/", "**/node_modules/", "platform-ui/dist/", "*.log",
                     "**/*.key", "**/*.crt", "**/*.csr", "**/*.pem", "**/*.p12", "**/*.jks", "**/*.keytab"):
            self.assertIn(item, rules[last_include + 1:])
        dockerfile = (DEPLOY_DIR / "docker/Dockerfile").read_text(encoding="utf-8")
        self.assertNotRegex(dockerfile, r"(?im)^\s*(?:COPY|ADD)\s+(?:--\S+\s+)*\./?\s")
        modules = ET.parse(REPO_ROOT / "pom.xml").findall("./{*}modules/{*}module")
        self.assertEqual(len(modules), 9)
        self.assertIn("platform-offline-scheduler", [module.text for module in modules])
        allowed = {"pom.xml", *("platform-ui/" + name for name in (
            "package*.json", "tsconfig*.json", "vite.config.*", "postcss.config.*", "tailwind.config.*",
            "index.html", "src/")), *("offline-backfill-runner/" + name for name in (
                "requirements.txt", "backfill_runner.py", "worker_server.py",
                "offline_executor.py", "offline_dispatch.py", "offline_process.py", "offline_sql.py",
                "requirements-offline.txt"))}
        for module in modules:
            allowed.update({f"{module.text}/pom.xml", f"{module.text}/src/"})
        copied = set()
        for line in dockerfile.splitlines():
            if re.match(r"^\s*(COPY|ADD)\s", line, re.I) and "--from=" not in line:
                copied.update(arg for arg in line.split()[1:-1] if not arg.startswith("--"))
        self.assertEqual(copied, allowed)
        self.assertEqual({s[1:] for s in rules if s.startswith("!")},
                         {s + "**" if s.endswith("/") else s for s in allowed})

    def test_dockerfile_multistage_non_root_and_tls_worker(self) -> None:
        dockerfile = (DEPLOY_DIR / "docker" / "Dockerfile").read_text(encoding="utf-8")
        for stage in ("AS ui-builder", "AS maven-builder", "AS bdp-server", "AS bdp-backfill-worker"):
            self.assertIn(stage, dockerfile)
        self.assertIn("USER 10001:10001", dockerfile)
        self.assertIn("USER 10002:10002", dockerfile)
        self.assertIn("--require-tls", dockerfile)
        self.assertNotIn("BDP_MASTER_KEY=", dockerfile)

    def test_docker_compose_three_network_topology_and_secret_separation(self) -> None:
        compose_path = DEPLOY_DIR / "docker" / "docker-compose.yml"
        doc: Dict[str, Any] = yaml.safe_load(compose_path.read_text(encoding="utf-8"))

        networks = doc.get("networks", {})
        self.assertEqual(
            set(networks.keys()),
            {"bdp-control-net", "bdp-server-egress-net", "bdp-worker-egress-net"},
        )
        self.assertIs(networks["bdp-control-net"].get("internal"), True)
        self.assertIs(networks["bdp-server-egress-net"].get("internal"), False)
        self.assertIs(networks["bdp-worker-egress-net"].get("internal"), False)

        ipam_cfg = networks["bdp-worker-egress-net"]["ipam"]["config"]
        subnets = [entry.get("subnet") for entry in ipam_cfg]
        self.assertIn("172.28.240.0/24", subnets)

        services = doc.get("services", {})
        self.assertEqual(set(services.keys()), {"mysql", "bdp-server", "bdp-backfill-worker"})

        # 1. mysql ONLY in bdp-control-net
        mysql_nets = services["mysql"]["networks"]
        self.assertEqual(set(mysql_nets), {"bdp-control-net"})

        # 2. bdp-server in all 3 networks, pinned to 172.28.240.2 on bdp-worker-egress-net
        server_svc = services["bdp-server"]
        server_nets = server_svc["networks"]
        self.assertEqual(
            set(server_nets.keys()),
            {"bdp-control-net", "bdp-server-egress-net", "bdp-worker-egress-net"},
        )
        self.assertEqual(server_nets["bdp-worker-egress-net"]["ipv4_address"], "172.28.240.2")
        self.assertEqual(server_svc["environment"]["BDP_BACKFILL_WORKER_URL"], "https://172.28.240.10:8443")

        # 3. bdp-backfill-worker ONLY in bdp-worker-egress-net at 172.28.240.10 (NOT in bdp-control-net!)
        worker_svc = services["bdp-backfill-worker"]
        worker_nets = worker_svc["networks"]
        self.assertNotIn("bdp-control-net", worker_nets)
        self.assertNotIn("bdp-server-egress-net", worker_nets)
        self.assertEqual(set(worker_nets.keys()), {"bdp-worker-egress-net"})
        self.assertEqual(worker_nets["bdp-worker-egress-net"]["ipv4_address"], "172.28.240.10")

        # Hardening flags on worker container
        self.assertIs(worker_svc.get("read_only"), True)
        self.assertIn("/tmp", worker_svc.get("tmpfs", []))
        self.assertIn("ALL", worker_svc.get("cap_drop", []))
        self.assertIn("no-new-privileges:true", worker_svc.get("security_opt", []))

        # Secret isolation on worker container
        worker_env = worker_svc.get("environment", {})
        for forbidden_key in ("BDP_MASTER_KEY", "BDP_MYSQL_PASSWORD", "BDP_MYSQL_ROOT_PASSWORD", "BDP_ADMIN_PASSWORD"):
            self.assertNotIn(forbidden_key, worker_env)
            self.assertNotIn(forbidden_key, json_or_str(worker_svc))

    def test_enforce_worker_egress_dual_chain_positive_and_negative_rules(self):
        script = (DEPLOY_DIR / "docker/enforce-worker-egress.sh").read_text(encoding="utf-8")
        for token in ("--apply", "--cleanup", "--remove", "--verify", "bdp-worker-egress",
                      "WORKER_IP=172.28.240.10/32", "BDP_WKR_FWD_", "BDP_WKR_IN_", "trap rollback",
                      "default-drop-input", "default-drop-forward", "169.254.169.254/32"):
            self.assertIn(token, script)
        apply = script.split("apply_rules() {", 1)[1]
        steps = ["validate_config", "snapshot_rules", "build_chains", "jump -I DOCKER-USER",
                 "jump -I INPUT", "verify_rules", "retire_snapshot"]
        self.assertEqual([apply.index(s) for s in steps], sorted(apply.index(s) for s in steps))
        self.assertNotRegex(script, r"\beval\s|[ ]-s 172\.28\.240\.(?:0|2)/")

    def test_enforce_worker_egress_live_mock_iptables_execution(self):
        sh_bin = find_posix_sh()
        self.assertIsNotNone(sh_bin)
        script = DEPLOY_DIR / "docker/enforce-worker-egress.sh"
        # Model the filter table and save it after every mutation. Never invoke host Netfilter.
        mock = r'''
import json, os, sys
from pathlib import Path
args = sys.argv[1:]
cmd = " ".join(args)
state = Path("table.json")
table = json.loads(state.read_text())
with open("calls.log", "a") as log:
    print(cmd, file=log)
if os.environ.get("FAIL_MATCH") and os.environ["FAIL_MATCH"] in cmd:
    sys.exit(42)
if args == ["-S"]:
    for name, rules in table.items():
        print("-P " + name + " ACCEPT" if name in ("FORWARD", "INPUT") else "-N " + name)
    for name, rules in table.items():
        for rule in rules:
            print("-A", name, rule)
    sys.exit(0)
op, chain, *tail = args
rule = " ".join(tail)
if op == "-N":
    assert chain not in table
    table[chain] = []
elif op == "-A":
    table[chain].append(rule)
elif op == "-I":
    assert tail[0] == "1" and tail[-1] in table
    table[chain].insert(0, " ".join(tail[1:]))
elif op == "-D":
    table[chain].remove(rule)
elif op in ("-F", "-X"):
    assert not any(r.endswith("-j " + chain) for rules in table.values() for r in rules)
    if op == "-F":
        table[chain].clear()
    else:
        assert not table[chain]
        del table[chain]
else:
    raise ValueError(cmd)
state.write_text(json.dumps(table))
with open("events.jsonl", "a") as events:
    print(json.dumps([cmd, table]), file=events)
'''
        with tempfile.TemporaryDirectory() as directory:
            tmp = Path(directory)
            shim = tmp / "mock_iptables.sh"
            shim.write_bytes(b'#!/bin/sh\nexec "$TEST_PYTHON" mock_iptables.py "$@"\n')
            shim.chmod(0o755)
            (tmp / "mock_iptables.py").write_text(mock, encoding="utf-8")
            initial = {"FORWARD": ["-j DOCKER-USER"], "DOCKER-USER": ["-j RETURN"], "INPUT": ["-j ACCEPT"]}
            state = tmp / "table.json"
            state.write_text(json.dumps(initial))
            calls = tmp / "calls.log"
            events = tmp / "events.jsonl"
            env = {k: os.environ[k] for k in ("PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP") if k in os.environ}
            env.update(IPTABLES_BIN="./mock_iptables.sh", TEST_PYTHON=Path(sys.executable).as_posix(),
                       BDP_SKIP_ROOT_CHECK="1", BDP_WORKER_DNS_IPS="10.0.0.2/32",
                       BDP_OFFLINE_STORAGE_CIDRS="10.20.30.10/32:tcp:9030,10.20.40.0/24:tcp:2181",
                       BDP_HOST_OFFLINE_STORAGE_PORTS="", MSYS2_ARG_CONV_EXCL="*")

            def run(mode="--apply", success=True, **options):
                result = subprocess.run([sh_bin, script.as_posix(), mode], env=dict(env, **options),
                                        cwd=tmp, capture_output=True, text=True, timeout=60)
                self.assertEqual(result.returncode == 0, success, result.stderr)
                return json.loads(state.read_text())

            def protected(table):
                children = []
                for parent, kind in (("DOCKER-USER", "forward"), ("INPUT", "input")):
                    jump = table[parent][0]
                    child = jump.split()[-1]
                    self.assertEqual(jump, "-s 172.28.240.10/32 -m comment --comment bdp-worker-egress:dispatch -j " + child)
                    self.assertTrue(all(r.startswith("-s 172.28.240.10/32 ") for r in table[child]))
                    self.assertEqual(table[child][-1], "-s 172.28.240.10/32 -m comment --comment "
                                     f"bdp-worker-egress:default-drop-{kind} -j DROP")
                    children.append(child)
                return children

            old = run()
            fwd, host = protected(old)
            self.assertEqual(len(old[host]), 1)
            self.assertEqual(len(old[fwd]), 7)
            for rule, expected in zip(old[fwd], ("-d 172.28.240.2/32 -m conntrack --ctstate ESTABLISHED,RELATED",
                                                  "-d 169.254.169.254/32", "-d 10.0.0.2/32 -p udp --dport 53",
                                                  "-d 10.0.0.2/32 -p tcp --dport 53",
                                                  "-d 10.20.30.10/32 -p tcp --dport 9030",
                                                  "-d 10.20.40.0/24 -p tcp --dport 2181")):
                self.assertIn(expected, rule)
                self.assertTrue(rule.endswith("-j DROP" if "169.254" in expected else "-j ACCEPT"))
            self.assertEqual(run("--verify"), old)
            previous_calls = calls.read_bytes()
            for bad in ("0.0.0.0/0:tcp:443", "169.254.169.254/32:tcp:80", "10.2.3.4/33:udp:80",
                        "999.0.0.1:tcp:20", "1.2.3.4:tcp:80:90", "1.2.3.4:tcp:80,", "1.2.3.4:x:80"):
                self.assertEqual(run(success=False, BDP_OFFLINE_STORAGE_CIDRS=bad), old)
            self.assertEqual(run(success=False, BDP_WORKER_DNS_IPS="1.2.3"), old)
            self.assertEqual(run(success=False, BDP_HOST_OFFLINE_STORAGE_PORTS="80,65536"), old)
            self.assertEqual(calls.read_bytes(), previous_calls)
            events.write_text("")
            for match in ("--dport 2181", "default-drop-input", "-I INPUT"):
                calls.write_text("")
                self.assertEqual(run(success=False, FAIL_MATCH=match), old)
                self.assertIn(match, calls.read_text())
            updated = run(BDP_HOST_OFFLINE_STORAGE_PORTS="9030")
            new_fwd, new_host = protected(updated)
            self.assertIn("--dport 9030", updated[new_host][1])
            self.assertNotIn(fwd, updated)
            self.assertNotIn(host, updated)
            for line in events.read_text().splitlines():
                command, snapshot = json.loads(line)
                live = protected(snapshot)
                if command.startswith("-D ") and command.split()[-1] in (fwd, host):
                    self.assertEqual(live, [new_fwd, new_host])
            self.assertEqual(run("--verify"), updated)
            self.assertEqual(run("--remove"), initial)
            self.assertEqual(run("remove"), initial)
            self.assertEqual(run("--cleanup"), initial)

    def test_docker_env_example_completeness(self) -> None:
        env_example = (DEPLOY_DIR / "docker" / ".env.example").read_text(encoding="utf-8")
        for required_var in (
            "BDP_SECURITY_DEV_MODE=false",
            "BDP_BACKFILL_MODE=ISOLATED_WORKER",
            "BDP_MASTER_KEY=",
            "BDP_ADMIN_USERNAME=",
            "BDP_ADMIN_PASSWORD=",
            "BDP_WORKER_SHARED_SECRET=",
            "BDP_OFFLINE_STORAGE_CIDRS=",
            "BDP_HOST_OFFLINE_STORAGE_PORTS=",
        ):
            self.assertIn(required_var, env_example)


class LinuxAndSystemdVerificationTests(unittest.TestCase):
    def test_same_linux_hosts_and_generated_files(self) -> None:
        linux = DEPLOY_DIR / "linux"
        subprocess.run([sys.executable, str(linux / "bin/generate_worker_egress.py"), "--check"], check=True)
        unit = (linux / "systemd/bdp-backfill-worker.service").read_text(encoding="utf-8")
        nft = (linux / "systemd/bdp-worker-egress.nft").read_text(encoding="utf-8")
        allowed = set(re.findall(r"^IPAddressAllow=([\d.]+)/32$", unit, re.M))
        targets = set(re.findall(r"^\s+([\d.]+)(?:/32| \. \d+)", nft, re.M))
        self.assertEqual(allowed, targets | {"127.0.0.1"})
        self.assertFalse({"0.0.0.0","169.254.169.254"} & allowed)

    def test_maven_assembly_descriptor_structure(self) -> None:
        assembly_path = DEPLOY_DIR / "linux" / "assembly.xml"
        tree = ET.parse(assembly_path)
        root = tree.getroot()
        ns = {"asm": "http://maven.apache.org/ASSEMBLY/2.2.0"}
        formats = [el.text for el in root.findall("./asm:formats/asm:format", ns)]
        self.assertIn("tar.gz", formats)

        out_dirs = {el.text for el in root.findall("./asm:fileSets/asm:fileSet/asm:outputDirectory", ns)}
        self.assertEqual(out_dirs, {"bin", "conf", "lib", "runner", "systemd"})

    def test_worker_env_and_systemd_isolation(self) -> None:
        platform_env = (DEPLOY_DIR / "linux" / "conf" / "bdp-platform.env.example").read_text(encoding="utf-8")
        worker_env = (DEPLOY_DIR / "linux" / "conf" / "bdp-worker.env.example").read_text(encoding="utf-8")
        self.assertIn("BDP_MASTER_KEY=", platform_env)
        self.assertNotIn("BDP_MASTER_KEY", worker_env)
        self.assertNotIn("BDP_MYSQL_PASSWORD", worker_env)
        self.assertNotIn("BDP_ADMIN_PASSWORD", worker_env)

        worker_unit = (DEPLOY_DIR / "linux" / "systemd" / "bdp-backfill-worker.service").read_text(encoding="utf-8")
        for directive in (
            "User=bdp-worker",
            "Group=bdp-worker",
            "IPAddressDeny=any",
            "IPAddressAllow=",
            "ProtectSystem=strict",
            "ProtectHome=true",
            "PrivateTmp=true",
            "NoNewPrivileges=true",
            "MemoryMax=2G",
            "CPUQuota=150%",
            "--require-tls",
        ):
            self.assertIn(directive, worker_unit)
        self.assertNotIn("BDP_MASTER_KEY", worker_unit)
        self.assertNotIn("bdp-platform.env", worker_unit)

        nft_policy = (DEPLOY_DIR / "linux" / "systemd" / "bdp-worker-egress.nft").read_text(encoding="utf-8")
        self.assertIn('meta skuid != "bdp-worker" accept', nft_policy)
        self.assertIn("169.254.169.254/32 counter drop", nft_policy)
        self.assertIn("counter drop", nft_policy)


class HelmAndDocsVerificationTests(unittest.TestCase):
    HELM_DIR = DEPLOY_DIR / "helm" / "bdp-platform"

    def test_helm_chart_and_values_yaml_valid(self) -> None:
        chart = yaml.safe_load((self.HELM_DIR / "Chart.yaml").read_text(encoding="utf-8"))
        values = yaml.safe_load((self.HELM_DIR / "values.yaml").read_text(encoding="utf-8"))
        self.assertEqual(chart["name"], "bdp-platform")
        self.assertIs(values["security"]["devMode"], False)
        self.assertEqual(values["security"]["backfillMode"], "ISOLATED_WORKER")
        self.assertIs(values["worker"]["networkPolicy"]["enabled"], True)
        self.assertGreaterEqual(len(values["worker"]["egress"]["allowedOfflineStorage"]), 1)

    def test_helm_worker_deployment_and_networkpolicy_invariants(self) -> None:
        worker_deploy = (self.HELM_DIR / "templates" / "worker-deployment.yaml").read_text(encoding="utf-8")
        self.assertIn("automountServiceAccountToken: false", worker_deploy)
        self.assertIn("readOnlyRootFilesystem: true", worker_deploy)
        self.assertIn("runAsNonRoot: true", worker_deploy)
        self.assertIn("allowPrivilegeEscalation: false", worker_deploy)
        self.assertIn('"--require-tls"', worker_deploy)
        self.assertNotIn("BDP_MASTER_KEY", worker_deploy)
        self.assertNotIn("BDP_MYSQL_PASSWORD", worker_deploy)
        self.assertNotIn("serverSecretName", worker_deploy)

        netpol = (self.HELM_DIR / "templates" / "worker-networkpolicy.yaml").read_text(encoding="utf-8")
        self.assertIn("kind: NetworkPolicy", netpol)
        self.assertIn("- Ingress", netpol)
        self.assertIn("- Egress", netpol)
        self.assertIn("bdp-platform.serverSelectorLabels", netpol)
        self.assertIn("allowedOfflineStorage", netpol)
        self.assertIn("169.254.169.254/32", netpol)
        self.assertIn("0.0.0.0/0", netpol)

        helpers = (self.HELM_DIR / "templates" / "_helpers.tpl").read_text(encoding="utf-8")
        self.assertIn("app.kubernetes.io/component: server", helpers)
        self.assertIn("app.kubernetes.io/component: worker", helpers)

        rbac = (self.HELM_DIR / "templates" / "flink-rbac.yaml").read_text(encoding="utf-8")
        self.assertIn("kind: Role", rbac)
        self.assertIn("kind: RoleBinding", rbac)

        notes = (self.HELM_DIR / "templates" / "NOTES.txt").read_text(encoding="utf-8")
        self.assertIn("EXPERIMENTAL", notes.upper())
        for test_num in ("Test 1", "Test 2", "Test 3", "Test 4"):
            self.assertIn(test_num, notes)

    def test_submission_tools_minimum_secret_access_and_mounts(self) -> None:
        dockerfile = (DEPLOY_DIR / "docker/Dockerfile").read_text(encoding="utf-8")
        self.assertIn("/usr/local/bin/kubectl", dockerfile)
        self.assertIn("test -x /opt/flink/bin/flink", dockerfile)
        role = (self.HELM_DIR / "templates/flink-rbac.yaml").read_text(encoding="utf-8")
        rules = yaml.safe_load("rules:" + role.split("rules:")[1].split("---")[0])["rules"]
        self.assertEqual([r["verbs"] for r in rules if "secrets" in r["resources"]], [["create", "delete"]])
        server = (self.HELM_DIR / "templates/server-deployment.yaml").read_text(encoding="utf-8")
        self.assertIn("flinkShare.existingClaim",server)
        self.assertIn("BDP_FLINK_RUNTIME_DIR",server)
        compose = yaml.safe_load((DEPLOY_DIR / "docker/docker-compose.yml").read_text(encoding="utf-8"))
        self.assertIn("/mnt/bdp-attempts", str(compose["services"]["bdp-server"]["volumes"]))
        self.assertNotIn("bdp-attempts", str(compose["services"]["bdp-backfill-worker"]))
        unit = (DEPLOY_DIR / "linux/systemd/bdp-platform.service").read_text(encoding="utf-8")
        self.assertIn("ReadWritePaths=-/mnt/bdp-attempts",unit)

    def test_yarn_guide_and_dependency_matrix_docs(self) -> None:
        yarn_doc = (DEPLOY_DIR / "yarn-cdh" / "README.md").read_text(encoding="utf-8")
        for token in ("HADOOP_CONF_DIR", "YARN_CONF_DIR", "KeytabMaterializer", "ssl.truststore.type=PEM", "Experimental"):
            self.assertIn(token, yarn_doc)

        dep_matrix = (DEPLOY_DIR / "DEPENDENCY_MATRIX.md").read_text(encoding="utf-8")
        for token in ("flink-connector-kafka", "provided", "hbase-shaded-client", "plugins", "checkpoint"):
            self.assertIn(token, dep_matrix)


def json_or_str(obj: Any) -> str:
    return str(obj)


if __name__ == "__main__":
    unittest.main(verbosity=2)
