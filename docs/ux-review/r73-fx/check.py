"""Run only as the child of isolated-doris.sh. Uses local synthetic test vectors."""
import json
import os
from pathlib import Path
import socket
import subprocess
import time

if (os.getppid() != 1 or os.getuid() == 0 or not Path("fe/conf/fe.conf").is_file()
        or subprocess.check_output(["ip", "route", "show", "default"]) or not __debug__):
    raise SystemExit("Use isolated-doris.sh")


def query(sql, header=False):
    p = subprocess.run(["mysql", "--no-defaults", "--comments", "--batch", "--raw",
                        "--host=127.0.0.1", "--port=32730", "--user=root"],
                       input=sql, capture_output=True, text=True, timeout=25)
    if p.returncode:
        raise RuntimeError(p.stderr[-1400:])
    return [line.split("\t") for line in p.stdout.splitlines()[0 if header else 1:]]


def values(rows):
    return ",".join("(" + ",".join("NULL" if x is None else "'" + x.replace("'", "''") + "'"
                                  for x in row) + ")" for row in rows)


for _ in range(120):
    try:
        with socket.create_connection(("127.0.0.1", 32730), timeout=1):
            break
    except ConnectionRefusedError:
        time.sleep(.5)
else:
    raise SystemExit("FE readiness timeout")

columns, frontend = query("SHOW FRONTENDS", header=True)
print("FE", frontend[columns.index("Version")])
Path("launch-be").touch()
query('ALTER SYSTEM ADD BACKEND "10.229.0.1:32741"')
for _ in range(60):
    columns, backend = query("SHOW BACKENDS", header=True)
    if backend[columns.index("Alive")].lower() == "true":
        break
    time.sleep(1)
else:
    raise SystemExit("BE readiness timeout")
print("BE", backend[columns.index("Version")])
print(query("SHOW VARIABLES LIKE 'enable_decimal256'"), query("SHOW VARIABLES LIKE 'decimal_overflow_scale'"))

cases = [json.loads(Path("r73-" + name + ".json").read_text()) for name in
         ["MAX-ROLLING", "SUM-ROLLING", "SUM-LIFETIME"]]
sample = cases[0]
orders = [(p["user"], p["currency"], p["amount"], "1699999999999", p["type"]) for p in sample["payments"]]
rates = list(sample["rates"].items()) + [("NUL", None), (" tiny ", "0.000000004")]
query("""CREATE DATABASE lab;
CREATE TABLE lab.dwd_orders(user_id varchar(32), currency varchar(32), amount decimal(38,12),
    event_time bigint, biz_type varchar(16)) DUPLICATE KEY(user_id)
    DISTRIBUTED BY HASH(user_id) BUCKETS 1 PROPERTIES ("replication_num"="1");
CREATE TABLE lab.rates(currency varchar(32), usd_rate decimal(38,12)) DUPLICATE KEY(currency)
    DISTRIBUTED BY HASH(currency) BUCKETS 1 PROPERTIES ("replication_num"="1");""")
query("INSERT INTO lab.dwd_orders VALUES " + values(orders))
query("INSERT INTO lab.rates VALUES " + values(rates))


def results(rows, path):
    return [(row[1], row[3]) if path == "preview" else tuple(row) for row in rows]


if Path("before").is_dir():
    for file in sorted(Path("before").glob("r73-*.json")):
        before = json.loads(file.read_text())
        assert before["payments"] == sample["payments"]
        for path in ("preview", "audit"):
            got = dict(results(query(before[path]), path))
            print("before", file.name, path, "F4", got["user_id=F4"], "twice", got["user_id=twice"])
            assert got["user_id=F4"] == "0.20000000"

for case in cases:
    assert case["payments"] == sample["payments"] and case["rates"] == sample["rates"]
    for path in ("preview", "audit"):
        rows = query(case[path])
        got = dict(results(rows, path))
        print(path, len(rows), "F4", got["user_id=F4"], "twice", got["user_id=twice"])
        assert len(rows) == len(got) and got == {"user_id=" + k: v for k, v in case["expected"].items()}, got

query("INSERT INTO lab.rates VALUES ('tiny',0.000000003),('HALF',NULL)")
conflicts = {"F4", "large", "below", "twice"}
for case in cases:
    for path in ("preview", "audit"):
        got = results(query(case[path]), path)
        expected = [("FX_RATE_CONFLICT", "NULL") if key in conflicts else ("user_id=" + key, value)
                    for key, value in case["expected"].items()]
        assert sorted(got) == sorted(expected), got
print("PASS 6 decimal queries and 6 matched conflict queries")

query("INSERT INTO lab.dwd_orders VALUES ('overflow','BIG',100000000000000000000000,1699999999999,'WITHDRAW')")
for path in ("preview", "audit"):
    try:
        query(sample[path])
    except RuntimeError as error:
        print("overflow", path, str(error)[-300:])
        assert "arithmetic overflow" in str(error).lower() and "decimal(76, 24)" in str(error).lower()
    else:
        raise AssertionError("10^31 must not fit DECIMAL(38,8)")

# A higher fixed input scale would lose the top of the original DECIMAL(38,8) range.
query("""ALTER TABLE lab.dwd_orders RENAME old_orders;
ALTER TABLE lab.rates RENAME old_rates;
CREATE TABLE lab.dwd_orders(user_id varchar(32), currency varchar(32), amount decimal(38,8),
    event_time bigint, biz_type varchar(16)) DUPLICATE KEY(user_id)
    DISTRIBUTED BY HASH(user_id) BUCKETS 1 PROPERTIES ("replication_num"="1");
CREATE TABLE lab.rates(currency varchar(32), usd_rate decimal(38,8)) DUPLICATE KEY(currency)
    DISTRIBUTED BY HASH(currency) BUCKETS 1 PROPERTIES ("replication_num"="1");""")
limit = "9" * 30 + ".99999999"
query("INSERT INTO lab.rates VALUES ('ONE',1),('HALF',0.5)")
query("INSERT INTO lab.dwd_orders VALUES " + values([
    ("edge", "ONE", limit, "1699999999999", "WITHDRAW"),
    ("half", "HALF", "0.00000001", "1699999999999", "WITHDRAW")]))
for case in cases:
    for path in ("preview", "audit"):
        got = results(query(case[path]), path)
        assert sorted(got) == [("user_id=edge", limit), ("user_id=half", "0.00000001")], got
print("PASS 2 overflow errors and 6 DECIMAL(38,8) boundary queries")
