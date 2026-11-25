#!/usr/bin/env python3
"""Source-derived SQL cost only; synthetic in-memory databases, no engine import."""
import ast
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import statistics
import time

os.umask(0o077)
HERE = Path(__file__).resolve().parent
SOURCE = Path('/workspace/control/app/src/main/python/topics.py')
PIN = 'f134aa175d0c1f2650544a70786ff28c0b07570a68d807cce2a27b23bd228c25'
raw = SOURCE.read_bytes()
assert hashlib.sha256(raw).hexdigest() == PIN
tree = ast.parse(raw)
schema = next(ast.literal_eval(n.value) for n in tree.body
              if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'SCHEMA' for t in n.targets))
cls = next(n for n in tree.body if isinstance(n, ast.ClassDef) and n.name == 'Topics')
gc = next(n for n in cls.body if isinstance(n, ast.FunctionDef) and n.name == 'gc')
sql = [n.args[0].value for n in ast.walk(gc)
       if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'execute'
       and n.args and isinstance(n.args[0], ast.Constant) and isinstance(n.args[0].value, str)]
receipt_sql = next(s for s in sql if s.startswith('DELETE FROM receipts'))
result = dict(source=str(SOURCE), source_sha256=PIN,
              probe_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
              sqlite_version=sqlite3.sqlite_version, sql=receipt_sql,
              storage=':memory: only; no file database, WAL, live data or device',
              method='Three no-op expiry deletions inside BEGIN IMMEDIATE/ROLLBACK per point; '
                     'separate exact SQLite VM instruction count; hypothetical index only in memory.',
              cases=[], limits=['Synthetic retained receipts; no expired rows; no concurrent workers.',
                               'No I/O, WAL, Android CPython or live DC broker latency attribution.',
                               'Index comparison is diagnostic, not an archive-compatible migration.'])
for count in (0, 10000, 100000):
    db = sqlite3.connect(':memory:', isolation_level=None)
    try:
        db.execute('PRAGMA foreign_keys=ON')
        db.executescript(schema)
        db.execute('BEGIN')
        db.executemany('INSERT INTO receipts VALUES(?,?,?,?,?)',
                       (('synthetic', str(i), 'synthetic-fingerprint', '{}', 1000000.0) for i in range(count)))
        db.execute('COMMIT')
        for indexed in (False, True):
            if indexed:
                db.execute('CREATE INDEX diagnostic_receipts_created ON receipts(created)')
            plan = [list(r) for r in db.execute('EXPLAIN QUERY PLAN '+receipt_sql, (913600.0,))]
            milliseconds = []
            for _ in range(3):
                db.execute('BEGIN IMMEDIATE')
                start = time.perf_counter_ns()
                changed = db.execute(receipt_sql, (913600.0,)).rowcount
                milliseconds.append((time.perf_counter_ns()-start)/1000000)
                db.execute('ROLLBACK')
                assert changed == 0
            instructions = [0]
            def progress():
                instructions[0] += 1
                return 0
            db.execute('BEGIN IMMEDIATE')
            db.set_progress_handler(progress, 1)
            changed = db.execute(receipt_sql, (913600.0,)).rowcount
            db.set_progress_handler(None, 0)
            db.execute('ROLLBACK')
            assert changed == 0 and db.execute('SELECT COUNT(*) FROM receipts').fetchone()[0] == count
            result['cases'].append(dict(retained_rows=count, hypothetical_index=indexed,
                                        plan=plan, delete_ms=milliseconds,
                                        median_delete_ms=statistics.median(milliseconds),
                                        sqlite_vm_instructions=instructions[0], deleted_rows=changed))
        if count == 0:
            # Current archive validator compares the complete sqlite_master shape.
            current = sqlite3.connect(':memory:')
            try:
                current.executescript(schema)
                shape = 'SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY name'
                result['hypothetical_index_changes_archive_schema'] = db.execute(shape).fetchall() != current.execute(shape).fetchall()
            finally:
                current.close()
    finally:
        db.close()
assert hashlib.sha256(SOURCE.read_bytes()).hexdigest() == PIN
result['source_unchanged'] = True
out = HERE/'receipt-scan-probe.json'
with out.open('x', encoding='utf-8') as stream:
    json.dump(result, stream, indent=2, sort_keys=True)
    stream.write('\n')
print(json.dumps(dict(path=str(out), bytes=out.stat().st_size,
                     sha256=hashlib.sha256(out.read_bytes()).hexdigest(),
                     cases=result['cases'], archive_schema_changes=result['hypothetical_index_changes_archive_schema']), sort_keys=True))
