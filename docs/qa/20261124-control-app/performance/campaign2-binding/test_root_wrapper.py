"""Host-only synthetic checks. No Android calls, artifacts, input or acceptance."""
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import stat
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import root_wrapper as rw
import run_interface as ri

ROOT = Path(__file__).resolve().parents[5]
Q_SOURCE = ROOT / 'scripts/qa_recovery.py'
BOOT = '12345678-1234-1234-1234-123456789abc'
FOCUS = 'app.morphe.android.youtube/app.morphe.android.youtube.morphe_play_black_1'
AUDIO = 'RecordActivityMonitor dump time: synthetic\n\nEvents log: recording activity received\nold event'
TASKS = 'ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)\n  * Task{abc #77 A=10123:other.app}\n'
NEW_CANDIDATE = ('f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e',
                 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9',
                 'e17bec64e38a2d4f1758f993dc1199a57b321a1a')
PREVIOUS_CANDIDATE = ('090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a',
                      '10707630765ddbe92544a5a4858d6809295f4015',
                      'e17bec64e38a2d4f1758f993dc1199a57b321a1a')
OLD_CANDIDATE = ('43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628',
                 '67361ac238073f0810562f89a7963f65b5189846',
                 'b264272fba049b51ff157d997f3599c96a60fcba')


def digest(data):
    return hashlib.sha256(data).hexdigest()


class WrapperTest(unittest.TestCase):
    def setUp(self):
        owned = ROOT / '.tmp' / 'root-wrapper-tests'
        owned.mkdir(parents=True, exist_ok=True)
        # Retain only these tiny synthetic fixtures until this test finishes.
        self.temp = tempfile.TemporaryDirectory(dir=owned)
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.events = []
        self.run = self.make_interface()
        self.args = SimpleNamespace(mode='run', interface=self.root/'run.json',
                                    adapter=Path(ri.__file__).resolve(), qa_recovery=Q_SOURCE,
                                    observer=self.root/'synthetic-observer', admission=self.root/'admission.json',
                                    plan=self.root/'plan.json',
                                    output_parent=self.root, evidence_dir=self.root/'outer')
        self.admission = dict(schema='control-perf-root-admission-v1', authorized=True,
                              interface_sha256='', adapter_sha256=ri.sha(self.args.adapter),
                              qa_recovery_sha256=rw.QA_SHA, observer_sha256=rw.OBSERVER_SHA,
                              fixture_sha256=self.run['floating_reference']['reference_sha256'],
                              boot_id=BOOT, foreground_component=FOCUS, rotation=1,
                              not_before_wall_ms=time.time_ns()//1000000 - 1000,
                              expires_wall_ms=time.time_ns()//1000000 + 59000)
        self.stage()
        # Fresh install identity deliberately differs from historical UID 10709.
        self.snap = dict(schema=1, boot_id=BOOT,
                         qa=dict(package=rw.PACKAGE, uid=10842, apk_sha256=rw.APP_IDENTITIES['candidate'][0],
                                 version_code=36, stopped=False, processes=[]),
                         production=dict(package='app.smallthingz.control', uid=10001, apk_sha256='a'*64,
                                         version_code=36, stopped=False, processes=[dict(pid=123, start_ticks=100)]),
                         listeners=[dict(port=p, uid=10001, inode=p, ipv4_loopback=True) for p in (8765, 8766)],
                         qa_files={'ce/shared_prefs/rc.onboarding.xml': dict(sha256='b'*64, uid=10842, bytes=8)},
                         qa_service=dict(present=False, foreground=False, start_requested=False))
        self.q = rw.module_bytes('synthetic_q', Q_SOURCE.read_bytes(), Q_SOURCE)
        self.q.snapshot = Mock(side_effect=self.snapshot)
        self.q.command = Mock(side_effect=self.command)
        self.q.digest_file = Mock(return_value=dict(sha256=rw.OBSERVER_SHA, bytes=123))
        self.helper = self.start_patch(ri.subprocess, 'run', side_effect=self.helper_call)
        self.process = self.start_patch(ri.subprocess, 'Popen', side_effect=self.start_call)
        self.start_patch(rw.os, 'geteuid', return_value=0)
        self.start_patch(rw, 'owned_directory', side_effect=lambda p: rw.no_symlinks(p))
        # Real bytes/hashes/permissions, synthetic root ownership only.
        real_fstat = os.fstat
        def root_fstat(fd):
            s = real_fstat(fd)
            fields = ('st_dev', 'st_ino', 'st_mode', 'st_uid', 'st_gid', 'st_size', 'st_mtime_ns', 'st_ctime_ns')
            return SimpleNamespace(**dict({k: getattr(s, k) for k in fields}, st_uid=0))
        self.start_patch(rw.os, 'fstat', side_effect=root_fstat)
        self.real_verify = rw.verified_bytes
        def verified(path, expected):
            if Path(path) == self.args.observer:
                rw.require(expected == rw.OBSERVER_SHA, 'synthetic_observer_pin')
                return b'SYNTHETIC observer, not an APK'
            return self.real_verify(path, expected)
        self.start_patch(rw, 'verified_bytes', side_effect=verified)

    def start_patch(self, target, name, **kwargs):
        p = patch.object(target, name, **kwargs)
        value = p.start()
        self.addCleanup(p.stop)
        return value

    def make_interface(self, role='candidate', rotation=1):
        width, height = 1220, 1952 if rotation == 0 else 1830
        helper = self.root/'helper.jar'
        helper.write_bytes(b'SYNTHETIC helper; never executed')
        fixture = dict(content_width_px=width, content_height_px=height, density_dpi=464,
                       rotation=rotation, display_id=0, launch_rect=[0, 80, width, 80+height],
                       helper_sha256=ri.sha(helper))
        launch = dict(device_helper_path=str(helper), helper=dict(path='helper.jar', sha256=ri.sha(helper)),
                      reference=dict(path='fixture.json', sha256=digest(json.dumps(fixture).encode())))
        app, source, library = rw.APP_IDENTITIES[role]
        params = dict(controlqa_app_sha256=app, controlqa_source_revision=source, controlqa_library_revision=library,
                      controlqa_test_sha256=rw.OBSERVER_SHA, controlqa_geometry=f'{width}x{height}@{rotation}',
                      controlqa_mode='perf-active', controlqa_contract='control-physical-perf-v2', disableAnalytics='true')
        params['class'] = ri.SELECTION
        item = dict(planned_attempt_id='synthetic-01', planned_sequence=0, mode='perf-active',
                    pair_index=0, role=role, raw_transcript_path='synthetic/01.txt')
        return ri.make_interface(item, params, launch, fixture, 'a'*32, ri.WINDOW_V8)

    def rebind(self):
        r = self.run
        self.run = ri.make_interface(r, r['parameters'], r['floating_launch'], r['fixture'],
                                     r['floating_reference']['nonce'], r['floating_reference']['version'])

    def stage(self):
        self.args.interface.write_text(json.dumps(self.run))
        self.args.interface_sha256 = ri.sha(self.args.interface)
        self.args.adapter_sha256 = ri.sha(self.args.adapter)
        slot = {k: self.run[k] for k in ('planned_attempt_id', 'planned_sequence', 'mode', 'pair_index', 'role', 'raw_transcript_path')}
        slot.update(executed=False, requires_root_wrapper=True,
                    root_wrapper_run=dict(path='host/run-00.json', sha256=self.args.interface_sha256))
        self.plan = dict(schema='control-perf-planned-invocations-v1', invocations=[slot],
                         root_wrapper_adapter=dict(path='host/run_interface.py', sha256=self.args.adapter_sha256))
        self.stage_plan()
        self.admission['interface_sha256'] = self.args.interface_sha256
        self.args.admission.write_text(json.dumps(self.admission))
        self.args.admission_sha256 = ri.sha(self.args.admission)

    def stage_plan(self):
        self.args.plan.write_text(json.dumps(self.plan))
        self.args.plan_sha256 = ri.sha(self.args.plan)
        self.admission['plan_sha256'] = self.args.plan_sha256
        self.args.admission.write_text(json.dumps(self.admission))
        self.args.admission_sha256 = ri.sha(self.args.admission)

    def snapshot(self, expected):
        self.events.append('observe')
        rw.require(expected == self.snap['qa']['apk_sha256'], 'qa_apk_hash_mismatch')
        return copy.deepcopy(self.snap)

    def command(self, *args):
        if args == ('/system/bin/pm', 'path', '--user', '0', rw.PACKAGE+'.test'):
            return 'package:/data/app/synthetic/base.apk\n'
        if args == ('/system/bin/dumpsys', 'activity', 'activities'):
            return TASKS
        if args == ('/system/bin/dumpsys', 'audio'):
            return AUDIO
        if args == ('/system/bin/dumpsys', 'input_method'):
            return 'mInputShown=false'
        if args == ('/system/bin/dumpsys', 'window', 'displays'):
            rotation = self.run['floating_reference']['rotation']*90
            return f'mDisplayId=0\nmCurrentFocus=Window{{a u0 {FOCUS}}}\nmDisplayRotation=ROTATION_{rotation}\n'
        raise AssertionError('Unexpected command: '+repr(args))

    def helper_call(self, argv, **kwargs):
        self.events.append(argv[3])
        data = dict(nonce=self.run['floating_reference']['nonce'], uid=0, mode=argv[3], display=0,
                    windowing_mode=5, bounds=' '.join(argv[-4:]), launched=False, start_result=0)
        return SimpleNamespace(returncode=0, stdout=json.dumps(data), stderr='')

    def transcript(self):
        return ''.join(f'INSTRUMENTATION_STATUS: {k}={v}\n' for k, v in self.run['armed_status'].items()) + \
            'INSTRUMENTATION_STATUS_CODE: 0\nSYNTHETIC terminal tail\n'

    def start_call(self, argv, **kwargs):
        self.events.append('instrumentation')
        return SimpleNamespace(stdout=io.StringIO(self.transcript()), wait=lambda: 0)

    def operate(self, adapter=ri):
        return rw.operate(self.args, adapter, self.q, self.run, self.admission)

    def saved(self, name):
        return json.loads((self.args.evidence_dir/name).read_text())

    def cli_args(self, mode):
        args = [mode]
        for name in ('interface', 'adapter', 'admission', 'plan'):
            args.extend(['--'+name, str(getattr(self.args, name)),
                         '--'+name+'-sha256', getattr(self.args, name+'_sha256')])
        args.extend(['--qa-recovery', str(self.args.qa_recovery), '--observer', str(self.args.observer)])
        if mode == 'run':
            args.extend(['--output-parent', str(self.args.output_parent), '--evidence-dir', str(self.args.evidence_dir)])
        return args

    def cli_with_mocked_device(self, mode):
        original_module = rw.module_bytes
        def module(name, data, path):
            # Keep real input/hash validation, adapter loading, CLI and filesystem
            # writes; only device observation and subprocesses are synthetic.
            return self.q if name == 'bound_qa_recovery' else original_module(name, data, path)
        with patch.object(rw, 'module_bytes', side_effect=module), \
                patch('sys.stdout', new_callable=io.StringIO) as output:
            code = rw.main(self.cli_args(mode))
        return code, json.loads(output.getvalue())

    def check_cli_private_outputs(self, *, failed=False):
        if failed:
            self.process.side_effect = lambda *a, **k: SimpleNamespace(stdout=io.StringIO(self.transcript()), wait=lambda: 1)
        previous = os.umask(0o022)
        try:
            with patch.object(os, 'chmod', side_effect=AssertionError('no permission normalization')), \
                    patch.object(os, 'fchmod', side_effect=AssertionError('no permission normalization')):
                code, summary = self.cli_with_mocked_device('run')
            self.assertEqual(os.umask(0o022), 0o022, 'CLI must restore its incoming process umask')
            self.assertEqual(code, 1 if failed else 0)
            self.assertEqual(summary['status'], 'held' if failed else 'orchestration_complete')
            attempt = self.root/self.run['planned_attempt_id']
            self.assertEqual((attempt/'stdout.txt').read_text(), self.transcript())
            self.assertEqual({p.name for p in attempt.iterdir()}, {
                'run-interface.json', 'preflight.json', 'probe.json', 'stdout.txt', 'launch.json', 'orchestration.json'})
            self.assertEqual({p.name for p in self.args.evidence_dir.iterdir()}, {
                'before.json', 'admission.json', 'run-interface.json', 'before-checks.json', 'guard.json',
                'guard-preservation.json', 'adapter-receipt.json', 'after.json', 'preservation.json', 'outer-receipt.json'})
            for directory in (attempt, self.args.evidence_dir):
                info = directory.stat()
                self.assertEqual(stat.S_IMODE(info.st_mode), 0o700)
                self.assertEqual(info.st_uid, os.getuid())
                for path in directory.iterdir():
                    info = path.stat()
                    self.assertTrue(stat.S_ISREG(info.st_mode))
                    self.assertEqual(stat.S_IMODE(info.st_mode), 0o600, path.name)
                    self.assertEqual(info.st_uid, os.getuid())
        finally:
            os.umask(previous)

    def test_cli_run_from_umask022_creates_private_uploader_compatible_outputs(self):
        self.check_cli_private_outputs()

    def test_cli_failed_run_keeps_private_raw_and_restores_umask022(self):
        self.check_cli_private_outputs(failed=True)

    def test_cli_preflight_does_not_write_or_change_umask(self):
        paths = sorted(self.root.rglob('*'))
        with patch.object(rw.os, 'umask', side_effect=AssertionError('read-only preflight must not set umask')):
            code, summary = self.cli_with_mocked_device('preflight')
        self.assertEqual(code, 0)
        self.assertEqual(summary['status'], 'preflight_ready')
        self.assertEqual(paths, sorted(self.root.rglob('*')))
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def test_exact_q8cd_source_pin(self):
        self.assertEqual(digest(Q_SOURCE.read_bytes()), rw.QA_SHA)

    def test_dispatch_freshness_adapter_pin_and_legacy_refusal_before_execution(self):
        self.assertEqual(ri.sha(Path(ri.__file__)), rw.ADAPTER_SHA)
        self.args.adapter = self.root/'legacy-adapter.py'
        self.args.adapter.write_text('raise AssertionError("legacy adapter must not execute")')
        self.stage()  # Internally matched plan/admission hashes do not override the reviewed pin.
        with patch.object(rw, 'module_bytes') as execute:
            with self.assertRaisesRegex(rw.Hold, 'dispatch_freshness_adapter_required'):
                rw.load(self.args)
            execute.assert_not_called()
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def test_load_exact_roles_and_all_three_geometries(self):
        for role in ('candidate', 'baseline'):
            for rotation in (0, 1, 3):
                with self.subTest(role=role, rotation=rotation):
                    self.run = self.make_interface(role, rotation)
                    self.admission.update(rotation=rotation, fixture_sha256=self.run['floating_reference']['reference_sha256'])
                    self.stage()
                    self.assertEqual(rw.load(self.args)[2], self.run)
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def stage_candidate_identity(self, identity):
        self.run['parameters'].update(zip(
            ('controlqa_app_sha256', 'controlqa_source_revision', 'controlqa_library_revision'), identity))
        self.rebind()
        self.stage()  # Internally valid interface, plan and admission cannot override the exact app pin.

    def test_cli_preflight_accepts_exact_f233e4e17_candidate(self):
        self.stage_candidate_identity(NEW_CANDIDATE)
        self.snap['qa']['apk_sha256'] = NEW_CANDIDATE[0]
        paths = sorted(self.root.rglob('*'))
        code, summary = self.cli_with_mocked_device('preflight')
        self.assertEqual(code, 0)
        self.assertEqual(summary['status'], 'preflight_ready')
        self.assertEqual(paths, sorted(self.root.rglob('*')))
        self.q.snapshot.assert_called_once_with(NEW_CANDIDATE[0])
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def test_cli_run_rejects_old_and_mixed_candidate_identities_before_observation(self):
        identities = [OLD_CANDIDATE, PREVIOUS_CANDIDATE]
        for prior in (OLD_CANDIDATE, PREVIOUS_CANDIDATE):
            for index in range(3):
                mixed = list(NEW_CANDIDATE)
                mixed[index] = prior[index]
                if tuple(mixed) != NEW_CANDIDATE:
                    identities.append(tuple(mixed))
        for identity in identities:
            with self.subTest(identity=identity):
                self.stage_candidate_identity(identity)
                self.snap['qa']['apk_sha256'] = identity[0]
                paths = sorted(self.root.rglob('*'))
                with self.assertRaisesRegex(rw.Hold, 'final_or_baseline_identity_required'):
                    rw.load(self.args)
                code, summary = self.cli_with_mocked_device('run')
                self.assertEqual(code, 1)
                self.assertEqual(summary['status'], 'held')
                self.assertFalse(summary['launch_dispatch_consumed'])
                self.assertEqual(paths, sorted(self.root.rglob('*')))
        self.q.snapshot.assert_not_called()
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def test_load_rejects_nonroot_before_any_file_execution(self):
        with patch.object(rw.os, 'geteuid', return_value=1000), patch.object(rw, 'module_bytes') as execute:
            with self.assertRaisesRegex(rw.Hold, 'root_required'):
                rw.load(self.args)
            execute.assert_not_called()

    def test_interface_adapter_admission_and_q_hash_mismatch_prevent_execution(self):
        for field in ('interface_sha256', 'adapter_sha256', 'admission_sha256', 'plan_sha256', 'qa_recovery'):
            args = copy.copy(self.args)
            if field == 'qa_recovery':
                args.qa_recovery = self.root/'bad-q.py'
                args.qa_recovery.write_text('raise AssertionError("must not execute")')
            else:
                setattr(args, field, 'f'*64)
            with self.subTest(field=field), patch.object(rw, 'module_bytes') as execute:
                with self.assertRaisesRegex(rw.Hold, 'file_hash_mismatch'):
                    rw.load(args)
                execute.assert_not_called()

    def test_staged_interface_and_adapter_must_match_reviewed_plan(self):
        original = copy.deepcopy(self.plan)
        for target in ('root_wrapper_run', 'root_wrapper_adapter'):
            self.plan = copy.deepcopy(original)
            descriptor = self.plan['invocations'][0][target] if target == 'root_wrapper_run' else self.plan[target]
            descriptor['sha256'] = 'f'*64
            self.stage_plan()
            with self.subTest(target=target), self.assertRaisesRegex(rw.Hold, 'plan_.*_mismatch'):
                rw.load(self.args)

    def test_manifest_fields_duplicate_slots_and_nonprospective_entries_hold(self):
        original = copy.deepcopy(self.plan)
        for key, value in (('planned_sequence', 7), ('planned_sequence', False), ('mode', 'perf-record'),
                           ('pair_index', 3), ('role', 'baseline'), ('raw_transcript_path', 'other.txt'),
                           ('executed', True), ('requires_root_wrapper', False)):
            self.plan = copy.deepcopy(original)
            self.plan['invocations'][0][key] = value
            self.stage_plan()
            with self.subTest(key=key), self.assertRaises(rw.Hold):
                rw.load(self.args)
        self.plan = copy.deepcopy(original)
        self.plan['invocations'] *= 2
        self.stage_plan()
        with self.assertRaisesRegex(rw.Hold, 'plan_duplicate_slot'):
            rw.load(self.args)

    def test_rebinding_nonce_without_selected_plan_digest_update_holds(self):
        self.run['floating_reference']['nonce'] = 'd'*32
        self.rebind()
        self.args.interface.write_text(json.dumps(self.run))
        self.args.interface_sha256 = ri.sha(self.args.interface)
        self.admission['interface_sha256'] = self.args.interface_sha256
        self.stage_plan()  # The reviewed plan still binds the original bytes.
        with self.assertRaisesRegex(rw.Hold, 'plan_interface_mismatch'):
            rw.load(self.args)

    def test_staged_helper_hash_checked(self):
        (self.root/'helper.jar').write_text('changed')
        with self.assertRaisesRegex(rw.Hold, 'file_hash_mismatch'):
            rw.load(self.args)

    def test_bound_command_tamper_rejected(self):
        self.run['launch_argv'].append('extra')
        self.stage()
        with self.assertRaisesRegex(rw.Hold, 'interface_changed'):
            rw.load(self.args)

    def test_other_app_or_source_identity_cannot_be_rebound(self):
        for key in ('controlqa_app_sha256', 'controlqa_source_revision', 'controlqa_library_revision'):
            old = copy.deepcopy(self.run)
            self.run['parameters'][key] = 'f'*len(self.run['parameters'][key])
            self.rebind()
            self.stage()
            with self.subTest(key=key), self.assertRaisesRegex(rw.Hold, 'final_or_baseline_identity_required'):
                rw.load(self.args)
            self.run = old

    def test_other_observer_cannot_be_rebound(self):
        self.run['parameters']['controlqa_test_sha256'] = 'f'*64
        self.rebind()
        self.stage()
        with self.assertRaisesRegex(rw.Hold, 'common_v8_required'):
            rw.load(self.args)

    def test_geometry_mismatch_and_rotation_two_rejected(self):
        for change in ({'rotation': 3}, {'density_dpi': 465}, {'content_height_px': 1952}):
            old = copy.deepcopy(self.run)
            self.run['fixture'].update(change)
            self.stage()
            with self.subTest(change=change), self.assertRaises(ValueError):
                rw.load(self.args)
            self.run = old
        self.run['parameters']['controlqa_geometry'] = '1220x1830@2'
        self.stage()
        with self.assertRaises(ValueError):
            rw.load(self.args)

    def test_admission_false_truthy_wrong_binding_and_long_lived_rejected(self):
        cases = [('authorized', False), ('authorized', 'true'), ('authorized', 1),
                 ('adapter_sha256', 'f'*64), ('qa_recovery_sha256', 'f'*64),
                 ('fixture_sha256', 'f'*64), ('observer_sha256', 'f'*64), ('rotation', 3),
                 ('expires_wall_ms', self.admission['not_before_wall_ms']+60001)]
        original = copy.deepcopy(self.admission)
        for key, value in cases:
            self.admission = dict(original, **{key: value})
            self.stage()
            with self.subTest(key=key, value=value), self.assertRaises(rw.Hold):
                rw.load(self.args)

    def test_json_duplicates_nonfinite_and_symlinks_rejected(self):
        for raw in ('{"authorized":true,"authorized":false}', '{"value":NaN}'):
            with self.assertRaises(rw.Hold):
                rw.strict_json(raw)
        link = self.root/'link'
        link.symlink_to(self.args.interface)
        with self.assertRaisesRegex(rw.Hold, 'symlink_path'):
            self.real_verify(link, self.args.interface_sha256)
        with self.assertRaisesRegex(rw.Hold, 'absolute_path_required'):
            self.real_verify(Path('relative'), self.args.interface_sha256)

    def test_writable_and_wrong_owner_artifacts_rejected(self):
        self.args.interface.chmod(0o666)
        with self.assertRaisesRegex(rw.Hold, 'untrusted_file'):
            self.real_verify(self.args.interface, self.args.interface_sha256)
        with patch.object(rw.os, 'fstat', return_value=SimpleNamespace(st_mode=stat.S_IFREG|0o600, st_uid=999)):
            with self.assertRaisesRegex(rw.Hold, 'untrusted_file'):
                self.real_verify(self.args.interface, self.args.interface_sha256)

    def test_read_only_preflight_no_directories_or_adapter_calls_busy_video_allowed(self):
        self.args.mode = 'preflight'
        paths = sorted(self.root.rglob('*'))
        adapter = Mock()
        result = self.operate(adapter)
        self.assertEqual(result['status'], 'preflight_ready')
        self.assertEqual(paths, sorted(self.root.rglob('*')))
        adapter.run_slot.assert_not_called()
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def test_success_order_no_outer_work_in_rendezvous_and_new_uid(self):
        result = self.operate()
        self.assertEqual(result['status'], 'orchestration_complete')
        self.assertFalse(result['physical_performance_acceptance'])
        self.assertEqual(self.events, ['observe', 'observe', 'probe', 'instrumentation', 'launch', 'observe'])
        self.assertEqual(self.saved('before.json')['snapshot']['qa']['uid'], 10842)
        self.assertEqual(self.saved('after.json')['snapshot']['qa']['uid'], 10842)
        self.assertEqual((self.root/'synthetic-01/stdout.txt').read_text(), self.transcript())
        self.assertTrue(self.saved('preservation.json')['checks_passed'])
        self.assertEqual((self.args.evidence_dir/'before.json').stat().st_mode & 0o777, 0o600)

    def test_preflight_rejects_each_live_condition_without_attempt(self):
        observation = rw.observe(self.q, self.run)
        cases = [(['snapshot', 'qa_service', 'present'], True, 'qa_service_active'),
                 (['snapshot', 'boot_id'], 'other', 'boot_changed'),
                 (['qa_tasks'], [99], 'qa_tasks_present'),
                 (['physical', 'recording'], True, 'recording_active'),
                 (['physical', 'ime_shown'], True, 'ime_shown'),
                 (['physical', 'foreground_component'], 'other/.Activity', 'foreground_changed'),
                 (['physical', 'rotation'], 3, 'rotation_changed'),
                 (['physical', 'display_id'], 1, 'rotation_changed')]
        for path, value, code in cases:
            candidate = copy.deepcopy(observation)
            parent = candidate
            for key in path[:-1]:
                parent = parent[key]
            parent[path[-1]] = value
            with self.subTest(code=code), self.assertRaisesRegex(rw.Hold, code):
                rw.admit(candidate, self.admission)
        for row in (dict(uid=20000, port=18765), dict(uid=20000, port=18766), dict(uid=10842, port=8765)):
            candidate = copy.deepcopy(observation)
            candidate['snapshot']['listeners'].append(row)
            with self.assertRaisesRegex(rw.Hold, 'qa_listener_present'):
                rw.admit(candidate, self.admission)

    def test_expired_future_and_monotonic_stale_samples_rejected(self):
        obs = rw.observe(self.q, self.run)
        with self.assertRaisesRegex(rw.Hold, 'admission_expired'):
            rw.admit(obs, dict(self.admission, expires_wall_ms=obs['started_wall_ms']-1))
        with self.assertRaisesRegex(rw.Hold, 'admission_expired'):
            rw.admit(obs, dict(self.admission, not_before_wall_ms=obs['finished_wall_ms']+1))
        obs['started_monotonic_ns'] -= 61_000_000_000
        with self.assertRaisesRegex(rw.Hold, 'observation_stale'):
            rw.admit(obs, self.admission)

    def test_initial_hold_retains_before_after_without_consuming_slot(self):
        self.admission['foreground_component'] = 'other/.Activity'
        result = self.operate()
        self.assertEqual(result['status'], 'held')
        self.assertTrue(self.saved('before.json'))
        self.assertTrue(self.saved('after.json'))
        self.assertFalse((self.root/'synthetic-01').exists())
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def test_guard_failure_raises_and_never_returns_truthy_refusal(self):
        original = rw.observe
        count = 0
        def observed(*args):
            nonlocal count
            result = original(*args)
            count += 1
            if count == 2:
                result['physical']['ime_shown'] = True
            return result
        with patch.object(rw, 'observe', side_effect=observed):
            result = self.operate()
        self.assertEqual(result['status'], 'held')
        receipt = self.saved('adapter-receipt.json')
        self.assertIn('Hold: ime_shown', receipt['errors'])
        self.assertEqual(receipt['terminal_status'], 'not_started')
        self.assertFalse(receipt['launch_dispatch_consumed'])
        self.assertTrue(self.saved('after.json'))
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def test_failed_pre_run_preservation_checks_are_retained(self):
        self.snap['production']['processes'] = []
        result = self.operate()
        self.assertEqual(result['status'], 'held')
        self.assertFalse(self.saved('before-checks.json')['checks']['production_process_observed'])
        self.assertTrue(self.saved('after.json'))
        self.process.assert_not_called()

    def test_failed_after_preservation_retains_failed_check_and_raw(self):
        original = self.q.snapshot.side_effect
        count = 0
        def snapshot(expected):
            nonlocal count
            count += 1
            data = original(expected)
            if count == 3:
                data['qa_files']['ce/shared_prefs/rc.onboarding.xml']['sha256'] = 'c'*64
            return data
        self.q.snapshot.side_effect = snapshot
        result = self.operate()
        self.assertEqual(result['status'], 'held')
        self.assertTrue(result['requires_root_reconciliation'])
        self.assertFalse(self.saved('preservation.json')['checks']['qa_stable_file_hashes_preserved'])
        self.assertEqual((self.root/'synthetic-01/stdout.txt').read_text(), self.transcript())

    def test_failed_instrumentation_preserves_tail_and_after(self):
        self.process.side_effect = lambda *a, **k: SimpleNamespace(stdout=io.StringIO(self.transcript()), wait=lambda: 1)
        result = self.operate()
        self.assertEqual(result['status'], 'held')
        self.assertTrue(result['launch_dispatch_consumed'])
        self.assertTrue(result['requires_root_reconciliation'])
        self.assertEqual((self.root/'synthetic-01/stdout.txt').read_text(), self.transcript())
        self.assertTrue(self.saved('after.json'))

    def test_adapter_exception_or_interrupt_is_unknown_and_still_observes_after(self):
        for index, error in enumerate((OSError('synthetic transport failure'), KeyboardInterrupt())):
            self.args.evidence_dir = self.root/f'outer-{index}'
            result = self.operate(SimpleNamespace(run_slot=Mock(side_effect=error)))
            self.assertEqual(result['status'], 'held')
            self.assertIsNone(result['launch_dispatch_consumed'])
            self.assertTrue(result['requires_root_reconciliation'])
            self.assertTrue(self.saved('after.json'))

    def test_unread_stream_keeps_unknown_terminal_and_partial_transcript(self):
        def stream():
            yield from self.transcript().splitlines(keepends=True)
            raise OSError('SYNTHETIC read failed')
        self.process.side_effect = None
        self.process.return_value = SimpleNamespace(stdout=stream(), poll=lambda: None, wait=Mock())
        result = self.operate()
        self.assertEqual(result['status'], 'held')
        self.assertTrue(result['requires_root_reconciliation'])
        self.assertTrue(result['launch_dispatch_consumed'])
        self.assertTrue(self.saved('after.json'))
        self.assertEqual(self.saved('adapter-receipt.json')['terminal_status'], 'unknown')
        self.process.return_value.wait.assert_not_called()

    def test_observation_failure_retains_remaining_observations_and_after(self):
        self.q.snapshot.side_effect = OSError('synthetic snapshot unavailable')
        result = self.operate()
        self.assertEqual(result['status'], 'held')
        for name in ('before.json', 'after.json'):
            observation = self.saved(name)
            self.assertTrue(observation['errors'])
            self.assertFalse(observation['physical']['ime_shown'])
            self.assertEqual(observation['installed_observer']['sha256'], rw.OBSERVER_SHA)
        self.process.assert_not_called()

    def test_wrong_installed_hashes_hold_without_probe(self):
        for index, target in enumerate(('app', 'observer')):
            self.args.evidence_dir = self.root/f'outer-{index}'
            if target == 'app':
                self.snap['qa']['apk_sha256'] = 'f'*64
            else:
                self.snap['qa']['apk_sha256'] = rw.APP_IDENTITIES['candidate'][0]
                self.q.digest_file.return_value['sha256'] = 'f'*64
            result = self.operate()
            self.assertEqual(result['status'], 'held')
            self.assertTrue(self.saved('before.json')['errors'])
        self.helper.assert_not_called()
        self.process.assert_not_called()

    def test_replay_preserves_existing_evidence_and_never_launches_twice(self):
        self.operate()
        raw = (self.root/'synthetic-01/stdout.txt').read_bytes()
        with self.assertRaises(FileExistsError):
            self.operate()
        self.args.evidence_dir = self.root/'outer-second'
        result = self.operate()
        self.assertEqual(result['status'], 'held')
        self.assertEqual(raw, (self.root/'synthetic-01/stdout.txt').read_bytes())
        self.assertEqual(self.helper.call_count, 2)  # One probe and one launch total.
        self.assertTrue(self.saved('after.json'))

    def test_evidence_path_cannot_overlap_attempt_tree(self):
        attempt = self.root/self.run['planned_attempt_id']
        for evidence in (attempt, attempt/'nested', self.root):
            self.args.evidence_dir = evidence
            with self.subTest(evidence=evidence), self.assertRaisesRegex(rw.Hold, 'evidence_must_be_separate'):
                self.operate()
        self.process.assert_not_called()

    def test_write_failure_still_observes_after_and_reports_incomplete_evidence(self):
        real_open = open
        def failing(path, *args, **kwargs):
            if Path(path) == self.args.evidence_dir/'before.json':
                raise OSError('synthetic no space')
            return real_open(path, *args, **kwargs)
        with patch('builtins.open', side_effect=failing):
            result = self.operate()
        self.assertFalse(result['evidence_complete'])
        self.assertEqual(result['status'], 'held')
        self.assertTrue(self.saved('after.json'))
        self.process.assert_not_called()

    def test_admission_expiry_during_workload_does_not_impose_runtime_limit(self):
        original = self.helper_call
        def helper(argv, **kwargs):
            result = original(argv, **kwargs)
            if argv[3] == 'launch':
                self.admission['expires_wall_ms'] = 0
            return result
        self.helper.side_effect = helper
        self.assertEqual(self.operate()['status'], 'orchestration_complete')

    def check_dispatch_expiry(self, stage, *, wall=True, monotonic=True):
        clock = [time.time_ns(), time.monotonic_ns()]
        def delay():
            if wall:
                clock[0] += 61_000_000_000
            if monotonic:
                clock[1] += 61_000_000_000
        original_helper = self.helper_call
        def helper(argv, **kwargs):
            result = original_helper(argv, **kwargs)
            if stage == 'probe' and argv[3] == 'probe':
                delay()
            return result
        original_open = Path.open
        stdout = self.root/self.run['planned_attempt_id']/'stdout.txt'
        def opened(path, *args, **kwargs):
            stream = original_open(path, *args, **kwargs)
            if stage == 'stdout_setup' and path == stdout and args == ('x',):
                delay()
            return stream
        self.helper.side_effect = helper
        with patch.object(rw.time, 'time_ns', side_effect=lambda: clock[0]), \
                patch.object(rw.time, 'monotonic_ns', side_effect=lambda: clock[1]), \
                patch.object(Path, 'open', opened):
            result = self.operate()
        self.assertEqual(result['status'], 'held')
        self.assertEqual(self.events, ['observe', 'observe', 'probe', 'observe'])
        self.process.assert_not_called()
        self.assertEqual(self.helper.call_count, 1)
        receipt = self.saved('adapter-receipt.json')
        self.assertEqual(receipt['terminal_status'], 'not_started')
        self.assertFalse(receipt['launch_dispatch_consumed'])
        self.assertFalse(receipt['requires_root_reconciliation'])
        self.assertIn('Hold: ' + ('admission_expired' if wall else 'observation_stale'), receipt['errors'])
        self.assertEqual(receipt['raw_bytes'], 0)
        self.assertEqual(receipt['raw_sha256'], digest(b''))
        self.assertEqual(stdout.read_bytes(), b'')
        self.assertTrue((stdout.parent/'probe.json').is_file())
        self.assertFalse((stdout.parent/'launch.json').exists())
        self.assertTrue(self.saved('before.json'))
        self.assertTrue(self.saved('guard.json'))
        self.assertTrue(self.saved('after.json'))
        self.assertTrue(result['evidence_complete'])

    def test_slow_probe_expiry_holds_before_instrumentation_and_retains_evidence(self):
        self.check_dispatch_expiry('probe')

    def test_slow_probe_wall_expiry_holds_independently(self):
        self.check_dispatch_expiry('probe', monotonic=False)

    def test_slow_probe_monotonic_age_holds_independently(self):
        self.check_dispatch_expiry('probe', wall=False)

    def test_stdout_setup_expiry_is_checked_after_open(self):
        self.check_dispatch_expiry('stdout_setup')

    def test_task_inventory_uses_exact_package_or_current_uid(self):
        self.assertEqual(rw.task_ids(TASKS, 10842), [])
        for block in (f'  * Task{{b #88 A=10842:{rw.PACKAGE}}}\n',
                      f'  * Task{{b #88}}\n    effectiveUid=10842\n',
                      f'  * Task{{b #88}}\n    ActivityRecord{{a u0 {rw.PACKAGE}/.Home t88}}\n'):
            self.assertEqual(rw.task_ids(TASKS+block, 10842), [88])
        self.assertEqual(rw.task_ids(TASKS+f'  * Task{{b #88 A=10710:{rw.PACKAGE}.test}}\n', 10842), [])
        with self.assertRaisesRegex(rw.Hold, 'tasks_unrecognized'):
            rw.task_ids('unexpected dump', 10842)

    def test_physical_parsers_fail_closed_and_keep_historical_recording_events_separate(self):
        display = self.command('/system/bin/dumpsys', 'window', 'displays')
        parsed = rw.physical_state(AUDIO, 'mInputShown=false', display)
        self.assertFalse(parsed['recording'])
        self.assertEqual(parsed['foreground_component'], FOCUS)
        self.assertTrue(rw.physical_state(AUDIO.replace('\n\n', '\nactive recorder\n'), 'mInputShown=false', display)['recording'])
        for audio, ime, window in (('unknown', 'mInputShown=false', display),
                                   (AUDIO, 'mInputShown=false mInputShown=true', display),
                                   (AUDIO, 'unknown', display),
                                   (AUDIO, 'mInputShown=false', display+'mDisplayId=1\n'),
                                   (AUDIO, 'mInputShown=false', display.replace('Window{a u0 '+FOCUS+'}', 'null'))):
            with self.assertRaises(rw.Hold):
                rw.physical_state(audio, ime, window)

    def test_cli_summary_redacts_arbitrary_exception_details(self):
        with patch.object(rw, 'load', side_effect=OSError('SYNTHETIC PRIVATE DETAIL')), patch('sys.stdout', new_callable=io.StringIO) as output:
            code = rw.main(['preflight', '--interface', str(self.args.interface), '--interface-sha256', 'a'*64,
                            '--adapter', str(self.args.adapter), '--adapter-sha256', 'b'*64,
                            '--admission', str(self.args.admission), '--admission-sha256', 'c'*64,
                            '--plan', str(self.args.plan), '--plan-sha256', 'd'*64,
                            '--qa-recovery', str(Q_SOURCE), '--observer', str(self.args.observer)])
        self.assertEqual(code, 1)
        self.assertNotIn('PRIVATE DETAIL', output.getvalue())
        self.assertFalse(json.loads(output.getvalue())['physical_performance_acceptance'])


if __name__ == '__main__':
    unittest.main()
