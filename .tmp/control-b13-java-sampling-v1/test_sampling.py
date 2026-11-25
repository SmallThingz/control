"""Focused host controls. All transport is fake; any real socket is forbidden."""
import importlib.util
import json
import os
from pathlib import Path
import socket
import struct
import tempfile
import types
import unittest
from unittest.mock import patch

HERE = Path(__file__).parent
spec = importlib.util.spec_from_file_location('sampling', HERE / 'sampling.py')
s = importlib.util.module_from_spec(spec)
spec.loader.exec_module(s)
ENGINE = Path('/workspace/control/.tmp/control-usb-e4/usb_stage_install.py')
e = s.module(ENGINE, s.PINS['engine'])
HEADER = b'SLOW' + struct.pack('<HHQH', 0xf3, 32, 123456789, 10)
IDLE = b'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)\n  Other state\n  mForceBackgroundCheck=false\n'


def active(binding, *, pid=None, path=None, settings=None):
    return (IDLE.decode().split('  mForceBackgroundCheck')[0] +
            f'  mProfileApp={s.QA} mProfileProc=ProcessRecord{{abc {pid or binding["process"]["pid"]}:{s.QA}/u0a1519}}\n' +
            f'  mProfileFile={path or binding["remote_dir"] + "/methods.trace"} mProfileFd=null\n' +
            (settings or '  mSamplingInterval=1000 mAutoStopProfiler=false mStreamingOutput=true mClockType=16 mProfilerOutputVersion=1') + '\n' +
            '  mProfileType=0\n  mForceBackgroundCheck=false\n').encode()


def proc_stat(pid, birth):
    # A ')' in comm must not shift Linux field22.
    fields = ['S'] + ['0'] * 18 + [str(birth)] + ['0'] * 10
    return (str(pid) + ' (name) with spaces) ' + ' '.join(fields) + '\n').encode()


class Backend:
    def __init__(self, binding):
        self.b = binding
        self.calls = []
        self.ams = IDLE
        self.start_error = self.stop_error = False
        self.partial = None
        self.birth = binding['process']['start_ticks']
        self.file_data = HEADER
        self.directory = b'directory:2000:700:111\n'
        self.file_inode = 222

    def shell(self, argv, *, sinks):
        self.calls.append(list(argv))
        out, err = sinks
        if self.partial and argv == self.partial:
            out(b'partial bytes\n')
            err(b'transport interrupted\n')
            raise OSError('transport reset')
        if argv == s.AMS:
            raw = self.ams
        elif argv[:2] == ['/system/bin/pidof', s.QA]:
            raw = f'{self.b["process"]["pid"]}\n'.encode()
        elif argv[0] == '/system/bin/cat' and argv[-1].endswith('/stat'):
            raw = proc_stat(self.b['process']['pid'], self.birth)
        elif argv[0] == '/system/bin/cat' and argv[-1].endswith('/status'):
            raw = b'Name:\ttrol.uiqa.cloud\nUid:\t11519\t11519\t11519\t11519\n'
        elif argv[0] == '/system/bin/cat' and argv[-1].endswith('/cmdline'):
            raw = s.QA.encode() + b'\0'
        elif argv[:3] == ['/system/bin/am', 'profile', 'start']:
            self.ams = active(self.b)
            if self.start_error:
                out(b'partial start acknowledgment')
                raise OSError('unknown start')
            raw = b''
        elif argv[:3] == ['/system/bin/am', 'profile', 'stop']:
            self.ams = IDLE
            if self.stop_error:
                raise OSError('unknown stop')
            raw = b''
        elif argv[0] == '/system/bin/stat':
            raw = self.directory if argv[-1] == self.b['remote_dir'] else f'regular file:2000:644:1:{self.file_inode}:{len(self.file_data)}\n'.encode()
        elif argv[0] == '/system/bin/head':
            raw = self.file_data[:18]
        elif argv[0] == '/system/bin/sha256sum':
            raw = (s.digest(self.file_data) + '  ' + argv[-1] + '\n').encode()
        elif argv[0] == '/system/bin/cat' and argv[-1].endswith('/methods.trace'):
            raw = self.file_data
        elif argv[0] in ('/system/bin/mkdir', '/system/bin/test'):
            raw = b''
        else:
            raise AssertionError('unexpected command ' + repr(argv))
        out(raw)
        return dict(exit_code=0, stdout=b'', stderr=b'')


class Controls(unittest.TestCase):
    def setUp(self):
        self.socket_guard = patch.object(socket, 'socket', side_effect=AssertionError('network forbidden'))
        self.socket_guard.start()
        self.old_umask = os.umask(0o077)
        self.root = Path(tempfile.mkdtemp(dir=os.environ['TEST_OUTPUT_ROOT']))
        self.b = dict(remote_dir='/data/local/tmp/control-b13-java-' + 'a' * 32,
                      process=dict(pid=43210, uid=11519, start_ticks=900001, cmdline_sha256=s.digest(s.QA.encode() + b'\0')))
        e.save(self.root, 'binding.json', self.b)
        self.a = Backend(self.b)

    def tearDown(self):
        os.umask(self.old_umask)
        self.socket_guard.stop()

    def c(self, name):
        return s.Capture(self.b, self.root, name, e, self.a, lambda: {'owned': 'test_fixture'})

    def test_complete_absence_and_exact_unfiltered_command(self):
        self.assertIsNone(s.profiler(IDLE))
        self.c('read').ams('dump')
        self.assertEqual(self.a.calls, [['/system/bin/dumpsys', 'activity', 'processes']])

    def test_truncated_denied_or_duplicate_dump_rejected(self):
        for raw in (IDLE[:-35], IDLE.replace(b'mForceBackgroundCheck=false', b'Error: denied'),
                    IDLE + IDLE, b'Permission Denial: dump\n', IDLE.replace(b'  Other state', b'  Active instrumentation:')):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                s.profiler(raw)

    def test_foreign_or_malformed_profile_never_absent(self):
        for raw in (active(self.b, settings='  mSamplingInterval=7'),
                    active(self.b).replace(b'mProfileProc=ProcessRecord', b'mProfileProc=UNKNOWN'),
                    active(self.b).replace(b'  mProfileType=0\n', b'')):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                s.profiler(raw)

    def test_profiler_pid_path_and_process_are_exact(self):
        s.owned_profiler(s.profiler(active(self.b)), self.b)
        for raw in (active(self.b, pid=43211), active(self.b, path='/data/local/tmp/other.trace'), active(self.b).replace(s.QA.encode(), b'foreign.app')):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                s.owned_profiler(s.profiler(raw), self.b)

    def test_process_all_uids_cmdline_and_birth(self):
        p = self.b['process'];stat = proc_stat(p['pid'], p['start_ticks'])
        status = b'Uid:\t11519\t11519\t11519\t11519\n';cmd = s.QA.encode() + b'\0'
        s.process_identity(stat, status, cmd, p)
        for args in ((proc_stat(p['pid'], 1), status, cmd), (stat, status.replace(b'11519', b'2000', 1), cmd), (stat, status, cmd[:-1]), (stat, status, b'foreign\0')):
            with self.subTest(args=args), self.assertRaises(ValueError):
                s.process_identity(*args, p)

    def test_start_holds_foreign_before_mutation(self):
        self.a.ams = active(self.b, path='/foreign.trace')
        with self.assertRaises(ValueError): self.c('start').start()
        self.assertFalse(any(a[0] in ('/system/bin/am', '/system/bin/mkdir') for a in self.a.calls))

    def test_start_rechecks_after_directory_creation(self):
        original = self.a.shell
        def changed(argv, **kw):
            r = original(argv, **kw)
            if argv[0] == '/system/bin/mkdir': self.a.ams = active(self.b, path='/foreign.trace')
            return r
        self.a.shell = changed
        with self.assertRaises(ValueError): self.c('start').start()
        self.assertFalse(any(a[:3] == ['/system/bin/am','profile','start'] for a in self.a.calls))

    def test_start_exact_flags_and_no_runtime_ack_from_exit(self):
        self.c('start').start()
        cmd = [a for a in self.a.calls if a[:3] == ['/system/bin/am','profile','start']]
        self.assertEqual(cmd, [['/system/bin/am','profile','start','--user','0','--sampling','1000','--streaming','--clock-type','wall','--profiler-output-version','1','43210',self.b['remote_dir']+'/methods.trace']])
        self.assertFalse(json.loads((self.root/'start/result.json').read_text())['runtime_acknowledged'])

    def test_uncertain_start_preserves_partial_and_can_stop_only_observed_owner(self):
        self.a.start_error = True
        with self.assertRaises(OSError): self.c('start').start()
        r = json.loads((self.root/'start/start.result.json').read_text())
        self.assertFalse(r['terminal']);self.assertEqual(r['stdout']['bytes'],28)
        self.c('status').status();self.c('stop').stop()
        self.assertEqual([a for a in self.a.calls if a[:3] == ['/system/bin/am','profile','stop']], [['/system/bin/am','profile','stop','--user','0','43210']])

    def test_unknown_start_never_replayed(self):
        self.a.start_error = True
        with self.assertRaises(OSError): self.c('start').start()
        self.a.ams = IDLE
        with self.assertRaises(FileExistsError): self.c('start2').start()
        self.assertEqual(sum(a[:3] == ['/system/bin/am','profile','start'] for a in self.a.calls),1)

    def test_stop_never_foreign_or_reused_pid(self):
        self.c('start').start()
        self.a.ams = active(self.b, path='/foreign.trace')
        with self.assertRaises(ValueError): self.c('stop1').stop()
        self.a.ams = active(self.b);self.a.birth += 1
        with self.assertRaises(ValueError): self.c('stop2').stop()
        self.assertFalse(any(a[:3] == ['/system/bin/am','profile','stop'] for a in self.a.calls))

    def test_missing_header_does_not_block_owned_cleanup(self):
        self.c('start').start();self.a.file_data = b''
        with self.assertRaises(ValueError): self.c('status').status()
        self.c('stop').stop()

    def test_uncertain_stop_retained_then_read_only_export(self):
        self.c('start').start();self.a.stop_error = True
        with self.assertRaises(OSError): self.c('stop').stop()
        self.c('export').export()
        result = json.loads((self.root/'export/result.json').read_text())
        self.assertTrue(result['stop_effect_observed']);self.assertFalse(result['completion'])
        self.assertFalse(json.loads((self.root/'stop/stop.result.json').read_text())['terminal'])
        with self.assertRaises(ValueError): self.c('stop2').stop()
        self.assertEqual(sum(a[:3] == ['/system/bin/am','profile','stop'] for a in self.a.calls),1)

    def test_export_refuses_active_foreign_or_replaced_directory(self):
        self.c('start').start();self.c('stop').stop()
        self.a.ams = active(self.b, path='/foreign.trace')
        with self.assertRaises(ValueError): self.c('export1').export()
        self.a.ams = IDLE;self.a.directory=b'directory:2000:700:999\n'
        with self.assertRaises(ValueError): self.c('export2').export()

    def test_export_preserves_partial_transport_failure(self):
        self.c('start').start();self.c('stop').stop()
        self.a.partial=['/system/bin/cat',self.b['remote_dir']+'/methods.trace']
        with self.assertRaises(OSError): self.c('export').export()
        self.assertEqual((self.root/'export/trace.stdout').read_bytes(),b'partial bytes\n')
        self.assertFalse(json.loads((self.root/'export/trace.result.json').read_text())['drained'])

    def test_header_is_not_completion_and_rejects_wrong_formats(self):
        self.assertFalse(s.art_header(HEADER)['full_completion'])
        for raw in (b'',HEADER[:16],b'JUNK'+HEADER[4:],HEADER[:4]+struct.pack('<H',0xf4)+HEADER[6:],HEADER[:-2]+struct.pack('<H',14)):
            with self.subTest(raw=raw),self.assertRaises(ValueError):s.art_header(raw)

    def test_all_outputs_private_with_starting_022(self):
        os.umask(0o022)
        device = {'transport':{'serial':'test','usb':'test','transport_id':1}}
        b = dict(self.b, state_dir=str(self.root), modules={k:k for k in s.PINS},
                 device=device, context_dir=str(self.root), context_sha256={})
        # New isolated attempt; fixture artifact loading only is substituted.
        state = self.root/'cli';b['state_dir']=str(state)
        binding = self.root/'cli-binding.json';binding.write_text(json.dumps(b))
        reader = types.SimpleNamespace(Adb=lambda:types.SimpleNamespace(admit=lambda:None),Reader=lambda x:x)
        helper = types.SimpleNamespace(pinned_context=lambda *a:{'before':{'public':{'device':device}}},owned_guard=lambda *a:{'owned':'fixture'})
        modules = {'engine':e,'reader':reader,'driver':object(),'helper':helper}
        self.a.b = b;self.a.selected=device['transport']
        with patch.object(s,'prepare'),patch.object(s,'module',side_effect=lambda k,h:modules[k]),patch.object(e,'Adb',return_value=self.a),patch.object(e,'identity',return_value=device):
            s.main(['start','--binding',str(binding),'--reviewed-source-sha256',s.digest((HERE/'sampling.py').read_bytes()),'--receipt','start'])
        self.assertEqual(state.stat().st_mode & 0o777,0o700)
        self.assertTrue(all((p.stat().st_mode & 0o777)==0o600 for p in state.rglob('*') if p.is_file()))

    def test_validate_uses_full_parser_completion_not_header_only(self):
        self.c('start').start();self.c('stop').stop();self.c('export').export()
        binding = dict(self.b, processor='/fixture/pinned-v49')
        out = self.root/'validate';out.mkdir(mode=0o700)
        def parsed(argv,stdout,stderr):
            self.assertEqual(argv[0],binding['processor'])
            body=json.dumps({'slices':3,'errors':[]}).encode().hex()
            stdout.write(('payload\n'+body+'\n').encode())
            return types.SimpleNamespace(returncode=0)
        with patch.object(s,'pinned'),patch.object(s.subprocess,'run',side_effect=parsed):
            s.validate_trace(e,binding,self.root,self.root/'export/result.json',out)
        result=json.loads((out/'result.json').read_text())
        self.assertTrue(result['complete_art_stream']);self.assertFalse(result['performance_acceptance'])

    def test_incomplete_parser_is_retained_failure(self):
        self.c('start').start();self.c('stop').stop();self.c('export').export()
        out=self.root/'validate';out.mkdir(mode=0o700)
        def failed(argv,stdout,stderr):
            stderr.write(b'ART Method trace: trace is incomplete\n')
            return types.SimpleNamespace(returncode=1)
        with patch.object(s,'pinned'),patch.object(s.subprocess,'run',side_effect=failed),self.assertRaisesRegex(ValueError,'art_parser_failed_or_incomplete'):
            s.validate_trace(e,dict(self.b,processor='/fixture/pinned-v49'),self.root,self.root/'export/result.json',out)
        self.assertFalse((out/'result.json').exists())
        self.assertEqual(json.loads((out/'parser.result.json').read_text())['exit_code'],1)

    def test_pending_binding_and_missing_review_hold_without_network(self):
        with self.assertRaisesRegex(ValueError,'fresh_binding_pending'):
            s.prepare(dict(schema='control-b13-java-sampling-v1',process=None))
        with self.assertRaisesRegex(ValueError,'source_review_required'):
            s.main(['start','--binding',str(self.root/'absent.json'),'--reviewed-source-sha256','0'*64,'--receipt','start'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
