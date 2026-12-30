"""Run only on a dedicated Linux QA host with rootless Podman and a local digest-pinned image."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "offline-backfill-runner"))
import worker_server
from offline_executor import TaskExecutionContext, TaskExecutionRequest
from offline_process import ProcessRuntime, ScriptExecutor

RUNTIME = ProcessRuntime(sys.executable, worker_server.WindowsJob, worker_server.terminate_process_tree)
ENGINE = shutil.which("podman")
PROBE = """
import json, os, socket, pathlib
p=pathlib.Path('/sys/fs/cgroup')
v={f:(p/f).read_text().strip() if (p/f).exists() else None for f in ['memory.max','memory.swap.max','pids.max','cpu.max']}
v['uid']=os.getuid()
v['gid']=os.getgid()
v['net']=[n for i,n in socket.if_nameindex()]
v['root_ro']=bool(os.statvfs('/').f_flag & os.ST_RDONLY)
v['cwd']=os.getcwd()
print('QA_'+json.dumps(v,sort_keys=True))
"""

def attempt(kind, script, timeout, expected, cancel=False, classification=None):
    with tempfile.TemporaryDirectory(prefix="bdp-regression-") as directory:
        item=TaskExecutionRequest("qa29",kind,timeout,script,shell_authorized=kind=="SHELL")
        task=ScriptExecutor(kind,RUNTIME)
        done=threading.Event()
        output=[]
        def log(line):
            output.append(line)
            if cancel and "READY" in line:
                done.set()
        ctx=TaskExecutionContext(item,Path(directory),time.monotonic()+timeout,done,log)
        task.validate(item)
        try:
            task.prepare(ctx)
            name=task._container
            result=task.execute(ctx)
        finally:
            task.cleanup()
        if subprocess.run([ENGINE,"container","exists",name]).returncode!=1:
            raise RuntimeError("container cleanup not confirmed")
        print(kind,expected,result.status.value,output[:5],flush=True)
        if result.status.value!=expected:
            raise AssertionError((kind,expected,result.status.value))
        if classification is not None and result.error_code!=classification:
            raise AssertionError((kind,classification,result.error_code))
        return output

def main():
    if os.getuid()==0 or not ENGINE or not os.getenv("BDP_OFFLINE_SCRIPT_IMAGE"):
        raise RuntimeError("Requires an unprivileged Linux user and an explicit image")
    rootless = subprocess.check_output([ENGINE,"info","--format","{{.Host.Security.Rootless}}"],text=True)
    if rootless.strip()!="true":
        raise RuntimeError("rootless Podman required")
    os.environ["BDP_OFFLINE_PODMAN"]=ENGINE
    os.environ["BDP_SCHEDULER_SHELL_ENABLED"]="true"  # local test process only
    if sys.argv[1:] == ["--expect-unsupported"]:
        for kind, script in [("PYTHON", "print('UNEXPECTED')"), ("SHELL", "echo UNEXPECTED")]:
            logs = attempt(kind, script, 25, "FAILED", classification="ISOLATION_LIMITS_UNVERIFIED")
            assert not any("UNEXPECTED" in msg for msg in logs)
        print("OK both refused with ISOLATION_LIMITS_UNVERIFIED before the first script print")
        return
    if len(sys.argv) != 1:
        raise SystemExit("usage: verify_worker.py [--expect-unsupported]")
    logs=attempt("PYTHON",PROBE,25,"SUCCESS")
    stats=json.loads(next(s[3:] for s in logs if s.startswith("QA_")))
    assert stats["uid"]==stats["gid"]==65532 and stats["net"]==["lo"]
    assert stats["root_ro"] and stats["cwd"]=="/work"
    assert "QA_42" in attempt("SHELL","echo QA_$((21*2))",25,"SUCCESS")
    attempt("PYTHON","raise SystemExit(4)",25,"FAILED")
    attempt("SHELL","sleep 15",3,"TIMEOUT")
    attempt("PYTHON","import time; print('READY'); time.sleep(30)",25,"KILLED",cancel=True)
    assert stats["memory.max"]=="536870912" and stats["memory.swap.max"]=="0", stats
    assert stats["pids.max"]=="32" and stats["cpu.max"].split()[0]==stats["cpu.max"].split()[1], stats
    print("OK 5 isolated worker cases including actual cgroup limits")

if __name__=="__main__":
    main()
