"""Compile only the QA probes. No Maven, app startup, network, settings or database files."""
from pathlib import Path
import argparse
import hashlib
import os
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
parser = argparse.ArgumentParser()
parser.add_argument("case", choices=["rules", "claim", "both"], nargs="?", default="both")
parser.add_argument("--jdk", type=Path, default=Path("D:/service/jdk/jdk-17.0.10"))
parser.add_argument("--repo", type=Path, default=Path("D:/service/maven/repo"))
args = parser.parse_args()


def jar(group, artifact, version):
    return args.repo.resolve() / group.replace(".", "/") / artifact / version / f"{artifact}-{version}.jar"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(case):
    claim = case == "claim"
    module = "platform-offline-scheduler" if claim else "platform-feature-center"
    package = "com.bdp.offline" if claim else "com.bdp.feature.ai.service"
    cls = "Claim64" if claim else "Rule64"
    rel = Path(package.replace(".", "/"))
    classes = ROOT / module / "target/classes"
    paths = [classes, ROOT / "platform-common/target/classes"]
    paths += [jar("com.fasterxml.jackson.core", "jackson-" + name, "2.17.2")
              for name in ("databind", "core", "annotations")]
    paths += [jar("org.springframework", "spring-" + name, "6.1.14")
              for name in ("core", "jcl", "beans", "context", "tx", "jdbc")]
    paths.append(jar("org.slf4j", "slf4j-api", "2.0.16"))
    names = (["DispatchLedger", "RunStore", "TaskStore", "Tasks"] if claim else
             ["UsdWithdrawalRule", "StructuredIntentValidator"])
    evidence = [HERE / (cls + ".java")]
    for name in names:
        evidence += [ROOT / module / "src/main/java" / rel / (name + ".java"),
                     classes / rel / (name + ".class")]
    if claim:
        paths.append(jar("com.h2database", "h2", "2.2.224"))
        evidence += [paths[-1], ROOT / "platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql"]
    for path in paths + evidence:
        if not path.exists():
            raise SystemExit(f"Missing local input: {path}")
    before = {p: digest(p) for p in evidence}
    for path, value in before.items():
        print(path.name, value, flush=True)
    cp = os.pathsep.join(map(str, paths))
    # An empty source path prevents javac from implicitly compiling project sources.
    with tempfile.TemporaryDirectory(prefix="qa64-", dir=HERE) as out:
        env = {"SystemRoot": os.environ["SystemRoot"], "TEMP": out, "TMP": out}
        flags = ["-XX:-UsePerfData", "-Djava.io.tmpdir=" + out, "-Duser.home=" + out,
                 "-Dfile.encoding=UTF-8", "-XX:ErrorFile=" + out + "/hs_err_pid%p.log"]
        jdk = args.jdk.resolve() / "bin"
        subprocess.run([jdk / "javac.exe", *["-J" + f for f in flags], "-proc:none",
                        "-implicit:none", "-sourcepath", out, "-encoding", "UTF-8", "-cp", cp,
                        "-d", out, HERE / (cls + ".java")], env=env, cwd=out, check=True)
        result = subprocess.run([jdk / "java.exe", *flags, "-cp", out + os.pathsep + cp,
                                 package + "." + cls], env=env, cwd=ROOT)
    if any(digest(p) != value for p, value in before.items()):
        raise SystemExit("Inputs changed during test. Re-run on a stable snapshot.")
    return result.returncode


cases = ["rules", "claim"] if args.case == "both" else [args.case]
codes = [run(case) for case in cases]
raise SystemExit(max(codes))
