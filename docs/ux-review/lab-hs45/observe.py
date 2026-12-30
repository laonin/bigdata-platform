"""Observation only. Loaded in the private Python 3.12 venv for two lab scripts."""
import os
import sys
import time


def attach():
    entry = os.path.basename(sys.argv[0])
    if entry not in {"worker_server.py", "offline_sql.py"}:
        return
    if sys.prefix != "/home/qilin/bdp-lab-hs45/venv" or not sys.flags.isolated:
        return
    import atexit
    from pathlib import Path
    child = entry == "offline_sql.py"
    root = Path.cwd().parents[1] if child else Path.cwd()
    if root.parent != Path(sys.prefix).parent or not root.name.startswith("run."):
        return
    out = os.open(root/"trace45", os.O_APPEND | os.O_WRONLY | os.O_NOFOLLOW)
    pid = os.getpid()
    def emit(label, key="-", info="-"):
        mono, wall = time.monotonic_ns(), time.time_ns()
        os.write(out, f"{mono} {wall} {pid} {key} {label} {info}\n".encode())

    emit("child_start" if child else "worker_start")
    atexit.register(emit, "atexit")
    mon = sys.monitoring
    tool = mon.PROFILER_ID
    mon.use_tool_id(tool, "hs45")
    lines = {
        "ProcessExecutor.execute": {170:"spawn", 213:"interrupt", 217:"tree_cleanup",
                                    218:"reaped", 223:"joined"},
        "SqlExecutor._interrupt": {308:"touch",310:"grace_start",312:"grace_expired"},
        "SqlExecutor._interruption_result": {245:"decision",248:"confirmed",251:"fallback"},
        "_hive_query": {190:"cancel_call",192:"cancel_poll",193:"canceled_state",
                        194:"other_state",195:"normal_poll"},
        "main": {346:"print_code",351:"return_failure"},
    }
    calls = {"Cursor.cancel", "Cursor.close", "Connection.close", "Cursor.poll"}
    def local(code, line):
        stage = lines[code.co_qualname].get(line)
        if not stage:
            return
        if child:
            emit(stage)
            return
        d = sys._getframe(1).f_locals
        ctx = d["context"]
        key = ctx.request.dispatch_id
        if stage=="spawn":
            info = f"{d['proc'].pid},{round(ctx.deadline*1e9)}"
        elif stage=="decision":
            s = d["self"]
            info = f"query={int(s._error=='QUERY_CANCELLED')},uncertain={int(s._unconfirmed)},pipe={int(d['pipe_failed'])}"
        elif stage=="reaped":
            info = d["proc"].returncode
        elif stage=="joined":
            info = ",".join(d["errors"]) or "ok"
        else:
            info = "-"
        emit(stage,key,info)

    def returned(code, offset, value):
        if code.co_qualname=="Cursor.poll":
            emit("poll_end",info=getattr(value,"operationState",-1))
        else:
            emit(code.co_qualname+"_end")

    def started(code, offset):
        path = code.co_filename
        name = code.co_qualname
        if child and path.endswith("/pyhive/hive.py") and name in calls:
            mon.set_local_events(tool, code, mon.events.PY_RETURN)
            emit(name+"_start")
        elif (child and path.endswith("/offline_sql.py") or
              not child and path.endswith("/offline_process.py")):
            if name in lines:
                mon.set_local_events(tool, code, mon.events.LINE)
            elif name=="SqlExecutor._line":
                data = sys._getframe(1).f_locals
                msg = data["line"]
                if msg in {"QUERY_CANCELLED","SQL_CANCEL_UNCONFIRMED","statement 1 affected 0"}:
                    emit("pipe_"+msg.replace(" ","_"), data["context"].request.dispatch_id)
        else:
            return mon.DISABLE

    mon.register_callback(tool,mon.events.PY_START,started)
    mon.register_callback(tool,mon.events.PY_RETURN,returned)
    mon.register_callback(tool,mon.events.LINE,local)
    mon.set_events(tool,mon.events.PY_START)


attach()
