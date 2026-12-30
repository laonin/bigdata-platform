"""Isolated smoke test, invoked by run.sh only. Never accepts external endpoints."""
import json
import os
import secrets
import socket
import ssl
import subprocess
import sys
import time
from contextlib import closing
from pathlib import Path

import offline_sql as sql
import pymysql
import sqlparse

if (os.getppid() != 1 or os.getuid() == 0 or sys.flags.optimize
        or subprocess.check_output(["ip", "route", "show", "default"])
        or not Path("fe/conf/fe.conf").is_file()):
    raise SystemExit("Use run.sh inside a fresh lab")
assert pymysql.VERSION_STRING == "1.1.1" and sqlparse.__version__ == "0.5.5"
doris = os.environ["engine"] == "doris"
kind = "DORIS_SQL" if doris else "STARROCKS_SQL"
port = 32900 if doris else 33900
source = dict(type=kind, host="127.0.0.1", port=port, user="root", password="",
              database="", caFile=str(Path("ca.crt").resolve()))
print(kind, pymysql.VERSION_STRING, sqlparse.__version__)


def runner(script=None, expected=None, target=source):
    data = dict(source=target, metadata={}, parent=os.getpid(), timeout=20,
                probe=script is None, script=script)
    p = subprocess.run([sys.executable, "-B", sql.__file__], input=json.dumps(data),
                       capture_output=True, text=True, timeout=30, check=False)
    print("runner", p.returncode, p.stdout.strip().replace("\n", " | "))
    assert p.returncode == int(expected is not None)
    if expected:
        assert p.stdout.strip() == expected
    return p.stdout.strip()


def read(cur, statement):
    cur.execute(statement)
    fields = [item[0].lower() for item in cur.description]
    return [dict(zip(fields, row)) for row in cur.fetchall()]


for _ in range(120):
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=1):
            break
    except ConnectionRefusedError:
        time.sleep(.5)
else:
    raise SystemExit("FE readiness timeout")

with closing(sql.connect(source, 20)) as conn, closing(conn.cursor()) as c:
    sock = conn._sock
    assert isinstance(sock, ssl.SSLSocket) and sock.context.check_hostname
    assert sock.context.verify_mode == ssl.CERT_REQUIRED
    print(sock.version(), sock.cipher()[0], sock.getpeercert()["subjectAltName"])
    fe, = read(c, "SHOW FRONTENDS")
    assert int(fe["queryport"]) == port and str(fe["alive"]).lower() == "true"
    print("FE", fe["version"], fe["clusterid"], port)
    c.execute("CREATE DATABASE olap29")
    c.execute("USE olap29")
    prefix = sql.ANALYTIC_PREFIX[kind]
    source.update(database="olap29", physicalClusterId=prefix + str(fe["clusterid"]))
    dispatch = os.environ["mode"] == "dispatch"
    fx = os.environ["mode"] == "fx"
    if not dispatch and not fx:
        runner()
        runner(target=dict(source, physicalClusterId=prefix + "0"), expected="CLUSTER_MISMATCH")
        runner("SHOW FRONTENDS; SHOW DATABASES;")

    Path("launch-be").touch()
    c.execute(f'ALTER SYSTEM ADD BACKEND "10.229.0.1:{port + 11}"')
    for _ in range(55):
        be, = read(c, "SHOW BACKENDS")
        if str(be["alive"]).lower() == "true":
            break
        time.sleep(1)
    else:
        raise SystemExit("BE readiness timeout")
    print("BE", be["version"], be["heartbeatport"])
    assert int(be["heartbeatport"]) == port + 11
    if fx:
        from fx_check import exercise
        exercise(c, source, doris)
        sys.exit(0)
    if dispatch:
        from dispatch_check import exercise

        exercise(c, source, doris)
        sys.exit(0)
    result = runner("""CREATE TABLE sample30 (id INT NOT NULL, n INT NOT NULL)
        DUPLICATE KEY(id) DISTRIBUTED BY HASH(id) BUCKETS 1 PROPERTIES ("replication_num"="1");
        INSERT INTO sample30 VALUES (1,12),(2,17);
        SELECT SUM(n) FROM sample30;""")
    assert result.endswith("rows 2")
    rows = read(c, "SELECT COUNT(*) AS cnt,SUM(n) AS total FROM sample30")
    print("readback", rows)
    assert rows == [dict(cnt=2, total=29)]

    password = secrets.token_hex(20)
    c.execute("CREATE USER 'labreader29'@'%%' IDENTIFIED BY %s", (password,))
    c.execute("GRANT SELECT_PRIV ON olap29.* TO 'labreader29'@'%'" if doris else
              "GRANT SELECT ON ALL TABLES IN DATABASE olap29 TO USER 'labreader29'@'%'")
    source.update(user="labreader29", password=password)

with closing(sql.connect(source, 20)) as db, closing(db.cursor()) as c:
    query = "SELECT SUM(n) AS total FROM sample30"
    assert read(c, query) == [dict(total=29)]
    print("scoped direct sum 29")
    try:
        sql.verify_connection(c, source, {})
    except sql.SqlRejected as err:
        assert not doris and str(err) == "CLUSTER_IDENTITY_UNAVAILABLE"
        print("KNOWN LIMITATION: SHOW FRONTENDS requires OPERATE OR NODE (5203)")
        runner(expected=str(err))
        runner(query, expected=str(err))
    else:
        runner()
        runner(query)
        print("scoped runner OK")
