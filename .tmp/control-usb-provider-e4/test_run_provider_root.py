"""Host-only mocks: no credentials, ADB, device, server or Android backend execution."""
import argparse
import ast
import contextlib
import copy
import importlib.util
import io
import json
import os
from pathlib import Path
import shlex
import stat
import tempfile
import types
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
ROOT = Path('/workspace/control')
spec = importlib.util.spec_from_file_location('provider_root_tested', HERE / 'run_provider_root.py')
d = importlib.util.module_from_spec(spec)
spec.loader.exec_module(d)
ENGINE_PATH = ROOT / '.tmp/control-usb-e4/usb_stage_install.py'
e0 = d.module(ENGINE_PATH)


class ProviderRootTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.root = Path(tempfile.mkdtemp(prefix='test-state-', dir=HERE))

    def setUp(self):
        self.base = Path(tempfile.mkdtemp(prefix=self._testMethodName + '-', dir=self.root))
        self.p = json.loads((HERE / 'root-backend.pending.json').read_bytes())
        self.p.update(qa_first_install_time='2026-11-24 20:30:00', fixture_uid=11521,
            fixture_first_install_time='2026-11-24 22:30:00', transport_id=7,
            boot_id='11111111-2222-3333-4444-555555555555', after_performance=True,
            python_path='/data/user/0/com.termux/files/usr/bin/python3.13', python_sha256='1' * 64,
            script_dir=d.DEVICE_BASE + '/code', state_dir=d.DEVICE_BASE + '/state')
        self.p.update({k:'2' * 64 for k in d.RECEIPTS})
        self.device = dict(transport=dict(serial=d.SERIAL,usb='3-2',transport_id=7),
            boot_id=self.p['boot_id'],serial=d.SERIAL,shell_uid='2000',user='0',sdk='36')
        self.reply = dict(passed=True,phase='baseline',status='complete',scenario='positive',variant='long',
            qa_uid=11519,fixture_uid=11521,submission_replay_allowed=False,phone_ui_automated=False,
            flow_complete=False)
        self.stdout = None
        self.stderr = b''
        self.code = 0
        self.unknown = False
        self.calls = []
        self.metadata = []
        self.corrupt = None
        outer = self
        class Adb:
            def shell(self, argv, *, sinks):
                outer.calls.append(argv)
                sinks[0](outer.stdout if outer.stdout is not None else (json.dumps(outer.reply)+'\n').encode())
                sinks[1](outer.stderr)
                if outer.unknown:
                    raise OSError('synthetic disconnected stream; not a real device response')
                return dict(exit_code=outer.code,stdout=b'',stderr=b'')
        self.e = types.SimpleNamespace(**vars(e0))
        self.e.Adb = Adb
        self.e.identity = lambda b:copy.deepcopy(self.device)
        self.e.checked = lambda b,argv:self.checked(argv)
        self.network_guard = patch('socket.socket', side_effect=AssertionError('network forbidden in mocked tests'))
        self.network_guard.start()
        self.addCleanup(self.network_guard.stop)

    def checked(self, argv):
        self.assertEqual(argv[:2],[d.SU,'-c'])
        a=shlex.split(argv[2]); self.metadata.append(a)
        if a == ['/system/bin/id','-u']:
            return '2000\n' if self.corrupt == 'root' else '0\n'
        if a[:4] == ['/system/bin/cmd','package','list','packages']:
            pkg=a[-1]; uid=11519 if pkg==d.QA else 11521
            if self.corrupt == 'uid' and pkg==d.QA: uid+=1
            return f'package:{pkg} uid:{uid}\n'
        if a[:2] == ['/system/bin/dumpsys','package']:
            when=self.p['qa_first_install_time' if a[2]==d.QA else 'fixture_first_install_time']
            return '  firstInstallTime='+('2026-11-23 20:30:00' if self.corrupt=='install' else when)+'\n'
        if a[0] == '/system/bin/sha256sum':
            sha=d.SCRIPTS.get(Path(a[1]).name,self.p['python_sha256'])
            if self.corrupt=='script' and a[1].endswith('/feature_flow.py'):sha='0'*64
            if self.corrupt=='python' and a[1]==self.p['python_path']:sha='0'*64
            return sha+'  '+a[1]+'\n'
        if a[:3] == [self.p['python_path'],'-B','-c']:
            return 'wrong\n' if self.corrupt=='imports' else 'control-provider-root-python-v1\n'
        self.fail('unexpected metadata command: '+repr(a))

    def args(self, phase='baseline', scenario='positive'):
        path=self.base/'profile.json'
        with open(path,'w',opener=lambda p,f:os.open(p,f,0o600)) as out:json.dump(self.p,out)
        return argparse.Namespace(engine=ENGINE_PATH,profile=path,profile_sha256=d.digest(path.read_bytes()),
            driver_sha256=d.digest((HERE/'run_provider_root.py').read_bytes()),attempt_dir=self.base/'attempt',
            phase=phase,scenario=scenario)

    def execute(self, args=None, main=False):
        args=args or self.args()
        with patch.object(d,'module',return_value=self.e),contextlib.redirect_stdout(io.StringIO()):
            if main:
                argv=['driver']
                for key,value in vars(args).items():argv.extend(['--'+key.replace('_','-'),str(value)])
                with patch('sys.argv',argv):rc=d.main()
            else:rc=d.run(args)
        return rc,json.loads((args.attempt_dir/'result.json').read_bytes())

    def test_pending_profile_rejects_before_transport(self):
        self.p=json.loads((HERE/'root-backend.pending.json').read_bytes())
        with patch.object(d,'module') as load,self.assertRaisesRegex(d.Hold,'performance_not_released'):
            d.run(self.args())
        load.assert_not_called();self.assertEqual(self.calls,[])

    def test_original_phases_and_all_source_pins_unchanged(self):
        path=ROOT/'scripts/qa/mcp-provider-fixture/feature_flow.py'
        tree=ast.parse(path.read_bytes())
        values={n.targets[0].id:n.value for n in tree.body if isinstance(n,ast.Assign) and isinstance(n.targets[0],ast.Name)}
        self.assertEqual(d.POSITIVE,ast.literal_eval(values['PHASES']))
        self.assertEqual(d.NEGATIVE,ast.literal_eval(values['NEGATIVE_PHASES']))
        self.assertEqual(set(d.SCENARIOS),set(ast.literal_eval(values['SCENARIOS'])))
        for name,sha in d.SCRIPTS.items():
            p=path if name=='feature_flow.py' else ROOT/'scripts'/name
            self.assertEqual(d.digest(p.read_bytes()),sha)

    def test_exact_root_argv_and_separate_journals(self):
        states=[]
        for scenario in d.SCENARIOS:
            a=d.invocation(d.profile(json.dumps(self.p)),scenario,'request-enable')
            self.assertEqual(a[:2],[d.SU,'-c'])
            raw=shlex.split(a[2]);self.assertEqual(raw[:4],[self.p['python_path'],'-B',self.p['script_dir']+'/feature_flow.py','request-enable'])
            self.assertEqual(raw[raw.index('--expected-qa-sha256')+1],d.APP)
            self.assertEqual(raw[raw.index('--expected-script-sha256')+1],d.FLOW)
            states.append(raw[raw.index('--state')+1])
        self.assertEqual(len(set(states)),3)

    def test_negative_call_phase_rejected_before_transport(self):
        with patch.object(d,'module') as load,self.assertRaisesRegex(d.Hold,'phase_scenario'):
            d.run(self.args('call-status','control-decline'))
        load.assert_not_called()

    def test_bad_root_is_not_dispatched(self):
        self.corrupt='root';rc,r=self.execute();self.assertEqual(rc,1);self.assertEqual(r['outcome'],'not_dispatched');self.assertFalse(self.calls)

    def test_changed_uid_is_not_dispatched(self):
        self.corrupt='uid';rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(self.calls)

    def test_changed_first_install_is_not_dispatched(self):
        self.corrupt='install';rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(self.calls)

    def test_changed_transport_is_not_dispatched(self):
        self.device['transport']['transport_id']=8;rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(self.calls)

    def test_changed_boot_is_not_dispatched(self):
        self.device['boot_id']='22222222-2222-3333-4444-555555555555';rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(self.calls)

    def test_changed_script_hash_is_not_dispatched(self):
        self.corrupt='script';rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(self.calls)

    def test_changed_python_hash_is_not_dispatched(self):
        self.corrupt='python';rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(self.calls)

    def test_missing_python_imports_is_not_dispatched(self):
        self.corrupt='imports';rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(self.calls)

    def test_cli_starting_umask022_creates_private_outputs(self):
        old=os.umask(0o022)
        try:rc,r=self.execute(main=True)
        finally:os.umask(old)
        self.assertEqual(rc,0);self.assertTrue(r['phase_passed']);self.assertEqual(len(self.calls),1)
        attempt=self.base/'attempt'
        self.assertEqual(stat.S_IMODE(attempt.stat().st_mode),0o700)
        for p in attempt.iterdir():self.assertEqual(stat.S_IMODE(p.stat().st_mode),0o600)

    def test_pending_is_not_pass_and_never_polled(self):
        self.reply.update(passed=False,status='pending_repeat_same_phase')
        rc,r=self.execute();self.assertEqual(rc,0);self.assertFalse(r['phase_passed']);self.assertEqual(len(self.calls),1)

    def test_unknown_dispatch_retains_partial_raw_and_never_retries(self):
        self.stdout=b'partial preserved';self.unknown=True
        rc,r=self.execute();self.assertEqual(rc,1);self.assertEqual(r['outcome'],'unknown');self.assertEqual(len(self.calls),1)
        self.assertEqual((self.base/'attempt/backend.stdout').read_bytes(),self.stdout)
        self.assertTrue((self.base/'attempt/dispatch.unknown.json').is_file())

    def test_backend_failure_remains_failed_and_preserved(self):
        self.reply=dict(passed=False,phase='baseline',error='qa_endpoint_not_owned_loopback',submission_replay_allowed=False);self.code=1
        rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(r['phase_passed'])
        self.assertIn(b'qa_endpoint_not_owned_loopback',(self.base/'attempt/backend.stdout').read_bytes())

    def test_stderr_even_with_exit_zero_is_failure_and_preserved(self):
        self.stderr=b'synthetic stderr\n';rc,r=self.execute();self.assertEqual(rc,1)
        self.assertEqual((self.base/'attempt/backend.stderr').read_bytes(),self.stderr)

    def test_wrong_backend_identity_cannot_pass(self):
        self.reply['qa_uid']=11520;rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(r['phase_passed'])

    def test_malformed_result_cannot_pass(self):
        self.stdout=b'{not json';rc,r=self.execute();self.assertEqual(rc,1);self.assertFalse(r['phase_passed'])

    def test_truthy_nonobject_retains_failure_receipt(self):
        self.stdout=b'[1]';rc,r=self.execute();self.assertEqual(rc,1)
        self.assertEqual(r['outcome'],'known_shell_exit')
        self.assertEqual(r['backend_exit_code'],0)
        self.assertEqual(r['error'],'backend_result_shape')
        self.assertIsNone(r['backend_status']);self.assertFalse(r['phase_passed'])
        self.assertEqual((self.base/'attempt/backend.stdout').read_bytes(),b'[1]')

    def test_existing_attempt_is_never_overwritten(self):
        args=self.args();self.execute(args)
        before=(args.attempt_dir/'result.json').read_bytes()
        with self.assertRaises(FileExistsError):self.execute(args)
        self.assertEqual((args.attempt_dir/'result.json').read_bytes(),before);self.assertEqual(len(self.calls),1)


if __name__=='__main__':
    unittest.main(verbosity=2)
