import concurrent.futures
import json
from pathlib import Path
import tempfile
import unittest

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

    def test_claim_retry_expiry_and_bounded_renewal(self):
        first = self.call('a', 'claim', topic='phone', request_id='c1')
        again = self.call('a', 'claim', topic='phone', request_id='c1')
        self.assertEqual(first['token'], again['token'])
        with self.assertRaises(ValueError):
            self.call('a', 'claim', topic='phone', request_id='c1', lease_seconds=30)
        self.now += 50
        renewed = self.call('a', 'renew', topic='phone', token=first['token'], lease_seconds=120)
        self.assertEqual(1120, renewed['expires_at'])
        self.now += 71
        new = self.call('b', 'claim', topic='phone', request_id='c2')
        self.assertTrue(new['acquired'])
        self.assertFalse(self.call('a', 'claim', topic='phone', request_id='c1')['acquired'])
        with self.assertRaises(ValueError):
            self.call('a', 'release', topic='phone', token=first['token'])

    def test_control_phone_topic_lease_defaults_and_limits(self):
        topic = 'resource/control-phone-rpc'
        self.call('a', 'create', topic=topic)
        with self.assertRaises(ValueError):
            self.call('a', 'claim', topic=topic, request_id='too-long', lease_seconds=121)
        first = self.call('a', 'claim', topic=topic, request_id='short')
        self.assertEqual(1060, first['expires_at'])
        self.now += 30
        with self.assertRaises(ValueError):
            self.call('a', 'renew', topic=topic, token=first['token'], lease_seconds=121)
        renewed = self.call('a', 'renew', topic=topic, token=first['token'])
        self.assertEqual(1090, renewed['expires_at'])
        renewed = self.call('a', 'renew', topic=topic, token=first['token'], lease_seconds=120)
        self.assertEqual(1120, renewed['expires_at'])
        self.now = 1121
        self.assertTrue(self.call('b', 'claim', topic=topic, request_id='next')['acquired'])

    def test_control_phone_topic_replays_legacy_default_receipt(self):
        from unittest.mock import patch

        topic = 'resource/control-phone-rpc'
        self.call('a', 'create', topic=topic)
        with patch('topics.PHONE_TOPICS', {'phone', 'device/phone'}):
            first = self.call('a', 'claim', topic=topic, request_id='legacy')
        self.assertEqual(1300, first['expires_at'])
        self.now = 1301
        replay = self.call('a', 'claim', topic=topic, request_id='legacy')
        self.assertTrue(replay['replayed_receipt'])
        self.assertTrue(replay['original_acquired'])
        self.assertFalse(replay['acquired'])
        with self.assertRaises(ValueError):
            self.call('a', 'claim', topic=topic, request_id='legacy', lease_seconds=60)
        self.assertEqual(1361, self.call('b', 'claim', topic=topic, request_id='new')['expires_at'])

    def test_nonphone_resource_hold_expires_after_owner_stops(self):
        self.call('a', 'create', topic='resource/android-build')
        first = self.call('a', 'claim', topic='resource/android-build', request_id='build1', lease_seconds=600)
        self.assertTrue(first['acquired'])
        self.now += 590
        renewed = self.call('a', 'renew', topic='resource/android-build', token=first['token'], lease_seconds=3600)
        self.assertEqual(4600, renewed['expires_at'])
        self.now = 4601
        second = self.call('b', 'claim', topic='resource/android-build', request_id='build2')
        self.assertTrue(second['acquired'])
        with self.assertRaises(ValueError):
            self.call('a', 'release', topic='resource/android-build', token=first['token'])
        with self.assertRaises(ValueError):
            self.call('b', 'claim', topic='phone', request_id='too-long', lease_seconds=600)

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
