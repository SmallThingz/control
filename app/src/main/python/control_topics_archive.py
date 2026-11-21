"""Create and verify standalone snapshots of the app-private topics database."""

import sqlite3
from contextlib import closing
from pathlib import Path
from time import monotonic

from topics import SCHEMA


def _readonly(path, standalone=False):
    if path.is_symlink() or not path.is_file():
        raise ValueError("Topics database is unavailable.")
    options = "?mode=ro"
    if standalone:
        with path.open("rb") as source:
            if source.read(20)[18:20] != b"\x01\x01":
                raise ValueError("Topics snapshot must be a standalone database.")
        options += "&immutable=1"
    return sqlite3.connect(path.absolute().as_uri() + options, uri=True, timeout=1.0)


def _schema(connection):
    return connection.execute(
        "SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY name",
    ).fetchall()


def _validate(connection):
    with closing(sqlite3.connect(":memory:")) as expected:
        expected.executescript(SCHEMA)
        if _schema(connection) != _schema(expected):
            raise ValueError("Topics database schema does not match Control.")
    if connection.execute("PRAGMA integrity_check(1)").fetchone() != ("ok",):
        raise ValueError("Topics database failed integrity validation.")
    if connection.execute("PRAGMA foreign_key_check").fetchone() is not None:
        raise ValueError("Topics database contains invalid references.")
    if connection.execute("PRAGMA journal_mode").fetchone() != ("delete",):
        raise ValueError("Topics snapshot must be a standalone database.")


def _reject_sidecars(path):
    for suffix in ("-wal", "-shm", "-journal"):
        sidecar = Path(str(path) + suffix)
        if sidecar.exists() or sidecar.is_symlink():
            raise ValueError("Topics snapshot has unexpected SQLite sidecars.")


def validate(path):
    source = Path(path)
    _reject_sidecars(source)
    with closing(_readonly(source, standalone=True)) as connection:
        connection.execute("PRAGMA trusted_schema=OFF")
        _validate(connection)


def snapshot(source, destination):
    output = Path(destination)
    _reject_sidecars(output)
    deadline = monotonic() + 30

    def progress(status, _remaining, _total):
        if status != sqlite3.SQLITE_DONE and monotonic() >= deadline:
            raise TimeoutError("Topics database backup timed out.")

    output.touch(mode=0o600, exist_ok=False)
    try:
        with closing(_readonly(Path(source))) as original:
            with closing(sqlite3.connect(output, timeout=1.0)) as copy:
                original.backup(copy, pages=256, progress=progress, sleep=0.05)
                copy.execute("PRAGMA journal_mode=DELETE")
                _validate(copy)
        _reject_sidecars(output)
    except BaseException:
        output.unlink(missing_ok=True)
        raise
