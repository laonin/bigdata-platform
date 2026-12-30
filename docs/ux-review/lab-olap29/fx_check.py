"""Run generated SELECTs with a read-only synthetic user in a disposable FE/BE."""
from contextlib import closing
from decimal import Decimal
import json
from pathlib import Path
import secrets

import offline_sql as sql


def query(cursor, bundle, conflict):
    dims = bundle['dims']
    expected = {'p1': 30, 'p2': 15, 'p3': Decimal('12.50'), 'p4': 0, 'p5': 0, 'p6': 0, 'p7': 15}
    expected.update(p8=15, p9=0)
    if bundle['metric'] == 'COUNT':
        expected = {name: (2 if name == 'p1' else 1) for name in expected}
    currencies = dict(p1='EUR', p2='EUR', p3='USD', p4=None, p5='AUD', p6=None,
                      p7='eur', p8='EUR', p9=None)
    keys = {}
    for user, amount in expected.items():
        row = dict(user_id=user, channel='mobile', currency=currencies[user])
        if any(row[name] is None for name in dims):
            continue
        if conflict and user in ('p1','p2','p7','p8'):
            keys['FX_RATE_CONFLICT'] = None
        else:
            keys['#'.join(f'{d}={row[d]}' for d in dims)] = amount

    for part, field in [('base','base_val'), ('audit','expected_val')]:
        statement = bundle[part]
        assert statement.lstrip().upper().startswith('SELECT') and ';' not in statement
        cursor.execute(statement)
        index = {item[0].lower(): i for i, item in enumerate(cursor.description)}
        lines = [(row[index['composite_key']], row[index[field]]) for row in cursor.fetchall()]
        assert dict(lines) == keys, (dims, part, lines, keys)
        assert len(lines) == len(keys) + (3 if conflict else 0), (dims, part, lines)
        print("OK", bundle['metric'],part, '+'.join(dims), "conflict" if conflict else "clean", len(lines),
              "rows, signals", sum(key == 'FX_RATE_CONFLICT' for key, _ in lines))


def exercise(c, source, doris):
    data = [json.loads(line[5:]) for line in Path('fx-export.txt').read_text().splitlines()
            if line.startswith('FX56 ')]
    assert len(data) == 6 and len({(x['metric'],tuple(x['dims'])) for x in data}) == 6
    c.execute("CREATE DATABASE lab52")
    suffix = ' DISTRIBUTED BY HASH(currency) BUCKETS 1 PROPERTIES ("replication_num"="1")'
    c.execute("""CREATE TABLE lab52.dwd_orders52 (
              user_id VARCHAR(40) NOT NULL, currency VARCHAR(32) NULL, amount DECIMAL(20,8),
              biz_type VARCHAR(30), event_time BIGINT, channel VARCHAR(30))
              DUPLICATE KEY(user_id) DISTRIBUTED BY HASH(user_id) BUCKETS 1 PROPERTIES ("replication_num"="1")""")
    c.execute("""CREATE TABLE lab52.dim_fx_rate (currency VARCHAR(32) NOT NULL,
              usd_rate DECIMAL(20,8)) DUPLICATE KEY(currency)""" + suffix)
    c.execute("INSERT INTO lab52.dim_fx_rate VALUES ('EUR',1.20),('eur',1.20),('USD',1),('usd',1)")
    rows = [('p1','EUR'), ('p1','EUR'), ('p2',' EUR '), ('p3','USD'), ('p4',None),
            ('p5','AUD'), ('p6','  '), ('p7','eur'), ('p8','\t EUR \t'), ('p9','\t')]
    c.execute("INSERT INTO lab52.dwd_orders52 VALUES " +
              ",".join(["(%s,%s,12.50,'WITHDRAW',1699999999998,'mobile')"] * len(rows)),
              tuple(v for row in rows for v in row))
    password = secrets.token_hex(20)
    c.execute("CREATE USER 'reader56'@'%%' IDENTIFIED BY %s", (password,))
    c.execute("GRANT SELECT_PRIV ON lab52.* TO 'reader56'@'%'" if doris else
              "GRANT SELECT ON ALL TABLES IN DATABASE lab52 TO USER 'reader56'@'%'")
    reader = dict(source, database='lab52', user='reader56', password=password)
    with closing(sql.connect(reader, 20)) as db, closing(db.cursor()) as read_only:
        read_only.execute("SELECT user_id,currency FROM lab52.dwd_orders52 WHERE user_id IN ('p8','p9')")
        assert dict(read_only.fetchall()) == {'p8':'\t EUR \t','p9':'\t'}
        expr = "CONCAT('^[', CHAR(92), 'x00- ]+|[', CHAR(92), 'x00- ]+$')"
        if not doris:
            for expr_part in ['currency', 'TRIM(currency)', expr,
                    f"REGEXP_REPLACE(CAST(currency AS STRING),{expr},'')",
                    "REGEXP_REPLACE(CAST(currency AS STRING),'^[ ]+|[ ]+$','')",
                    f"REGEXP_REPLACE(TRIM(CAST(currency AS STRING)),{expr},'')"]:
                try:
                    read_only.execute(f"SELECT user_id,{expr_part} FROM lab52.dwd_orders52 WHERE user_id IN ('p2','p6','p7')")
                    print('Diagnostic', expr_part, sorted(read_only.fetchall()))
                except Exception as ex:
                    print('Diagnostic failed',expr_part,str(ex)[:120])
        differences = []
        for conflict in (False, True):
            if conflict:
                c.execute("INSERT INTO lab52.dim_fx_rate VALUES (' EUR ',1.50)")
            for bundle in data:
                try:
                    query(read_only, bundle, conflict)
                except AssertionError as error:
                    differences.append((bundle['dims'], conflict, str(error)[:330]))
                    if not doris:
                        control = dict(bundle)
                        for part in ['base','audit']:
                            for field in ['src.currency','fx.currency']:
                                old = f"REGEXP_REPLACE(CAST({field} AS STRING), {expr}, '')"
                                control[part] = control[part].replace(old, f"TRIM(CAST({field} AS STRING))")
                        print('Control only, simple TRIM')
                        try:
                            query(read_only,control,conflict)
                        except AssertionError as ex:
                            print("TRIM control failed",str(ex)[:110])
    c.execute("DROP USER 'reader56'@'%'")
    c.execute("DROP DATABASE lab52")
    if differences:
        for problem in differences:
            print('Mismatch', problem)
        raise AssertionError(f"{len(differences)} failed scenarios")
    print("FX57 pass: 24 generated queries, isolated reader and database removed")
