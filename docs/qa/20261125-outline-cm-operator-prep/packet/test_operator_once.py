"""Focused host controls: fake Popen, real local pipes, no device/network/child commands."""
import copy
import io
import json
import os
from pathlib import Path
import socket
import sys
import types
import unittest
from unittest.mock import Mock, patch

HERE=Path(__file__).resolve().parent
OUT=Path(os.environ['CONTROL_OPERATOR_TEST_OUT'])
def module(name, filename):
    m=types.ModuleType(name);m.__file__=str(HERE/filename)
    exec(compile((HERE/filename).read_bytes(),m.__file__,'exec'),m.__dict__)
    return m
sys.modules['five_method_result']=module('five_method_result','five_method_result.py')
p=module('outline_phase_evaluator','outline_phase_evaluator.py')
m=module('outline_operator','run_outline_once.py')

class FakeProcess:
    pid=4242
    def __init__(self,stdout=b'partial stdout\n',stderr=b'partial stderr\n',wait_error=False):
        self.wait_calls=0;self.wait_error=wait_error
        for kind,data in [('stdout',stdout),('stderr',stderr)]:
            r,w=os.pipe();os.write(w,data);os.close(w)
            setattr(self,kind,os.fdopen(r,'rb',buffering=0))
    def wait(self):
        self.wait_calls+=1
        if self.wait_error:raise OSError('retained_wait_unknown')
        return 0

def binding():
    return dict(test_revision=p.SOURCE,production_revision=p.PRODUCTION,fixture_sha256='a'*64,
                helper_sha256='b'*64,fixture_uid=10743,nonce='c'*32,reference_sha256='d'*64,left=64,top=350)

def inventory():
    return dict(tasks={'9000':dict(token='tasknew',user=0,affinity=[str(m.TEST_UID)+':'+m.PACKAGE],
                                 display=0,mode='freeform',visible=False,requested=False)},
                activities={'actnew':dict(component=m.COMPONENT,task='9000',token='actnew',root=True,
                                         root_caller=True,flags=True,index=0,user=0,resumed=False,
                                         requested=False,freeform=True,bounds=[64,350,1624,1570])})

class Controls(unittest.TestCase):
    def setUp(self):
        self.out=OUT/self._testMethodName;self.out.mkdir(mode=0o700)
        self.no_socket=patch.object(socket,'socket',side_effect=AssertionError('network forbidden'));self.no_socket.start()
        self.no_process=patch.object(m.subprocess,'Popen',side_effect=AssertionError('unmocked process forbidden'));self.no_process.start()
        self.quiet=patch.object(m,'emit');self.quiet.start()
    def tearDown(self):
        self.quiet.stop();self.no_process.stop();self.no_socket.stop()
    def rt(self):
        r=object.__new__(m.Runtime);r.out=self.out;r.profile={'source_commit':p.SOURCE,'production_revision':p.PRODUCTION,'helper_sha256':'b'*64}
        r.binding=binding();r.p=p;r.jar=self.out/'unused.jar';r.helpers={};r.fit=None;r.failure=None
        r.launch_state='terminal_known';r.admit_dispatched=False;r.command_number=0
        r.dispatch={'projection':{'tasks':{'1':{}},'activities':{'old':{}}},'input_rows':[]}
        a={'outline_admission_path':'/data/user/0/'+m.PACKAGE+'/files/outline-floating-'+'c'*32+'/admission.txt',
           'outline_admission_dev':'1','outline_admission_ino':'2','outline_admission_uid':'10743',
           'outline_admission_parent_dev':'1','outline_admission_parent_ino':'3'}
        r.phases=[dict(a,outline_phase='outline_artifacts_verified'),dict(a,outline_phase='outline_launch_armed'),
                  dict(a,outline_phase='outline_host_waiting_fit',outline_task_id='9000')]
        r.rt=types.SimpleNamespace(identity=lambda:{'device':'amethyst','boot_id':m.BOOT},original=types.SimpleNamespace(command=lambda *a:'complete retained activities'))
        r.c=types.SimpleNamespace(task_inventory=lambda raw:inventory());r.installed=Mock(return_value={})
        return r
    def complete_capture(self,c):
        for t in c.threads:t.join()
        return c.terminal()
    def test_unbound_profile_before_any_file_or_runtime(self):
        with patch.object(m,'safe_bytes',side_effect=AssertionError('file access')),patch.object(m,'Runtime',side_effect=AssertionError('runtime')):
            with self.assertRaisesRegex(m.Hold,'sealed_profile_pending'):m.load_profile()
    def test_exclusive_sinks_and_readers_ready_before_popen(self):
        c=m.Capture(self.out,'capture')
        def start(*a,**k):
            self.assertTrue(all((self.out/('capture.'+x)).is_file() for x in ('stdout','stderr')))
            self.assertTrue(all(t.is_alive() for t in c.threads));return FakeProcess()
        with patch.object(m.subprocess,'Popen',side_effect=start) as called:c.start(['fake'],{})
        self.assertEqual(self.complete_capture(c)['exit_code'],0);self.assertEqual(called.call_count,1)
        self.assertEqual((self.out/'capture.stdout').read_bytes(),b'partial stdout\n');c.close()
    def test_existing_sink_prevents_dispatch(self):
        (self.out/'capture.stdout').write_bytes(b'old')
        with self.assertRaises(FileExistsError):m.Capture(self.out,'capture')
        self.assertEqual((self.out/'capture.stdout').read_bytes(),b'old')
    def test_eof_not_inferred_from_process_exit(self):
        c=m.Capture(self.out,'capture');fake=FakeProcess();c.process=fake
        with self.assertRaisesRegex(m.Hold,'capture_eof_unknown'):c.terminal()
        self.assertEqual(fake.wait_calls,0)
        c.process=None;c.close();fake.stdout.close();fake.stderr.close()
    def test_capture_dispatch_once(self):
        c=m.Capture(self.out,'capture')
        with patch.object(m.subprocess,'Popen',return_value=FakeProcess()):c.start(['fake'],{})
        self.complete_capture(c)
        with self.assertRaisesRegex(m.Hold,'capture_dispatch_once'):c.start(['fake'],{})
        c.close()
    def test_helper_partial_raw_survives_wait_exception_and_no_replay(self):
        r=self.rt()
        with patch.object(m.subprocess,'Popen',return_value=FakeProcess(wait_error=True)) as called:
            with self.assertRaisesRegex(OSError,'retained_wait_unknown'):r.command(['fake'],'launch',True)
            with self.assertRaises(FileExistsError):r.command(['fake'],'launch',True)
        self.assertEqual(called.call_count,1)
        self.assertEqual((self.out/'launch.stdout').read_bytes(),b'partial stdout\n')
        self.assertEqual((self.out/'launch.stderr').read_bytes(),b'partial stderr\n')
        self.assertFalse((self.out/'launch-terminal.json').exists())
        self.assertEqual(json.loads((self.out/'launch-unknown-exit.json').read_text())['observed_eof'],['stderr','stdout'])
        r.pending_capture.close()
    def test_popen_failure_preserves_exclusive_empty_sinks(self):
        r=self.rt()
        with patch.object(m.subprocess,'Popen',side_effect=OSError('dispatch unknown')):
            with self.assertRaises(OSError):r.command(['fake'],'launch',True)
        self.assertEqual((self.out/'launch.stdout').read_bytes(),b'')
        self.assertEqual((self.out/'launch.stderr').read_bytes(),b'')
        self.assertFalse((self.out/'launch-terminal.json').exists())
    def test_bounded_signal_pipe_does_not_drop_queued_events(self):
        c=m.Capture(self.out,'capture')
        for i in range(10000):c.event('stdout',str(i).encode())
        events=c.events();self.assertEqual(len(events),10000);self.assertEqual(events[-1],('stdout',b'9999'));c.close()
    def test_wire_fragmented_status_multiline_final(self):
        raw=(b'INSTRUMENTATION_STATUS: outline_phase=outline_cleanup_terminal\nINSTRUMENTATION_STATUS: stream=\nOK (5 tests)\n'
             b'INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_RESULT: outline_cleanup_complete=true\n'
             b'INSTRUMENTATION_RESULT: stream=\nOK (5 tests)\nINSTRUMENTATION_CODE: -1\n')
        w=m.Wire();events=[]
        for start in range(0,len(raw),7):events.extend(w.feed(raw[start:start+7]))
        self.assertTrue(w.terminal);self.assertEqual(len(events),1);self.assertEqual(events[0]['stream'],'\nOK (5 tests)')
    def test_wire_negative_after_cleanup_still_delivered(self):
        w=m.Wire();events=w.feed(b'INSTRUMENTATION_STATUS: outline_phase=outline_cleanup_terminal\nINSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_STATUS: outline_phase=outline_late_owned_cleanup_required\nINSTRUMENTATION_STATUS_CODE: 0\n')
        self.assertEqual([e['outline_phase'] for e in events],['outline_cleanup_terminal','outline_late_owned_cleanup_required'])
    def test_failed_fit_can_abort_exact_positive_owner(self):
        r=self.rt()
        with self.assertRaisesRegex(m.Hold,'fixture_task_mode_visibility'):r.own({'projection':inventory()})
        self.assertEqual(r.launch_state,'known_owned');self.assertIsNone(r.fit)
        calls=[]
        def helper(mode,args):
            calls.append((mode,args));record=(self.out/'expected-admission.txt').read_bytes()
            return {'admission_sha256':m.sha(record),'decision':'abort'}
        r.helper=helper;original=Path.read_bytes
        def read(path):
            return (self.out/'expected-admission.txt').read_bytes() if str(path).startswith('/data/user/0/') else original(path)
        with patch.object(Path,'read_bytes',read):r.decide('abort',{'command':'abort'})
        self.assertEqual(len(calls),1);self.assertEqual(calls[0][0],'admit');self.assertEqual(calls[0][1][3],'9000')
        self.assertEqual(json.loads((self.out/'abort-owned-identity.json').read_text())['activity'],'actnew')
        with self.assertRaisesRegex(m.Hold,'admission_already'):r.decide('abort',{'command':'abort'})
    def test_unknown_launch_cannot_abort_minus_one_or_owned(self):
        r=self.rt();r.launch_state='unknown';r.helper=Mock(side_effect=AssertionError('must not dispatch'))
        with self.assertRaisesRegex(m.Hold,'launch_unreconciled'):r.decide('abort',{'command':'abort'})
        r.helper.assert_not_called()
    def test_no_launch_abort_refuses_unknown_dispatch_file(self):
        r=self.rt();r.launch_state='not_dispatched';(self.out/'launch-unknown.json').write_text('{}')
        with self.assertRaisesRegex(m.Hold,'possible_launch_dispatch'):r.decide('abort',{'command':'abort'})
    def test_preexisting_activity_cannot_be_cleanup_owner(self):
        r=self.rt();r.dispatch['projection']['tasks']['9000']={}
        with self.assertRaisesRegex(m.Hold,'new_fixture_root_provenance'):r.positive_owner(inventory())
    def test_positive_owner_identity_change_holds(self):
        r=self.rt();r.positive_owner(inventory());value=inventory();value['tasks']['9000']['token']='replacement'
        with self.assertRaisesRegex(m.Hold,'owned_identity_changed'):r.positive_owner(value)
    def test_proceed_requires_viewed_png_and_successful_fit(self):
        r=self.rt()
        with self.assertRaisesRegex(m.Hold,'actual_visual_review_required'):r.decide('proceed',{'command':'proceed','visual_sha256':'f'*64})
    def test_helper_target_mismatch_holds_before_acceptance(self):
        r=self.rt();receipt={'schema':p.VERSION,'mode':'probe','uid':0,'nonce':r.binding['nonce'],'target_package':'foreign','target_activity':m.ACTIVITY,'display':0,'windowing_mode':5,'bounds':'64 350 1624 1570'}
        r.command=lambda *a:dict(exit_code=0,signal=None,stdout_closed=True,stderr_closed=True,stdout_lost_bytes=0,stderr_lost_bytes=0,helper_sha256='b'*64,stdout=json.dumps(receipt),stderr='')
        with patch.object(m,'safe_bytes',return_value=b'jar'):
            with self.assertRaisesRegex(m.Hold,'probe_target_or_geometry'):r.helper('probe',[])
    def run_stub(self,raw,save_failure=False):
        r=types.SimpleNamespace(out=self.out,binding={},p=types.SimpleNamespace(instrumentation_argv=lambda _:['fake']),
            preflight=lambda:None,launch_state='not_dispatched',admit_dispatched=False,failure=None)
        seen=[];r.phase=lambda f:seen.append(f['outline_phase'])
        def final(terminal):
            self.assertTrue(terminal['stdout_closed'] and terminal['stderr_closed'])
            self.assertEqual((self.out/'instrumentation.stdout').read_bytes(),raw);return 0
        r.final=final;r.operator_command=Mock(side_effect=AssertionError('no commands'))
        rin,win=os.pipe();os.close(win)
        stdin=types.SimpleNamespace(buffer=os.fdopen(rin,'rb',buffering=0))
        original=m.save
        def saving(out,name,value):
            if save_failure and name=='instrumentation-process.json':raise OSError('bookkeeping after dispatch')
            original(out,name,value)
        def start(*a,**kw):
            self.assertTrue((self.out/'instrumentation-dispatch-unknown.json').exists())
            self.assertTrue((self.out/'instrumentation.stdout').exists());self.assertTrue((self.out/'instrumentation.stderr').exists())
            return FakeProcess(raw,b'')
        with patch.object(m.sys,'stdin',stdin),patch.object(m,'save',side_effect=saving),patch.object(m.subprocess,'Popen',side_effect=start) as called:
            if save_failure:
                with self.assertRaisesRegex(OSError,'bookkeeping'):m.run(r)
                self.complete_capture(r.active_capture);r.active_capture.close()
                self.assertEqual((self.out/'instrumentation.stdout').read_bytes(),raw)
            else:self.assertEqual(m.run(r),0)
        stdin.buffer.close();self.assertEqual(called.call_count,1);return r,seen
    def test_instrumentation_raws_and_resources_precede_dispatch_full_eof(self):
        self.run_stub(b'INSTRUMENTATION_RESULT: stream=\nOK (5 tests)\nINSTRUMENTATION_CODE: -1\n')
    def test_instrumentation_bookkeeping_failure_preserves_raw(self):
        self.run_stub(b'partial instrument data\n',True)
    def test_instrumentation_after_terminal_negative_raw_not_lost(self):
        raw=(b'INSTRUMENTATION_RESULT: stream=\nOK (5 tests)\nINSTRUMENTATION_CODE: -1\n'
             b'INSTRUMENTATION_STATUS: outline_phase=outline_late_owned_cleanup_required\nINSTRUMENTATION_STATUS_CODE: 0\n')
        r,_=self.run_stub(raw);self.assertEqual(r.failure,'wire_after_terminal')

if __name__=='__main__':unittest.main(verbosity=2)
