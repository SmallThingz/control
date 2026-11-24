#!/usr/bin/env python3
"""Synthetic input-binding controls only; no APK/ABI/build acceptance fixtures."""
import copy
import gzip
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import prepare as p


def h(data):
    return hashlib.sha256(data).hexdigest()


class IdentityTests(unittest.TestCase):
    def setUp(self):
        self.packet = dict(schema=1, **p.IDENTITY, new_candidate_acceptance=False,
                           final_campaign_acceptance=False, actual=None)

    def test_deferred_inputs_are_pending(self):
        with self.assertRaises(p.Pending):
            p.validate_packet(self.packet)

    def test_every_frozen_identity_rejects_change(self):
        for key in p.IDENTITY:
            with self.subTest(key=key):
                packet = copy.deepcopy(self.packet)
                packet[key] = 'stale'
                with self.assertRaisesRegex(ValueError, 'Wrong frozen identity'):
                    p.validate_identity(packet)

    def test_prior_candidate_and_wrong_pairings_rejected(self):
        for value in (p.OLD_APK, p.BASELINE, p.OBSERVER):
            self.packet['actual'] = {'signed_apk': {'sha256': value}}
            with self.assertRaisesRegex(ValueError, 'Stale/wrong'):
                p.validate_identity(self.packet)

    def test_placeholder_digest_rejected(self):
        for value in (None, '0' * 64, 'a' * 64, 'bad'):
            with self.subTest(value=value), self.assertRaises(ValueError):
                p.digest(value)

    def test_unknown_schema_rejected(self):
        for value in (2, True):
            self.packet['schema'] = value
            with self.assertRaisesRegex(ValueError, 'schema'):
                p.validate_identity(self.packet)

    def test_claimed_acceptance_rejected(self):
        for key in ('new_candidate_acceptance', 'final_campaign_acceptance'):
            packet = copy.deepcopy(self.packet)
            packet[key] = True
            with self.assertRaisesRegex(ValueError, 'assert'):
                p.validate_identity(packet)

    def test_missing_packet_file_rejected(self):
        self.packet['actual'] = dict(signed_apk={'sha256': h(b'SYNTHETIC not an APK')}, files={})
        with self.assertRaisesRegex(ValueError, 'file set'):
            p.validate_identity(self.packet)


class FileTests(unittest.TestCase):
    def setUp(self):
        scratch = p.NAMESPACE / '.tmp'
        scratch.mkdir(exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(prefix='binding-control-', dir=scratch)
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.file = self.root / 'synthetic.txt'
        self.file.write_bytes(b'SYNTHETIC input hash control, not an APK/JAR or result')
        self.spec = p.pin(self.file)

    def test_exact_bytes_rehash(self):
        self.assertEqual(p.verify_file(self.spec), self.file)

    def test_changed_same_size_content_rejected(self):
        self.file.write_bytes(b'X' * self.spec['bytes'])
        with self.assertRaisesRegex(ValueError, 'hash changed'):
            p.verify_file(self.spec)

    def test_changed_size_rejected(self):
        self.file.write_bytes(b'SYNTHETIC changed')
        with self.assertRaisesRegex(ValueError, 'size changed'):
            p.verify_file(self.spec)

    def test_symlink_file_rejected(self):
        link = self.root / 'link'
        link.symlink_to(self.file)
        self.spec['path'] = str(link)
        with self.assertRaisesRegex(ValueError, 'Symlink'):
            p.verify_file(self.spec)

    def test_symlink_parent_rejected(self):
        link = self.root / 'parent-link'
        link.symlink_to(self.root, target_is_directory=True)
        self.spec['path'] = str(link / self.file.name)
        with self.assertRaisesRegex(ValueError, 'Symlink'):
            p.verify_file(self.spec)

    def test_directory_rejected(self):
        self.spec['path'] = str(self.root)
        with self.assertRaisesRegex(ValueError, 'regular'):
            p.verify_file(self.spec)

    def test_inode_replacement_during_hash_rejected(self):
        original_hash = p.sha
        def replacement(path):
            result = original_hash(path)
            replacement_file = self.root / 'replacement'
            replacement_file.write_bytes(Path(path).read_bytes())
            replacement_file.replace(path)
            return result
        with patch.object(p, 'sha', side_effect=replacement):
            with self.assertRaisesRegex(ValueError, 'during hashing'):
                p.verify_file(self.spec)

    def test_write_refuses_existing_file(self):
        with self.assertRaises(FileExistsError):
            p.write_new(self.file, 'overwrite')
        self.assertEqual(p.sha(self.file), self.spec['sha256'])

    def test_write_rejects_symlink_parent_before_mkdir(self):
        link = self.root / 'output-link'
        link.symlink_to(self.root, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, 'Symlink output'):
            p.write_new(link / 'must-not-create' / 'result.json', 'SYNTHETIC')
        self.assertFalse((self.root / 'must-not-create').exists())

    def test_raw_and_compressed_pairing(self):
        data = b'SYNTHETIC mapping control\n'
        path = self.root / 'mapping.txt.gz'
        path.write_bytes(gzip.compress(data, mtime=0))
        row = dict(original_path=p.RD + '/app/build/outputs/mapping/uiQa/mapping.txt',
                   sha256=p.sha(path), bytes=path.stat().st_size,
                   original_sha256=h(data), original_bytes=len(data), source_unchanged_after_copy=True)
        p.validate_compressed(path, row, path.name)
        for key, value in [('original_sha256', h(b'wrong raw bytes')), ('original_path', '/old/mapping.txt'),
                           ('source_unchanged_after_copy', False), ('original_bytes', 1)]:
            with self.subTest(key=key):
                changed = dict(row, **{key: value})
                with self.assertRaises(ValueError):
                    p.validate_compressed(path, changed, path.name)


class ProvenanceTests(unittest.TestCase):
    def setUp(self):
        self.actual = dict(signed_apk={'sha256': h(b'SYNTHETIC candidate')},
                           files={'source-hashes.json': {'sha256': h(b'SYNTHETIC inventory')},
                                  'source-before.json': {'sha256': h(b'SYNTHETIC before')}})
        self.provenance = dict(commit=p.SOURCE, library_commit=p.LIBRARY,
                               source_worktree=p.RD, rd_evidence_packet=p.RD_PACKET,
                               build_exit_code=0, build_finished=True,
                               build_arguments=['SYNTHETIC test argument; no build invoked'],
                               source_hash_receipt_sha256=self.actual['files']['source-hashes.json']['sha256'],
                               source_before_sha256=self.actual['files']['source-before.json']['sha256'])
        self.before = {'third_party/native-ui/source.json': p.PIN,
                       'app/qa-app-proguard-rules.pro': h(b'SYNTHETIC rules')}
        self.after = copy.deepcopy(self.before)
        self.snapshot = dict(source_commit=p.SOURCE, source_worktree=p.RD)
        self.signing = dict(signed_apk_sha256=self.actual['signed_apk']['sha256'], verified=True,
                            certificate_sha256=h(b'SYNTHETIC public cert; no signer verification performed'))

    def check(self):
        return p.validate_source(self.provenance, self.before, self.after, self.snapshot, self.signing, self.actual)

    def test_consistent_metadata_returns_no_acceptance(self):
        self.assertIsNone(self.check())

    def test_source_changed_during_build_rejected(self):
        self.after['changed.kt'] = h(b'SYNTHETIC difference')
        with self.assertRaisesRegex(ValueError, 'Source changed'):
            self.check()

    def test_build_completion_required(self):
        for key, value in [('build_exit_code', 1), ('build_exit_code', False),
                           ('build_finished', False), ('build_arguments', [])]:
            with self.subTest(key=key, value=value):
                with patch.dict(self.provenance, {key: value}), self.assertRaises(ValueError):
                    self.check()

    def test_stale_provenance_and_paths_rejected(self):
        for key in ('commit', 'library_commit', 'source_worktree', 'rd_evidence_packet',
                    'source_hash_receipt_sha256', 'source_before_sha256'):
            with self.subTest(key=key), patch.dict(self.provenance, {key: 'stale'}):
                with self.assertRaises(ValueError):
                    self.check()

    def test_wrong_pin_inventory_rejected(self):
        self.before['third_party/native-ui/source.json'] = h(b'old pin')
        self.after = copy.deepcopy(self.before)
        with self.assertRaisesRegex(ValueError, 'final pin'):
            self.check()

    def test_cross_candidate_signing_rejected(self):
        self.signing['signed_apk_sha256'] = p.OLD_APK
        with self.assertRaisesRegex(ValueError, 'Signed APK'):
            self.check()

    def test_mapping_from_wrong_checkout_rejected(self):
        self.snapshot['source_worktree'] = '/old/checkout'
        with self.assertRaisesRegex(ValueError, 'mapping snapshot'):
            self.check()


class ProcedureTests(unittest.TestCase):
    def test_historical_hashes_and_unmodified_generic_gates(self):
        sources = p.sources()
        for name in ('review.py', 'typed/typed_review.py', 'typed/omission_structure.py',
                     'typed/run_controls.py', 'typed/TypedRetrace.java'):
            with self.subTest(name=name):
                self.assertEqual(sources[name], (p.HISTORY / name).read_text())
        assembly = sources['assemble_acceptance.py']
        self.assertIn("combined['summaries'][label]['reference_records'] == len(base['original_members'])", assembly)
        self.assertIn("row['fallback_used_as_proof'] is False", assembly)
        self.assertNotIn('prepare_final_v7 import', assembly)
        self.assertNotIn('/.worktree/plugin-final-rd', assembly)
        self.assertIn('--accepted-sha256', sources['make_binder_adapter.py'])
        self.assertNotIn('ROOT_COPY', sources['make_binder_adapter.py'])

    def test_changed_adaptation_anchor_rejected(self):
        for text in ('missing', 'old old'):
            with self.assertRaisesRegex(ValueError, 'anchor drift'):
                p.replace_once(text, 'old', 'new')

    def test_initialize_refuses_existing_namespace(self):
        with self.assertRaisesRegex(ValueError, 'already exists'):
            p.initialize()


if __name__ == '__main__':
    unittest.main(verbosity=2)
