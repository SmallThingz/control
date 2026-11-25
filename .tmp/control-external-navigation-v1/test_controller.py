"""Focused host controls. No sockets, device, APK, trace or processor execution."""
import copy
import contextlib
import hashlib
import importlib.util
import json
import io
import os
from pathlib import Path
import socket
import stat
import struct
import tempfile
import unittest
from unittest.mock import patch
import zlib

ROOT = Path(__file__).parent
RUN_ROOT = Path(os.environ['CONTROL_EXTERNAL_TEST_ROOT'])


def load(name):
    spec = importlib.util.spec_from_file_location(name, ROOT/(name+'.py'))
    mod = importlib.util.module_from_spec(spec); spec.loader.exec_module(mod)
    return mod


C, B, G, V = (load(n) for n in ('controller','usb_backend','guards','visual'))


def profile():
    ticks,hz = 12345,100
    return dict(schema='control-external-navigation-profile-v1',attempt_id='synthetic-arm-01',pair_id='synthetic-pair',arm='candidate',
        identity=dict(package=C.QA,apk_sha256=C.ARMS['candidate'][0],source_revision=C.ARMS['candidate'][1],library_revision=C.ARMS['candidate'][2],boot_id='01234567-1234-1234-1234-0123456789ab',uid=11519,pid=42,process_start_ticks=ticks,clock_ticks_per_second=hz,process_start_boottime_ns=dict(lower_ns=ticks*10**7,upper_ns=(ticks+1)*10**7),task=55,activity='ac',window='ab',component=C.COMPONENT),
        transport=dict(serial='MZONCYTO5DW8Y9S8',usb='3-2',transport_id=9),caller=dict(host_uid=os.geteuid(),device_uid=2000,user=0,sdk=36,selinux_context='u:r:shell:s0'),
        geometry=dict(rect=C.RECT,density_dpi=421,rotation=0,display_id=0,screenshot_size=[1080,2400]),policy=dict(dispatch_max_age_ms=1000,visual_policy='exact_rgb_full_content',input_method='shell_input_display0_tap',retry_allowed=False),
        visual=dict(home=dict(reference_path='/synthetic/home.png',reference_sha256='1'*64,tap=[900,400]),settings=dict(reference_path='/synthetic/settings.png',reference_sha256='2'*64,tap=[100,400])),qualification_receipt_sha256='3'*64)


def admission(p):
    return dict(schema='control-external-navigation-admission-v1',authorized=True,attempt_id=p['attempt_id'],profile_sha256='4'*64,issued_wall_ms=1000000,start_expires_wall_ms=1060000,normal_fixture_qualified=True,capability_checked=True,capture_ready_sha256='5'*64)


class Clock:
    def __init__(self): self.n = 0
    def monotonic_ns(self): return self.n
    def time_ns(self): return 1000000000000+self.n
    def sleep(self, seconds): self.n += round(seconds*10**9)


class FakeBackend:
    def __init__(self, clock, store):
        self.clock,self.store=clock,store;self.state='home';self.sent=[];self.unknown_command=False;self.input_submission_possible=False
        self.fail=None;self.pending=None;self.clock_count=0;self.guard_count=0
    def take_evidence(self): return []
    def initialize(self):
        if self.fail=='initialize': raise C.Hold('initialize_failed')
    def sample_clock(self):
        self.clock_count+=1
        if self.fail=='clock_after_input' and self.sent: raise C.Hold('clock_read_failed')
        n=self.clock.n+10000000000
        return dict(lower_ns=n,upper_ns=n+10000000)
    def prepare_input(self,tid,point): self.pending=tid;self.input_submission_possible=False
    def guard(self):
        self.guard_count+=1
        if self.fail=='guard' and not self.sent: raise C.Hold('window_changed')
        if self.fail=='guard_after' and self.sent: raise C.Hold('owned_pid_changed')
        if self.fail=='slow_guard': self.clock.n+=2000000000
    def visual(self,state):
        if self.fail=='visual_before' or (self.fail=='visual_after' and self.sent): raise C.Hold('visual_mismatch')
        C.need(self.state==state,'wrong_destination')
    def input(self,fresh):
        rows=[json.loads(x) for x in (self.store.path/'ledger.jsonl').read_text().splitlines()]
        assert any(r['event']=='dispatch' and r['transition_id']==self.pending and r['status']=='unknown' for r in rows)
        if self.fail=='slow_connect': self.clock.n+=2000000000
        fresh()
        self.input_submission_possible=True
        self.sent.append(self.pending)
        if self.fail=='unknown': self.unknown_command=True;raise EOFError('no terminal')
        self.state='settings' if self.state=='home' else 'home'
        if self.fail=='nonzero': return dict(exit_code=1,drained=True,stdout_bytes=0,stderr_bytes=0)
        if self.fail=='stderr': return dict(exit_code=0,drained=True,stdout_bytes=0,stderr_bytes=3)
        if self.fail=='stdout': return dict(exit_code=0,drained=True,stdout_bytes=3,stderr_bytes=0)
        if self.fail=='bool_exit': return dict(exit_code=True,drained=True,stdout_bytes=0,stderr_bytes=0)
        return dict(exit_code=0,drained=True,stdout_bytes=0,stderr_bytes=0)


class Host(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.network=patch.object(socket,'socket',side_effect=AssertionError('NETWORK_FORBIDDEN'));cls.network.start()
    @classmethod
    def tearDownClass(cls): cls.network.stop()
    def parent(self):
        path=Path(tempfile.mkdtemp(prefix='case-',dir=RUN_ROOT));os.chmod(path,0o700);return path
    def run_case(self,failure=None,mutate=None,clock=None):
        p=profile();a=admission(p);clock=clock or Clock();s=C.Store(self.parent()/p['attempt_id']);b=FakeBackend(clock,s);b.fail=failure
        if mutate: mutate(p,a,b)
        try: result=C.run_arm(p,a,{},dict(controller='0'*64,profile='4'*64,admission='6'*64),s,b,clock)
        finally:s.close()
        rows=[json.loads(x) for x in (s.path/'ledger.jsonl').read_text().splitlines()]
        return result,rows,b,s
    def test_full_200_exact_order_and_settle(self):
        result,rows,b,s=self.run_case()
        self.assertEqual(result['status'],'complete');self.assertFalse(result['performance_acceptance']);self.assertEqual(b.sent,list(range(200)))
        self.assertEqual(result['transitions_completed'],200);self.assertEqual(result['transitions_acked'],200)
        self.assertEqual([r['seq'] for r in rows],list(range(len(rows))))
        self.assertEqual([r['transition_id'] for r in rows if r['event']=='settle'],list(range(1,200,2)))
        for tid in range(200):
            selected=[r for r in rows if r['transition_id']==tid]
            self.assertEqual([r['event'] for r in selected],['dispatch','guard','visual','ack','guard','visual']+(['settle'] if tid%2 else []))
            self.assertEqual(selected[2]['detail']['stage'],'before');self.assertEqual(selected[5]['detail']['state'],'home' if tid%2 else 'settings')
            self.assertEqual(selected[5]['detail']['stage'],'after')
            for r in selected:self.assertEqual((r['cycle'],r['direction']),(tid//2,'settings_to_home' if tid%2 else 'home_to_settings'))
        self.assertEqual(result['ledger_sha256'],C.digest((s.path/'ledger.jsonl').read_bytes()))
        self.assertEqual(result['manifest_sha256'],C.digest((s.path/'manifest.json').read_bytes()))
        self.assertGreater(b.clock.n,24000000000)
    def test_start_admission_is_not_workload_cap(self):
        class SlowReturns(Clock):
            def sleep(self,seconds):self.n+=1000000000
        result,_,b,_=self.run_case(clock=SlowReturns())
        self.assertEqual(result['status'],'complete');self.assertGreater(b.clock.n,60000000000)
    def test_expired_initial_admission_no_input(self):
        result,_,b,_=self.run_case(mutate=lambda p,a,b:a.update(start_expires_wall_ms=999999))
        self.assertEqual(result['status'],'held');self.assertEqual(b.sent,[])
    def test_freshness_after_slow_guard_and_connect(self):
        for fault in ('slow_guard','slow_connect'):
            with self.subTest(fault=fault):
                result,rows,b,_=self.run_case(fault)
                self.assertEqual(b.sent,[]);self.assertEqual(result['status'],'held');self.assertIn('dispatch_guard_stale',result['errors'])
    def test_pre_input_failures_preserve_intent_no_replay(self):
        for fault in ('guard','visual_before'):
            with self.subTest(fault=fault):
                result,rows,b,s=self.run_case(fault);self.assertEqual(b.sent,[]);self.assertEqual(result['status'],'held')
                self.assertEqual(sum(r['event']=='dispatch' for r in rows),1)
                with self.assertRaises(FileExistsError): C.Store(s.path)
    def test_missing_terminal_is_unknown_single_input(self):
        result,rows,b,_=self.run_case('unknown');self.assertEqual(b.sent,[0]);self.assertEqual(result['status'],'unknown');self.assertEqual(result['transitions_completed'],0)
        self.assertFalse(any(r['event']=='ack' for r in rows));self.assertFalse(result['retry_allowed'])
    def test_known_nonzero_and_stderr_retained_single_input(self):
        for fault in ('nonzero','stderr','stdout'):
            with self.subTest(fault=fault):
                result,rows,b,_=self.run_case(fault);self.assertEqual(b.sent,[0]);self.assertEqual(result['status'],'held');self.assertEqual(result['transitions_acked'],1)
                self.assertEqual(next(r for r in rows if r['event']=='ack')['status'],'held')
    def test_ack_survives_clock_read_failure(self):
        result,rows,b,_=self.run_case('clock_after_input');self.assertEqual(b.sent,[0]);self.assertEqual(result['transitions_acked'],1)
        ack=next(r for r in rows if r['event']=='ack');self.assertEqual(ack['detail'],dict(exit_code=0,drained=True));self.assertIsNone(ack['boottime'])
    def test_visual_and_postguard_failure_not_counted_complete(self):
        for fault in ('visual_after','guard_after'):
            with self.subTest(fault=fault):
                result,rows,b,_=self.run_case(fault);self.assertEqual(b.sent,[0]);self.assertEqual(result['transitions_completed'],0)
    def test_boolean_exit_not_terminal_evidence(self):
        result,_,b,_=self.run_case('bool_exit');self.assertEqual(result['status'],'unknown');self.assertEqual(b.sent,[0])
    def test_start_failure_preserved_without_fake_block(self):
        result,rows,b,_=self.run_case('initialize');self.assertEqual(result['status'],'held');self.assertEqual([r['event'] for r in rows],['failure'])
    def test_umask022_outputs600_no_normalization(self):
        old=os.umask(0o022)
        try:
            result,rows,b,s=self.run_case('guard')
            self.assertEqual(stat.S_IMODE(s.path.stat().st_mode),0o700)
            self.assertTrue(all(stat.S_IMODE(x.stat().st_mode)==0o600 for x in s.path.iterdir()))
        finally:os.umask(old)
    def test_profile_exact_arms_and_no_placeholders(self):
        C.validate_profile(profile())
        mutations=[lambda p:p['identity'].update(apk_sha256='f'*64),lambda p:p['identity'].update(source_revision=C.ARMS['baseline'][1]),lambda p:p['identity'].update(uid=True),lambda p:p['identity'].update(window=None),lambda p:p['geometry'].update(rotation=1),lambda p:p['caller'].update(device_uid=0),lambda p:p['policy'].update(retry_allowed=True),lambda p:p['policy'].update(dispatch_max_age_ms=True),lambda p:p['visual']['home'].update(tap=[0,0]),lambda p:p['identity']['process_start_boottime_ns'].update(upper_ns=0)]
        for change in mutations:
            p=profile();change(p)
            with self.assertRaises(C.Hold):C.validate_profile(p)
        p=profile();p['arm']='baseline';p['identity'].update(zip(('apk_sha256','source_revision','library_revision'),C.ARMS['baseline']));C.validate_profile(p)
    def test_capture_duration_and_clock_not_silent_fallback(self):
        p=profile();a=admission(p);C.validate_admission(a,p,'4'*64)
        c=dict(schema='control-external-navigation-capture-ready-v2',ready=True,capture_id='synthetic',profile_sha256='4'*64,boot_id=p['identity']['boot_id'],clock_id=6,config_sha256='7'*64,max_file_size_bytes=None,buffer_bytes=16777216,max_duration_ms=None)
        C.validate_capture(c,p,'4'*64)
        for key,value in [('max_duration_ms',15000),('clock_id',3),('ready',False),('boot_id','other')]:
            changed=dict(c,**{key:value})
            with self.assertRaises(C.Hold):C.validate_capture(changed,p,'4'*64)
    def test_strict_json_duplicates_nonfinite(self):
        for raw in ('{"a":1,"a":2}','{"a":NaN}','{"a":Infinity}'):
            with self.assertRaises(C.Hold):C.strict_json(raw)
    def test_private_input_symlink_hardlink_and_mode(self):
        p=self.parent();f=p/'data';f.write_bytes(b'x');f.chmod(0o600);pin=C.digest(b'x')
        self.assertEqual(C.private_input(f,pin),b'x')
        (p/'sym').symlink_to(f)
        with self.assertRaises(OSError):C.private_input(p/'sym',pin)
        os.link(f,p/'hard')
        with self.assertRaises(C.Hold):C.private_input(f,pin)
    def test_pending_template_rejected_before_backend_import(self):
        parent=self.parent();p=parent/'profile.json';p.write_bytes((ROOT/'candidate.pending.json').read_bytes());p.chmod(0o600)
        args=['check','--profile',str(p),'--profile-sha256',C.digest(p.read_bytes()),'--controller-sha256',C.digest((ROOT/'controller.py').read_bytes())]
        for name in ('admission','capture-ready','backend','engine','reader'):args.extend(['--'+name,'/not-used'])
        for name in ('admission','backend'):args.extend(['--'+name+'-sha256','0'*64])
        with patch.object(C,'module',side_effect=AssertionError('module must not be imported')),self.assertRaises(C.Hold):C.main(args)
    def test_actual_cli_check_decodes_private_references_without_network(self):
        parent=self.parent();p=profile()
        def chunk(k,d):return struct.pack('>I',len(d))+k+d+struct.pack('>I',zlib.crc32(k+d)&0xffffffff)
        for state,color in [('home',b'\x12\x34\x56'),('settings',b'\x65\x43\x21')]:
            raw=b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',1080,2400,8,2,0,0,0))+chunk(b'IDAT',zlib.compress((b'\0'+color*1080)*2400))+chunk(b'IEND',b'')
            image=parent/(state+'.png');image.write_bytes(raw);image.chmod(0o600)
            p['visual'][state].update(reference_path=str(image),reference_sha256=C.digest(raw))
        ph=C.digest(C.encode(p));a=admission(p);a['profile_sha256']=ph
        cap=dict(schema='control-external-navigation-capture-ready-v2',ready=True,capture_id='synthetic',profile_sha256=ph,boot_id=p['identity']['boot_id'],clock_id=6,config_sha256='7'*64,max_file_size_bytes=None,buffer_bytes=16777216,max_duration_ms=None)
        a['capture_ready_sha256']=C.digest(C.encode(cap))
        for name,obj in [('profile',p),('admission',a),('capture-ready',cap)]:
            f=parent/(name+'.json');f.write_bytes(C.encode(obj));f.chmod(0o600)
        args=['check','--controller-sha256',C.digest((ROOT/'controller.py').read_bytes()),'--backend',str(ROOT/'usb_backend.py'),'--backend-sha256',C.digest((ROOT/'usb_backend.py').read_bytes()),'--engine','/workspace/control/docs/qa/20261124-control-app/e4c20fb-usb-normal-resume-01/sources/usb-stage-install-f6f85f45.py','--reader','/workspace/control/.tmp/control-usb-e4/launch-floating-usb-v1.py']
        for name in ('profile','admission','capture-ready'):args.extend(['--'+name,str(parent/(name+'.json'))])
        for name in ('profile','admission'):args.extend(['--'+name+'-sha256',C.digest((parent/(name+'.json')).read_bytes())])
        with contextlib.redirect_stdout(io.StringIO()) as output:self.assertEqual(C.main(args),0)
        self.assertEqual(json.loads(output.getvalue())['status'],'host_inputs_valid_only')


def guard_fixture():
    c=C.COMPONENT;q=C.QA
    return dict(activities=f'ACTIVITY MANAGER ACTIVITIES\nDisplay #0\n  * Task{{abc #55 A=11519:{q} U=0 visible=true visibleRequested=true mode=freeform sz=1}}\n    * Hist #0: ActivityRecord{{ac u0 {c} t55}}\n      launchedFromUid=2000 launchedFromPackage=com.android.shell launchedFromFeature=null userId=0\n      rootOfTask=true state=RESUMED mVisibleRequested=true\n      mOverrideConfig={{421dpi mWindowingMode=freeform mBounds=Rect(40, 300 - 1040, 1900)}}\n',
        windows=f'Window #0 Window{{ab u0 {c}}}:\n mHasSurface=true isOnScreen=true isVisible=true mViewVisibility=0x0\n fl=NOT_TOUCH_MODAL\n',
        displays=f'mCurrentFocus=Window{{ab u0 {c}}}\n mDisplayRotation=ROTATION_0\n',
        input=f' 0: name=ab {c}, id=1, displayId=0, frame=[40,300][1040,1900], globalScale=1, inputConfig=, miuiFlags=0, touchableRegion=[40,300][1040,1900], ownerPid=42, ownerUid=11519, alpha=1, applicationInfo.name=ActivityRecord{{ac u0 {c} t55}}\n')


class Guards(unittest.TestCase):
    def test_valid_owned_tuple(self):
        value=G.parse_state(guard_fixture(),profile()['identity'],C.need)
        self.assertEqual((value['uid'],value['pid'],value['density'],value['frame']),(11519,42,421,C.RECT))
    def test_wrong_identity_flags_and_geometry(self):
        changes=[('activities','state=RESUMED','state=PAUSED'),('activities','launchedFromUid=2000','launchedFromUid=0'),('activities','421dpi','464dpi'),('activities','visible=true','visible=false'),('windows','NOT_TOUCH_MODAL','NOT_FOCUSABLE'),('windows','mViewVisibility=0x0','mViewVisibility=0x8'),('input','ownerPid=42','ownerPid=43'),('input','ownerUid=11519','ownerUid=1000'),('input','globalScale=1','globalScale=0.7'),('input','alpha=1','alpha=0.5')]
        for key,old,new in changes:
            raw=guard_fixture();raw[key]=raw[key].replace(old,new)
            with self.subTest(change=(key,old)),self.assertRaises((C.Hold,ValueError)):G.parse_state(raw,profile()['identity'],C.need)
    def test_foreign_visible_input_overlay_rejected(self):
        raw=guard_fixture();raw['input']=' 9: name=other other/pkg, id=4, displayId=0, frame=[40,300][100,500], globalScale=1, inputConfig=, miuiFlags=0, touchableRegion=[40,300][100,500], ownerPid=99, ownerUid=10099\n'+raw['input']
        with self.assertRaises(C.Hold):G.parse_state(raw,profile()['identity'],C.need)
    def test_only_exact_empty_nonchannel_sink_exemption(self):
        sink=f' 8: name=dead ActivityRecordInputSink {C.COMPONENT}, displayId=0, ownerUid=1000, globalScale=0, dispatchingTimeout=0ms, token=0x0, inputConfig=NO_INPUT_CHANNEL | NOT_FOCUSABLE, frame=[0,0][0,0]\n'
        raw=guard_fixture();raw['input']=sink+raw['input'];G.parse_state(raw,profile()['identity'],C.need)
        for old,new in [('ownerUid=1000','ownerUid=2000'),('frame=[0,0][0,0]','frame=[0,0][10,10]'),('token=0x0','token=0x1')]:
            changed=dict(raw,input=raw['input'].replace(old,new))
            with self.assertRaises(ValueError):G.parse_state(changed,profile()['identity'],C.need)
    def test_process_birth_and_uid_no_comm_identity(self):
        fields=['S']+['0']*18+['12345']+['0']*10
        raw='42 (misleading ) name) '+' '.join(fields)
        self.assertEqual(B.process_identity(raw,'Uid:\t11519\t11519\t11519\t11519\n',42,11519),12345)
        with self.assertRaises(ValueError):B.process_identity(raw,'Uid:\t0\t0\t0\t0\n',42,11519)
        with self.assertRaises(ValueError):B.process_identity(raw,'Uid:\t11519\t11519\t11519\t11519\n',43,11519)
    def test_clock_quantization_retained(self):
        self.assertEqual(B.uptime_bounds(b'123.45 43.21\n'),dict(lower_ns=123450000000,upper_ns=123460000000))
        for raw in (b'NaN 0.0',b'-1.0 0.0',b'1 2',b'1.1234567890 1.0'):
            with self.assertRaises(ValueError):B.uptime_bounds(raw)


def png_rows(rows,filters,channels=3):
    # Independent encoder, small explicit pixels; decoder under test is not used.
    w=len(rows[0])//channels;h=len(rows)
    def chunk(kind,data):return struct.pack('>I',len(data))+kind+data+struct.pack('>I',zlib.crc32(kind+data)&0xffffffff)
    encoded=bytearray();previous=bytes(len(rows[0]))
    for raw,filt in zip(rows,filters):
        encoded.append(filt)
        for x,value in enumerate(raw):
            left=raw[x-channels] if x>=channels else 0;up=previous[x];corner=previous[x-channels] if x>=channels else 0
            if filt==0:guess=0
            elif filt==1:guess=left
            elif filt==2:guess=up
            elif filt==3:guess=(left+up)//2
            else:
                prediction=left+up-corner
                guess=min([(abs(prediction-left),0,left),(abs(prediction-up),1,up),(abs(prediction-corner),2,corner)])[2]
            encoded.append((value-guess)%256)
        previous=raw
    return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2 if channels==3 else 6,0,0,0))+chunk(b'IDAT',zlib.compress(encoded))+chunk(b'IEND',b'')


class Visual(unittest.TestCase):
    def test_all_png_filters_actual_pixels(self):
        rows=[bytes([1,200,3,254,5,6]),bytes([7,8,230,10,11,12])]
        for f in range(5):
            self.assertEqual(V.crop(png_rows(rows,[f,f]),[2,2],[0,0,2,2]),hashlib.sha256(b''.join(rows)).hexdigest())
    def test_crop_and_rgba_opaque_equivalent(self):
        raw=png_rows([bytes([1,2,3,255,4,5,6,255])],[0],4)
        self.assertEqual(V.crop(raw,[2,1],[1,0,2,1]),hashlib.sha256(bytes([4,5,6])).hexdigest())
    def test_bad_crc_truncation_size_and_nonopaque_rejected(self):
        good=png_rows([bytes([1,2,3,4,5,6])],[0])
        for bad,size in [(good[:-1],[2,1]),(good[:40]+bytes([good[40]^1])+good[41:],[2,1]),(good,[3,1]),(png_rows([bytes([1,2,3,0])],[0],4),[1,1])]:
            with self.assertRaises(ValueError):V.crop(bad,size,[0,0,1,1])


if __name__=='__main__':unittest.main(verbosity=2)
