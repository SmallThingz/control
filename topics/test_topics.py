import concurrent.futures
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from topics import Topics


class TopicsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / 'topics.db'
        self.now = 1000.0
        self.bus = Topics(self.path, lambda: self.now)
        self.call('a', 'create', topic='phone')

    def tearDown(self):
        self.bus.close()
        self.tmp.cleanup()

    def call(self, actor, action, **kwargs):
        return self.bus.dispatch(actor, dict(action=action, **kwargs))

    def send(self, request='m1', body='hello', actor='a', topic='phone'):
        return self.call(actor, 'send', topic=topic, text=body, request_id=request)

    def test_retry_and_ack_do_not_lose_new_messages(self):
        self.call('b', 'subscribe', topic='phone')
        self.send()
        first = self.call('b', 'inbox')
        self.send('m2', 'new')
        self.assertEqual(first, self.call('b', 'inbox'))
        self.assertFalse(self.call('intruder', 'ack', batch_id=first['batch_id'])['acknowledged'])
        self.call('b', 'ack', batch_id=first['batch_id'])
        self.assertEqual(['new'], [m['text'] for m in self.call('b', 'inbox')['messages']])
        self.assertEqual([], self.call('a', 'inbox')['messages'])

    def test_restart_keeps_unacknowledged_batch(self):
        self.call('b', 'subscribe', topic='phone')
        self.send()
        first = self.call('b', 'inbox')
        self.bus.close()
        self.bus = Topics(self.path, lambda: self.now)
        self.assertEqual(first, self.call('b', 'inbox'))

    def test_send_idempotence_and_conflicting_reuse(self):
        first = self.send()
        self.assertEqual(first['message_id'], self.send()['message_id'])
        with self.assertRaises(ValueError):
            self.send(body='different')
        self.assertEqual(1, len(self.call('a', 'read', topic='phone')['messages']))

    def test_expiry_drops_content_subscriptions_and_pending_delivery(self):
        self.call('b', 'subscribe', topic='phone')
        self.send()
        self.call('b', 'inbox')
        self.now += 86401
        self.assertEqual([], self.call('b', 'list')['topics'])
        self.assertEqual([], self.call('b', 'inbox')['messages'])
        self.assertEqual(0, self.bus.db.execute('SELECT COUNT(*) FROM messages').fetchone()[0])
        self.call('a', 'create', topic='phone')
        self.send('new-life')
        self.assertEqual([], self.call('b', 'inbox')['messages'])

    def test_default_and_per_topic_expiry_reads_do_not_refresh(self):
        self.call('a', 'configure', ttl_seconds=120)
        self.call('a', 'create', topic='long', ttl_seconds=300)
        self.now += 119
        self.call('a', 'list')
        self.call('a', 'subscribe', topic='phone')
        self.now += 2
        self.assertEqual(['long'], [t['name'] for t in self.call('a', 'list')['topics']])

    def test_messages_refresh_activity_and_have_last_message_time(self):
        self.now += 86399
        self.send()
        self.now += 2
        topic = self.call('a', 'list')['topics'][0]
        self.assertEqual(87399, topic['last_message_at'])
        self.assertEqual(87399, topic['last_activity'])

    def test_opt_in_history_unsubscribe_and_paging(self):
        self.send()
        self.call('b', 'subscribe', topic='phone')
        self.assertEqual([], self.call('b', 'inbox')['messages'])
        self.call('c', 'subscribe', topic='phone', from_start=True)
        batch = self.call('c', 'inbox')
        self.assertEqual(1, len(batch['messages']))
        self.call('c', 'unsubscribe', topic='phone')
        self.assertEqual([], self.call('c', 'inbox')['messages'])
        self.send('m2')
        page = self.call('a', 'read', topic='phone', limit=1)
        self.assertIsNotNone(page['next_after'])
        self.assertEqual(1, len(self.call('a', 'read', topic='phone', after=page['next_after'])['messages']))

    def test_delivery_budget_eventually_delivers_every_message(self):
        self.call('b', 'subscribe', topic='phone')
        for i in range(30):
            self.send(str(i), '\u4e2d' * 2000)
        ids = []
        while True:
            batch = self.call('b', 'inbox')
            if not batch['messages']:
                break
            self.assertLess(len(json.dumps(batch, ensure_ascii=False).encode()), 14000)
            ids.extend(m['id'] for m in batch['messages'])
            self.call('b', 'ack', batch_id=batch['batch_id'])
        self.assertEqual(30, len(set(ids)))

    def test_concurrent_claim_first_wins_and_fenced_release(self):
        def claim(i):
            bus = Topics(self.path, lambda: self.now)
            try:
                return str(i), bus.dispatch(str(i), {'action': 'claim', 'topic': 'phone', 'request_id': 'claim1'})
            finally:
                bus.close()
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            results = list(pool.map(claim, range(8)))
        winners = [(a, r) for a, r in results if r['acquired']]
        self.assertEqual(1, len(winners))
        actor, winner = winners[0]
        with self.assertRaises(ValueError):
            self.call('other', 'release', topic='phone', token=winner['token'])
        self.call(actor, 'release', topic='phone', token=winner['token'])
        self.assertTrue(self.call('other', 'claim', topic='phone', request_id='new')['acquired'])

    def seed_legacy_lease(self, topic, seconds=3600, receipt_seconds=300):
        """Persist an old-format row/receipt, independent of the new admission policy."""
        self.call('a', 'create', topic=topic)
        tid = self.bus.topic(topic)['id']
        token = 'synthetic-legacy-token'
        self.bus.db.execute('INSERT INTO leases VALUES(?,?,?,?,?)',
                            (tid, 'a', token, self.now, self.now + seconds))
        result = {'acquired': True, 'token': token, 'expires_at': self.now + seconds}
        self.bus.db.execute('INSERT INTO receipts VALUES(?,?,?,?,?)',
                            ('a', 'legacy', json.dumps(['claim', tid, receipt_seconds]),
                             json.dumps(result), self.now))
        return tid, token

    def test_every_topic_name_defaults_to_sixty_seconds(self):
        names = ['phone', 'device/phone', 'resource/control-phone-rpc',
                 'custom/my-ui', 'resource/android-build', 'unrelated']
        claims = []
        for index, name in enumerate(names):
            self.call('a', 'create', topic=name)
            lease = self.call('a', 'claim', topic=name, request_id='first-' + str(index))
            self.assertTrue(lease['acquired'])
            self.assertEqual(1060, lease['expires_at'])
            self.assertEqual(1300, lease['lease_deadline'])
            claims.append((name, lease))
        self.now = 1030
        for name, lease in claims:
            renewed = self.call('a', 'renew', topic=name, token=lease['token'])
            self.assertEqual(1090, renewed['expires_at'])
            self.assertEqual(1300, renewed['lease_deadline'])

    def test_all_aliases_reject_claim_and_renew_over_sixty(self):
        for index, name in enumerate(['phone', 'resource/control-phone-rpc', 'custom/alias', 'resource/build']):
            self.call('a', 'create', topic=name)
            for value in [61, 120, 300, 3600, 4, True, 60.0]:
                with self.subTest(topic=name, seconds=value):
                    with self.assertRaises(ValueError):
                        self.call('a', 'claim', topic=name, request_id='invalid', lease_seconds=value)
            lease = self.call('a', 'claim', topic=name, request_id='valid-' + str(index), lease_seconds=60)
            self.assertEqual(1060, lease['expires_at'])
            for value in [61, 120, 300, 3600, 4, True, 60.0]:
                with self.subTest(topic=name, renew_seconds=value):
                    with self.assertRaises(ValueError):
                        self.call('a', 'renew', topic=name, token=lease['token'], lease_seconds=value)
            row = self.bus.db.execute('SELECT * FROM leases WHERE topic_id=?', (self.bus.topic(name)['id'],)).fetchone()
            self.assertEqual(1060, row['expires'])
            self.assertEqual(1000, row['started'])

    def test_five_second_claim_is_valid_and_expires_at_boundary(self):
        first = self.call('a', 'claim', topic='phone', request_id='minimum', lease_seconds=5)
        self.assertEqual(1005, first['expires_at'])
        self.now = 1005
        self.assertTrue(self.call('b', 'claim', topic='phone', request_id='next')['acquired'])
        with self.assertRaises(ValueError):
            self.call('a', 'renew', topic='phone', token=first['token'])

    def test_renewals_keep_original_start_and_stop_at_five_minutes(self):
        name = 'custom/not-a-phone-alias'
        self.call('a', 'create', topic=name)
        first = self.call('a', 'claim', topic=name, request_id='first')
        for now in [1050, 1100, 1150, 1200, 1250, 1299]:
            self.now = now
            renewed = self.call('a', 'renew', topic=name, token=first['token'])
            self.assertEqual(min(now + 60, 1300), renewed['expires_at'])
            self.assertEqual(1300, renewed['lease_deadline'])
            row = self.bus.db.execute('SELECT started FROM leases').fetchone()
            self.assertEqual(1000, row['started'])
        self.now = 1300
        with self.assertRaisesRegex(ValueError, 'lease ended') as error:
            self.call('a', 'renew', topic=name, token=first['token'])
        self.assertNotIn(first['token'], str(error.exception))
        # Failed renewal must commit expiry housekeeping rather than revive the hold.
        self.assertEqual(0, self.bus.db.execute('SELECT COUNT(*) FROM leases').fetchone()[0])
        self.assertTrue(self.call('b', 'claim', topic=name, request_id='next')['acquired'])
        replay = self.call('a', 'claim', topic=name, request_id='first')
        self.assertFalse(replay['acquired'])
        self.assertNotIn('token', replay)
        self.assertEqual('b', replay['current_owner']['actor'])

    def test_replay_reports_current_expiry_without_renewing(self):
        first = self.call('a', 'claim', topic='phone', request_id='c1')
        self.now = 1040
        self.call('a', 'renew', topic='phone', token=first['token'], lease_seconds=60)
        self.now = 1050
        again = self.call('a', 'claim', topic='phone', request_id='c1')
        self.assertEqual(first['token'], again['token'])
        self.assertTrue(again['replayed_receipt'])
        self.assertTrue(again['original_acquired'])
        self.assertTrue(again['acquired'])
        self.assertEqual(1100, again['expires_at'])
        with self.assertRaises(ValueError):
            self.call('a', 'claim', topic='phone', request_id='c1', lease_seconds=30)
        self.now = 1100
        ended = self.call('a', 'claim', topic='phone', request_id='c1')
        self.assertFalse(ended['acquired'])
        self.assertIsNone(ended['expires_at'])
        self.assertIsNone(ended['current_owner'])
        self.assertNotIn('token', ended)
        self.assertEqual(0, self.bus.db.execute('SELECT COUNT(*) FROM leases').fetchone()[0])
        fresh = self.call('a', 'claim', topic='phone', request_id='fresh')
        self.assertNotEqual(first['token'], fresh['token'])
        self.assertFalse(self.call('a', 'claim', topic='phone', request_id='c1')['acquired'])

    def test_denied_receipt_does_not_claim_after_owner_expires(self):
        self.call('a', 'claim', topic='phone', request_id='owner')
        denied = self.call('b', 'claim', topic='phone', request_id='denied')
        self.assertFalse(denied['acquired'])
        self.assertNotIn('token', denied)
        self.now = 1060
        replay = self.call('b', 'claim', topic='phone', request_id='denied')
        self.assertFalse(replay['original_acquired'])
        self.assertFalse(replay['acquired'])
        self.assertIsNone(replay['current_owner'])
        self.assertTrue(self.call('b', 'claim', topic='phone', request_id='fresh')['acquired'])

    def test_legacy_migration_clamps_long_hold_without_restarting_it(self):
        tid, token = self.seed_legacy_lease('custom/old-long-hold')
        self.now = 1050
        listed = self.call('b', 'list')['topics']
        row = next(t for t in listed if t['name'] == 'custom/old-long-hold')
        self.assertEqual(1300, row['lease_expires_at'])
        self.bus.close()
        self.bus = Topics(self.path, lambda: self.now)
        stored = self.bus.db.execute('SELECT * FROM leases WHERE topic_id=?', (tid,)).fetchone()
        self.assertEqual((1000, 1300), (stored['started'], stored['expires']))
        self.assertFalse(self.call('b', 'claim', topic='custom/old-long-hold', request_id='blocked')['acquired'])
        renewed = self.call('a', 'renew', topic='custom/old-long-hold', token=token)
        self.assertEqual(1110, renewed['expires_at'])
        self.assertEqual(1300, renewed['lease_deadline'])

    def test_migration_never_extends_an_existing_short_expiry(self):
        tid, token = self.seed_legacy_lease('custom/short', seconds=40, receipt_seconds=40)
        self.now = 1030
        self.call('a', 'gc')
        self.assertEqual(1040, self.bus.db.execute('SELECT expires FROM leases WHERE topic_id=?', (tid,)).fetchone()[0])
        self.now = 1040
        with self.assertRaises(ValueError):
            self.call('a', 'release', topic='custom/short', token=token)
        self.assertEqual(0, self.bus.db.execute('SELECT COUNT(*) FROM leases').fetchone()[0])

    def test_gc_removes_legacy_3600_hold_at_original_300_deadline(self):
        self.seed_legacy_lease('resource/build', receipt_seconds=3600)
        self.now = 1300
        self.call('b', 'gc')
        self.assertEqual(0, self.bus.db.execute('SELECT COUNT(*) FROM leases').fetchone()[0])
        self.assertTrue(self.call('b', 'claim', topic='resource/build', request_id='new')['acquired'])

    def test_legacy_default_retry_for_custom_name_uses_clamped_current_lease(self):
        topic = 'custom/renamed-ui'
        self.seed_legacy_lease(topic)
        self.now = 1050
        replay = self.call('a', 'claim', topic=topic, request_id='legacy')
        self.assertTrue(replay['acquired'])
        self.assertEqual(1300, replay['expires_at'])
        self.assertEqual(1300, replay['lease_deadline'])
        # A new explicit value is not the historical omitted default fingerprint.
        with self.assertRaises(ValueError):
            self.call('a', 'claim', topic=topic, request_id='legacy', lease_seconds=60)
        self.now = 1300
        replay = self.call('a', 'claim', topic=topic, request_id='legacy')
        self.assertTrue(replay['original_acquired'])
        self.assertFalse(replay['acquired'])
        self.assertIsNone(replay['expires_at'])
        self.assertNotIn('token', replay)
        self.assertEqual(1360, self.call('b', 'claim', topic=topic, request_id='new')['expires_at'])

    def test_old_explicit_overlong_retry_rejected_but_hold_cleaned(self):
        self.seed_legacy_lease('custom/old-explicit', receipt_seconds=3600)
        self.now = 1301
        with self.assertRaises(ValueError):
            self.call('a', 'claim', topic='custom/old-explicit', request_id='legacy', lease_seconds=3600)
        self.assertEqual(0, self.bus.db.execute('SELECT COUNT(*) FROM leases').fetchone()[0])

    def test_failed_validation_still_expires_or_clamps_every_alias(self):
        stale_tid, _ = self.seed_legacy_lease('custom/stale')
        self.now = 1300
        self.call('a', 'create', topic='custom/live')
        live_tid = self.bus.topic('custom/live')['id']
        failures = [('a', []), ('', {'action': 'list'}), ('a', {'action': []}),
                    ('a', {'action': 'inbox', 'extra': True}),
                    ('a', {'action': 'claim', 'topic': 'phone', 'request_id': 'bad', 'lease_seconds': 61}),
                    ('a', {'action': 'release', 'topic': 'phone', 'token': 'not-owned'})]
        for actor, args in failures:
            with self.subTest(args=args):
                self.bus.db.execute('INSERT OR REPLACE INTO leases VALUES(?,?,?,?,?)', (stale_tid,'a','old',1000,4600))
                self.bus.db.execute('INSERT OR REPLACE INTO leases VALUES(?,?,?,?,?)', (live_tid,'a','live',1250,4850))
                with self.assertRaises(ValueError):
                    self.bus.dispatch(actor, args)
                rows = self.bus.db.execute('SELECT topic_id,started,expires FROM leases').fetchall()
                self.assertEqual([(live_tid,1250,1550)], [tuple(row) for row in rows])

    def test_request_mutations_rollback_but_expiry_housekeeping_commits(self):
        tid, _ = self.seed_legacy_lease('custom/stale')
        self.now = 1300
        original = self.bus.execute
        def fail_after_write(*args):
            original(*args)
            raise RuntimeError('synthetic failure after request writes')
        for action, args in [('send', {'text': 'pending', 'request_id': 'send-failed'}),
                             ('claim', {'request_id': 'claim-failed'})]:
            with self.subTest(action=action):
                self.bus.db.execute('INSERT OR REPLACE INTO leases VALUES(?,?,?,?,?)', (tid,'a','old',1000,4600))
                with patch.object(self.bus, 'execute', side_effect=fail_after_write):
                    with self.assertRaises(RuntimeError):
                        self.call('b', action, topic='custom/stale', **args)
                self.assertFalse(self.bus.db.in_transaction)
                self.assertEqual(0, self.bus.db.execute('SELECT COUNT(*) FROM leases').fetchone()[0])
                self.assertEqual(0, self.bus.db.execute('SELECT COUNT(*) FROM messages').fetchone()[0])
                self.assertEqual(0, self.bus.db.execute("SELECT COUNT(*) FROM receipts WHERE actor='b'").fetchone()[0])
                self.assertEqual(1000, self.bus.topic('custom/stale')['last_activity'])
        self.assertTrue(self.call('b', 'claim', topic='custom/stale', request_id='after-rollback')['acquired'])

    def test_partial_batch_expiry_preserves_live_topic_messages(self):
        self.call('a', 'configure', topic='phone', ttl_seconds=60)
        self.call('a', 'create', topic='long')
        for name in ['phone', 'long']:
            self.call('b', 'subscribe', topic=name)
            self.send(name, name, topic=name)
        first = self.call('b', 'inbox')
        self.now += 61
        replay = self.call('b', 'inbox')
        self.assertEqual(first['batch_id'], replay['batch_id'])
        self.assertEqual(['long'], [m['topic'] for m in replay['messages']])
        self.call('b', 'ack', batch_id=replay['batch_id'])
        self.assertEqual([], self.call('b', 'inbox')['messages'])

    def test_invalid_arguments_do_not_commit(self):
        for args in [dict(action='configure', ttl_seconds=True), dict(action='send', topic='phone', text='x'*2001, request_id='bad'), dict(action='create', topic='../bad name'), dict(action='subscribe', topic='phone', from_start='yes'), dict(action='inbox', actor='other')]:
            with self.assertRaises(ValueError):
                self.bus.dispatch('a', args)
        self.assertEqual([], self.call('a', 'read', topic='phone')['messages'])


if __name__ == '__main__':
    unittest.main()
