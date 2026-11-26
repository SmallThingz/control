"""Synthetic host tests of the app's real Python entrypoints, without Android.

From the worktree root:
    PYTHONPATH=app/src/main/python python3 -B -m unittest discover \
        -s app/src/test/python -p 'test_control_topics_boundary.py' -v

Every database is temporary. SQLite backup, schema/integrity checks and Topics
dispatch are real; connection subclasses below only observe closure or arrange
a deterministic write/cancellation between native backup steps. These tests do
not qualify Kotlin path admission, Chaquopy/JNI, SAF, or device SQLite versions.
"""

from contextlib import closing, redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import sqlite3
import stat
import tempfile
import unittest
from unittest.mock import patch

import control_topics_adapter as adapter
import control_topics_archive as archive
import topics


ACTOR = 'a' * 64
PEER = 'b' * 64
REAL_CONNECT = sqlite3.connect


class TemporaryTopics(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='control-topics-boundary-')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.source = self.root / 'topics.sqlite3'
        self.output = self.root / 'snapshot.sqlite3'

    def call(self, action, actor=ACTOR, database=None, **arguments):
        result = adapter.dispatch(str(database or self.source), actor,
                                  json.dumps(dict(action=action, **arguments), ensure_ascii=False))
        self.assertIsInstance(result, str)
        return json.loads(result)

    def seed(self):
        result = self.call('create', topic='synthetic/topic', description='before')
        self.assertNotIn('error', result)
        return result['id']

    def connection(self, path=None):
        connection = REAL_CONNECT(path or self.source, timeout=0.1)
        self.addCleanup(connection.close)
        return connection

    def assert_no_output(self):
        for suffix in ('', '-wal', '-shm', '-journal'):
            path = Path(str(self.output) + suffix)
            self.assertFalse(path.exists() or path.is_symlink(), str(path))

    def assert_standalone(self):
        archive.validate(self.output)
        self.assertEqual(b'\x01\x01', self.output.read_bytes()[18:20])
        with closing(REAL_CONNECT(self.output)) as db:
            self.assertEqual(('delete',), db.execute('PRAGMA journal_mode').fetchone())
            self.assertEqual([('ok',)], db.execute('PRAGMA integrity_check').fetchall())
            self.assertEqual([], db.execute('PRAGMA foreign_key_check').fetchall())
        for suffix in ('-wal', '-shm', '-journal'):
            self.assertFalse(Path(str(self.output) + suffix).exists())


class ArchiveBoundaryTest(TemporaryTopics):
    def test_wal_snapshot_contains_committed_rows_excludes_uncommitted_rows(self):
        self.seed()
        writer = self.connection()
        self.assertEqual(('wal',), writer.execute('PRAGMA journal_mode').fetchone())
        writer.execute('PRAGMA wal_autocheckpoint=0')
        writer.execute('PRAGMA wal_checkpoint(TRUNCATE)')
        self.assertNotIn('error', self.call('send', topic='synthetic/topic', text='committed', request_id='one'))
        self.assertGreater(Path(str(self.source) + '-wal').stat().st_size, 0)
        writer.execute("UPDATE messages SET text='not committed'")
        archive.snapshot(self.source, self.output)
        self.assert_standalone()
        self.assertEqual(0o600, stat.S_IMODE(self.output.stat().st_mode))
        with closing(REAL_CONNECT(self.output)) as copied:
            self.assertEqual([('committed',)], copied.execute('SELECT text FROM messages').fetchall())
        self.assertEqual(('not committed',), writer.execute('SELECT text FROM messages').fetchone())
        self.assertTrue(writer.in_transaction)
        writer.rollback()
        self.assertEqual(('wal',), writer.execute('PRAGMA journal_mode').fetchone())
        self.assertEqual(('committed',), writer.execute('SELECT text FROM messages').fetchone())

    def test_delete_journal_source_snapshot_is_independent_after_source_changes(self):
        self.seed()
        source = self.connection()
        self.assertEqual(('delete',), source.execute('PRAGMA journal_mode=DELETE').fetchone())
        archive.snapshot(self.source, self.output)
        source.execute("UPDATE topics SET description='later'")
        source.commit()
        self.assert_standalone()
        with closing(REAL_CONNECT(self.output)) as copied:
            self.assertEqual(('before',), copied.execute('SELECT description FROM topics').fetchone())

    def test_multistep_backup_remains_consistent_across_committed_writer(self):
        topic_id = self.seed()
        writer = self.connection()
        writer.execute('PRAGMA wal_autocheckpoint=0')
        writer.executemany('INSERT INTO messages(topic_id,actor,sender,request_id,text,created) VALUES(?,?,?,?,?,?)',
                           [(topic_id, ACTOR, 'synthetic', str(i), '界' * 1000, 1.0) for i in range(320)])
        writer.commit()
        self.assertGreater(writer.execute('PRAGMA page_count').fetchone()[0], 256)
        changed = []

        class InterleavedBackup(sqlite3.Connection):
            def backup(self, target, *, progress, **options):
                def step(status, remaining, total):
                    if remaining > 0 and not changed:
                        with writer:
                            writer.execute("UPDATE topics SET description='after'")
                            writer.execute('UPDATE messages SET text=?', ('新' * 1000,))
                        changed.append((status, remaining, total))
                    progress(status, remaining, total)
                return super().backup(target, progress=step, **options)

        def connect(*args, **kwargs):
            return REAL_CONNECT(*args, factory=InterleavedBackup, **kwargs)

        with patch.object(archive.sqlite3, 'connect', side_effect=connect):
            archive.snapshot(self.source, self.output)
        self.assertEqual(1, len(changed), 'writer must commit after a partial native backup step')
        self.assert_standalone()
        with closing(REAL_CONNECT(self.output)) as copied:
            marker = copied.execute('SELECT description FROM topics').fetchone()[0]
            rows = copied.execute('SELECT DISTINCT text FROM messages').fetchall()
            self.assertEqual(320, copied.execute('SELECT COUNT(*) FROM messages').fetchone()[0])
            self.assertIn(marker, ('before', 'after'))
            self.assertEqual([(('界' if marker == 'before' else '新') * 1000,)], rows)

    def test_uri_metacharacters_are_literal_source_filename(self):
        self.source = self.root / 'synthetic ?mode=rw#percent%.sqlite3'
        self.seed()
        archive.snapshot(self.source, self.output)
        self.assert_standalone()

    def test_validate_rejects_wal_header_even_without_sidecars(self):
        self.seed()
        self.assertEqual(b'\x02\x02', self.source.read_bytes()[18:20])
        for suffix in ('-wal', '-shm', '-journal'):
            self.assertFalse(Path(str(self.source) + suffix).exists())
        before = self.source.read_bytes()
        with self.assertRaisesRegex(ValueError, 'standalone'):
            archive.validate(self.source)
        self.assertEqual(before, self.source.read_bytes())

    def test_validate_rejects_all_sidecar_names_including_dangling_links(self):
        self.seed()
        archive.snapshot(self.source, self.output)
        for suffix in ('-wal', '-shm', '-journal'):
            for dangling in (False, True):
                with self.subTest(suffix=suffix, dangling=dangling):
                    sidecar = Path(str(self.output) + suffix)
                    if dangling:
                        sidecar.symlink_to(self.root / 'nonexistent')
                    else:
                        sidecar.write_bytes(b'synthetic sidecar')
                    try:
                        with self.assertRaisesRegex(ValueError, 'sidecars'):
                            archive.validate(self.output)
                        self.assertTrue(sidecar.exists() or sidecar.is_symlink())
                    finally:
                        sidecar.unlink()
        self.assert_standalone()

    def test_snapshot_preserves_existing_destination_and_source(self):
        self.seed()
        before = self.source.read_bytes()
        self.output.write_bytes(b'preexisting output')
        with self.assertRaises(FileExistsError):
            archive.snapshot(self.source, self.output)
        self.assertEqual(b'preexisting output', self.output.read_bytes())
        self.assertEqual(before, self.source.read_bytes())
        with self.assertRaises(FileExistsError):
            archive.snapshot(self.source, self.source)
        self.assertEqual(before, self.source.read_bytes())

    def test_snapshot_rejects_preexisting_sidecars_without_deleting_them(self):
        self.seed()
        for suffix in ('-wal', '-shm', '-journal'):
            with self.subTest(suffix=suffix):
                sidecar = Path(str(self.output) + suffix)
                sidecar.write_bytes(b'preexisting sidecar')
                try:
                    with self.assertRaisesRegex(ValueError, 'sidecars'):
                        archive.snapshot(self.source, self.output)
                    self.assertFalse(self.output.exists())
                    self.assertEqual(b'preexisting sidecar', sidecar.read_bytes())
                finally:
                    sidecar.unlink()

    def test_missing_directory_and_symlink_sources_fail_and_cleanup(self):
        self.seed()
        link = self.root / 'link.sqlite3'
        link.symlink_to(self.source)
        before = self.source.read_bytes()
        for source in (self.root / 'missing.sqlite3', self.root, link):
            with self.subTest(source=source.name):
                with self.assertRaisesRegex(ValueError, 'unavailable'):
                    archive.snapshot(source, self.output)
                self.assert_no_output()
                with self.assertRaises(ValueError):
                    archive.validate(source)
        self.assertEqual(before, self.source.read_bytes())

    def test_schema_mismatch_rejected_and_failed_snapshot_removed(self):
        for sql in ('CREATE TABLE unrelated(value TEXT)',
                    topics.SCHEMA + '\nCREATE TABLE unexpected(value TEXT)'):
            with self.subTest(extra_table='unexpected' in sql):
                with closing(REAL_CONNECT(self.source)) as db:
                    db.executescript(sql)
                before = self.source.read_bytes()
                with self.assertRaisesRegex(ValueError, 'schema'):
                    archive.validate(self.source)
                with self.assertRaisesRegex(ValueError, 'schema'):
                    archive.snapshot(self.source, self.output)
                self.assert_no_output()
                self.assertEqual(before, self.source.read_bytes())
                self.source.unlink()

    def test_foreign_key_failure_rejected_and_failed_snapshot_removed(self):
        with closing(REAL_CONNECT(self.source)) as db:
            db.executescript(topics.SCHEMA)
            db.execute("INSERT INTO subscriptions VALUES('synthetic', 'missing-topic', 0)")
            db.commit()
            self.assertEqual(('ok',), db.execute('PRAGMA integrity_check').fetchone())
            self.assertTrue(db.execute('PRAGMA foreign_key_check').fetchall())
        with self.assertRaisesRegex(ValueError, 'invalid references'):
            archive.validate(self.source)
        with self.assertRaisesRegex(ValueError, 'invalid references'):
            archive.snapshot(self.source, self.output)
        self.assert_no_output()

    def test_integrity_failure_in_synthetic_table_page_is_rejected(self):
        with closing(REAL_CONNECT(self.source)) as db:
            db.executescript(topics.SCHEMA)
            page = db.execute("SELECT rootpage FROM sqlite_master WHERE name='messages'").fetchone()[0]
            size = db.execute('PRAGMA page_size').fetchone()[0]
        # Damage only a disposable data-page type byte; leave sqlite_master intact.
        with self.source.open('r+b') as stream:
            stream.seek((page - 1) * size)
            stream.write(b'\x00')
        with closing(REAL_CONNECT(self.source)) as db:
            self.assertEqual(('messages',), db.execute("SELECT name FROM sqlite_master WHERE name='messages'").fetchone())
            self.assertNotEqual(('ok',), db.execute('PRAGMA integrity_check(1)').fetchone())
        with self.assertRaisesRegex(ValueError, 'integrity'):
            archive.validate(self.source)
        with self.assertRaises((ValueError, sqlite3.DatabaseError)):
            archive.snapshot(self.source, self.output)
        self.assert_no_output()

    def test_non_database_source_fails_without_output(self):
        self.source.write_bytes(b'not a SQLite database')
        with self.assertRaises((ValueError, sqlite3.DatabaseError)):
            archive.snapshot(self.source, self.output)
        self.assert_no_output()
        self.assertEqual(b'not a SQLite database', self.source.read_bytes())

    def test_busy_backup_deadline_fails_without_output_and_releases_connections(self):
        self.seed()
        locker = self.connection()
        locker.execute('PRAGMA journal_mode=DELETE')
        locker.execute('BEGIN EXCLUSIVE')
        with patch.object(archive, 'monotonic', side_effect=[0.0, 31.0]):
            with self.assertRaisesRegex(TimeoutError, 'timed out'):
                archive.snapshot(self.source, self.output)
        self.assert_no_output()
        self.assertTrue(locker.in_transaction)
        locker.rollback()
        archive.snapshot(self.source, self.output)
        self.assert_standalone()

    def test_backup_baseexception_removes_output_and_allows_retry(self):
        self.seed()
        callbacks = []

        class CancelledBackup(sqlite3.Connection):
            def backup(self, target, *, progress, **options):
                def cancel(status, remaining, total):
                    callbacks.append((status, remaining, total))
                    raise KeyboardInterrupt('synthetic cancellation')
                return super().backup(target, progress=cancel, **options)

        def connect(*args, **kwargs):
            return REAL_CONNECT(*args, factory=CancelledBackup, **kwargs)

        with patch.object(archive.sqlite3, 'connect', side_effect=connect):
            with self.assertRaisesRegex(KeyboardInterrupt, 'synthetic cancellation'):
                archive.snapshot(self.source, self.output)
        self.assertTrue(callbacks, 'must reach the real native backup callback')
        self.assert_no_output()
        archive.snapshot(self.source, self.output)
        self.assert_standalone()


class AdapterBoundaryTest(TemporaryTopics):
    def test_json_unicode_roundtrip_snapshot_and_actor_delivery(self):
        self.seed()
        self.assertNotIn('error', self.call('subscribe', actor=PEER, topic='synthetic/topic'))
        result = adapter.dispatch(str(self.source), ACTOR, json.dumps(
            dict(action='send', topic='synthetic/topic', text='雪🙂 café', request_id='one'), ensure_ascii=False))
        self.assertNotIn('error', json.loads(result))
        inbox = self.call('inbox', actor=PEER)
        self.assertEqual(['雪🙂 café'], [m['text'] for m in inbox['messages']])
        archive.snapshot(self.source, self.output)
        self.assert_standalone()
        # App adapter intentionally reopens the standalone copy as its own WAL DB.
        restored = self.call('inbox', actor=PEER, database=self.output)
        self.assertEqual(inbox, restored)
        self.assertEqual([], self.call('inbox')['messages'])
        self.assertTrue(self.call('ack', actor=PEER, database=self.output,
                                  batch_id=restored['batch_id'])['acknowledged'])
        self.assertEqual(inbox, self.call('inbox', actor=PEER), 'copy ack must not change live source')

    def test_adapter_uses_explicit_database_and_never_cli_stdio_or_defaults(self):
        stdout, stderr = io.StringIO(), io.StringIO()
        with patch.object(topics, 'default_db', side_effect=AssertionError('default DB forbidden')):
            with patch('sys.stdin', None), redirect_stdout(stdout), redirect_stderr(stderr):
                self.seed()
                raw = adapter.dispatch(str(self.source), ACTOR,
                                       '{"action":"create","topic":"unicode","description":"雪"}')
        self.assertIn('雪', raw)
        self.assertNotIn('\\u96ea', raw)
        self.assertEqual('', stdout.getvalue())
        self.assertEqual('', stderr.getvalue())
        self.assertEqual(['topics.sqlite3'], sorted(p.name for p in self.root.iterdir()))

    def test_request_size_limit_is_utf8_bytes_before_database_open(self):
        valid = '{"action":"list"}'
        at_limit = valid + ' ' * (32768 - len(valid.encode('utf-8')))
        self.assertNotIn('error', json.loads(adapter.dispatch(str(self.source), ACTOR, at_limit)))
        unopened = self.root / 'must-not-be-created.sqlite3'
        for request in (at_limit + ' ', '雪' * 10923):
            with self.subTest(bytes=len(request.encode('utf-8'))):
                self.assertGreater(len(request.encode('utf-8')), 32768)
                self.assertEqual({'error': 'Request exceeds 32 KiB'},
                                 json.loads(adapter.dispatch(str(unopened), ACTOR, request)))
                self.assertFalse(unopened.exists())

    def test_invalid_json_and_request_shapes_return_json_errors(self):
        self.seed()
        for request in ('{', 'null', '[]', '"text"', '{"action":[]}',
                        '{"action":"list","unexpected":true}'):
            with self.subTest(request=request):
                result = json.loads(adapter.dispatch(str(self.source), ACTOR, request))
                self.assertEqual({'error'}, set(result))
                self.assertIsInstance(result['error'], str)
        self.assertEqual(['synthetic/topic'], [t['name'] for t in self.call('list')['topics']])

    def test_adapter_idempotent_send_and_conflict_error_leave_original_message(self):
        self.seed()
        args = dict(topic='synthetic/topic', text='original', request_id='one')
        first = self.call('send', **args)
        again = self.call('send', **args)
        self.assertEqual(first['message_id'], again['message_id'])
        self.assertIn('error', self.call('send', **dict(args, text='conflict')))
        self.assertEqual(['original'], [m['text'] for m in self.call('read', topic='synthetic/topic')['messages']])

    def test_open_errors_are_json_errors_without_replacing_input(self):
        self.source.write_bytes(b'not SQLite')
        result = self.call('list')
        self.assertEqual({'error'}, set(result))
        self.assertEqual(b'not SQLite', self.source.read_bytes())
        result = self.call('list', database=self.root)
        self.assertEqual({'error'}, set(result))

    def test_connections_close_on_success_dispatch_error_and_setup_error(self):
        opened = []

        class ObservedConnection(sqlite3.Connection):
            did_close = False

            def close(self):
                self.did_close = True
                return super().close()

        def connect(*args, **kwargs):
            db = REAL_CONNECT(*args, factory=ObservedConnection, **kwargs)
            opened.append(db)
            return db

        for outcome in ('success', 'dispatch_error', 'setup_error'):
            with self.subTest(outcome=outcome):
                path = self.root / (outcome + '.sqlite3')
                if outcome == 'setup_error':
                    path.write_bytes(b'synthetic invalid SQLite')
                before = len(opened)
                with patch.object(adapter.sqlite3, 'connect', side_effect=connect):
                    result = json.loads(adapter.dispatch(str(path), ACTOR,
                        '{"action":"list"}' if outcome != 'dispatch_error' else '{'))
                self.assertEqual(before + 1, len(opened))
                self.assertEqual(outcome != 'success', 'error' in result)
                self.assertTrue(opened[-1].did_close)
                with self.assertRaisesRegex(sqlite3.ProgrammingError, 'closed'):
                    opened[-1].execute('SELECT 1')


if __name__ == '__main__':
    unittest.main()
