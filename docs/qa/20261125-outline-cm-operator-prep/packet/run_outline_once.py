"""One CM instrumentation process with explicit operator launch/fit handoff.

Run via the existing CM root Python exec channel. Commands arrive on that same
process's stdin, one JSON line at a time. This module never claims a CM lease.
PROFILE_SHA=None holds before modules/state/processes until sealed bindings.
"""
import argparse
import hashlib
import inspect
import json
import os
from pathlib import Path
import re
import secrets
import selectors
import queue
import stat
import subprocess
import sys
import threading
import types

BASE = Path('/data/local/.tmp/control-cm-provider-e4-20261124')
CODE = BASE / 'code/outline-floating-c338'
PROFILE_SHA = None
BOOT = '38dbc44a-275f-4a97-8b1f-1a597938efaa'
PACKAGE = 'app.smallthingz.control.nativeui.tests'
ACTIVITY = 'smallthingz.ui.components.NativeMenuAccessibilityTestActivity'
COMPONENT = PACKAGE + '/' + ACTIVITY
TEST_UID = 10743
QA_SHA = '3cb65a6924f157a7dd09143d97bb2d705aaa21df77b7693bb1f62aaee640fd78'
UPDATER = BASE / 'code/update-qa-outline-once-19512bdc.py'
UPDATER_SHA = '19512bdc5f180519ebc1be9d1591cf460d7aa92b42b6fa04775ee194204cf76d'
CORE_SHA = '91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10'
TRANSFORM_SHA = '30c01d8b74d66ec2d95101465505072c477fae040128e3199866683eff798ff4'


class Hold(ValueError):
    pass


def need(ok, why):
    if not ok:
        raise Hold(why)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def safe_bytes(path, expected):
    need(path.is_absolute() and path.resolve() == path, 'code_path_alias')
    with open(path, 'rb', opener=lambda p, flags: os.open(p, flags | os.O_NOFOLLOW)) as f:
        s = os.fstat(f.fileno())
        need(stat.S_ISREG(s.st_mode) and s.st_uid == 0 and s.st_nlink == 1 and not s.st_mode & 0o022,
             'code_owner_mode')
        data = f.read()
    need(sha(data) == expected, 'code_hash')
    return data


def load_module(path, expected, name):
    raw = safe_bytes(path, expected)
    module = types.ModuleType(name); module.__file__ = str(path)
    exec(compile(raw, str(path), 'exec'), module.__dict__)
    return module


def load_profile():
    need(type(PROFILE_SHA) is str and re.fullmatch('[0-9a-f]{64}', PROFILE_SHA), 'sealed_profile_pending')
    p = json.loads(safe_bytes(CODE / 'runtime-profile.json', PROFILE_SHA))
    need(p['source_commit'] == 'c3382c5cb49400093544aa3df84760286e4cb8d6'
         and p['production_revision'] == '40b5aaf710af213eee30a5b2da619ee18d1e5da7'
         and p['qa_sha256'] == QA_SHA and p['fixture_uid'] == TEST_UID, 'profile_identity')
    for key in ('fixture_sha256', 'helper_sha256', 'signed_fixture_receipt_sha256', 'helper_build_receipt_sha256'):
        need(type(p.get(key)) is str and re.fullmatch('[0-9a-f]{64}', p[key]), 'sealed_artifact_pending')
    for key in ('fixture_bytes', 'helper_bytes'):
        need(type(p.get(key)) is int and p[key] > 0, 'artifact_size_pending')
    need(p['fixture_certificate_sha256'] == '8f5ae8eba6876572b86c6838f395e74402e1b79d1ff2fbef4cc279fa28455825', 'fixture_signer')
    need(set(p['files']) == {'five_method_result.py', 'outline_phase_evaluator.py',
                            'operator_endpoints.py', 'API.c338.json'}, 'profile_module_set')
    for name, expected in p['files'].items():
        safe_bytes(CODE/name, expected)
    return p


def save(out, name, value):
    with open(out/name, 'x', opener=lambda p, flags: os.open(p, flags | os.O_NOFOLLOW, 0o600)) as f:
        json.dump(value, f, sort_keys=True); f.write('\n'); f.flush(); os.fsync(f.fileno())
    fd = os.open(out, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def emit(value):
    print(json.dumps(value, sort_keys=True), flush=True)


def environment(helper=None):
    env = dict(os.environ); env.pop('LD_LIBRARY_PATH', None); env.pop('LD_PRELOAD', None)
    if helper is not None:
        env['CLASSPATH'] = str(helper)
    return env


class Capture:
    """Raw sinks and reader resources exist before Popen; readers survive bookkeeping errors.

    A pipe EOF is recorded only after read returns empty. Exceptions never invent
    EOF, kill a child, or remove partial output. Non-daemon readers retain an
    outstanding child if the caller exits exceptionally; reconciliation is required.
    """
    def __init__(self,out,label):
        self.out,self.label=out,label
        self.sinks={k:open(out/(label+'.'+k),'xb') for k in ('stdout','stderr')}
        self.queue=queue.Queue();self.ready=threading.Event();self.process=None
        self.eof=set();self.errors={};self.pipefiles={};self.wake_r,self.wake_w=os.pipe()
        os.set_blocking(self.wake_r,False);os.set_blocking(self.wake_w,False)
        self.threads=[threading.Thread(target=self._pump,args=(k,),name=label+'-'+k) for k in ('stdout','stderr')]
        self.started=False

    def event(self,kind,data):
        self.queue.put((kind,data))
        try:os.write(self.wake_w,b'!')
        except BlockingIOError:pass  # An existing wake already makes the queued events readable.

    def _pump(self,kind):
        sink=self.sinks[kind]
        try:
            self.ready.wait()
            if self.process is None:return
            source=getattr(self.process,kind);self.pipefiles[kind]=source
            while True:
                data=os.read(source.fileno(),65536)
                if not data:
                    self.eof.add(kind);self.event(kind,None);break
                sink.write(data);sink.flush();self.event(kind,data)
        except BaseException as error:
            self.errors[kind]=type(error).__name__;self.event('capture_error',dict(stream=kind,error=type(error).__name__))
        finally:
            try:sink.flush();os.fsync(sink.fileno());sink.close()
            except BaseException as error:
                self.errors[kind]=type(error).__name__;self.event('capture_error',dict(stream=kind,error=type(error).__name__))

    def start(self,argv,env):
        need(not self.started,'capture_dispatch_once');self.started=True
        try:
            for thread in self.threads:thread.start()
            self.process=subprocess.Popen(argv,stdout=subprocess.PIPE,stderr=subprocess.PIPE,stdin=subprocess.DEVNULL,env=env)
        finally:self.ready.set()
        return self.process

    def events(self):
        try:
            while os.read(self.wake_r,65536):pass
        except BlockingIOError:pass
        values=[]
        while True:
            try:values.append(self.queue.get_nowait())
            except queue.Empty:return values

    def terminal(self):
        need(self.eof=={'stdout','stderr'} and not self.errors,'capture_eof_unknown')
        for thread in self.threads:thread.join()
        need(self.eof=={'stdout','stderr'} and not self.errors,'capture_flush_or_eof_unknown')
        code=self.process.wait()
        return dict(exit_code=code,signal=(-code if code<0 else None),stdout_closed=True,stderr_closed=True,
                    stdout_lost_bytes=0,stderr_lost_bytes=0)

    def close(self):
        # Call only after actual pipe EOF/reader completion, or no child dispatch.
        need(self.process is None or self.eof=={'stdout','stderr'},'capture_close_before_eof')
        if not self.started:
            for sink in self.sinks.values():sink.close()
        for thread in self.threads:
            if thread.ident is not None:thread.join()
        for source in self.pipefiles.values():source.close()
        os.close(self.wake_r);os.close(self.wake_w)


class Wire:
    """Readiness framing only; the frozen evaluator rechecks all final raw bytes."""
    def __init__(self):
        self.pending = b''; self.fields = {}; self.kind = None; self.last = None; self.terminal = False

    def feed(self, data):
        self.pending += data
        events = []
        while b'\n' in self.pending:
            line, self.pending = self.pending.split(b'\n', 1)
            value = line.decode('utf-8', 'strict').rstrip('\r')
            need(not self.terminal or not value.strip(), 'wire_after_terminal')
            prefix = next((p for p in ('INSTRUMENTATION_STATUS: ', 'INSTRUMENTATION_RESULT: ') if value.startswith(p)), None)
            if prefix:
                kind = 'status' if prefix == 'INSTRUMENTATION_STATUS: ' else 'result'
                need(self.kind in (None, kind), 'wire_mixed_bundle')
                key, sep, text = value[len(prefix):].partition('=')
                need(sep and key and key not in self.fields, 'wire_duplicate_field')
                self.kind = kind; self.fields[key] = text; self.last = key
            elif value.startswith('INSTRUMENTATION_STATUS_CODE: '):
                need(self.kind == 'status' and self.fields, 'wire_status_without_fields')
                code = value.removeprefix('INSTRUMENTATION_STATUS_CODE: ')
                if 'outline_phase' in self.fields:
                    need(code == '0', 'wire_phase_status_code'); events.append(dict(self.fields))
                self.fields = {}; self.kind = None; self.last = None
            elif value.startswith('INSTRUMENTATION_CODE: '):
                need(self.kind == 'result', 'wire_result_missing')
                self.terminal = True; self.fields = {}; self.kind = None; self.last = None
            elif self.kind and self.last == 'stream' and not value.startswith('INSTRUMENTATION_'):
                self.fields['stream'] += '\n' + value
            elif value.strip():
                raise Hold('wire_unframed_output')
        return events


class Runtime:
    def __init__(self, profile, out, left, top):
        self.profile, self.out = profile, out
        self.u = load_module(UPDATER, UPDATER_SHA, 'outline_bound_qa')
        self.rt = self.u.Runtime(); self.rt.out = out; self.rt.sample = 0
        self.c, self.q = self.rt.c, self.rt.original.q
        self.g = load_module(BASE/'code/continuation_guard_30c01d8b.py', TRANSFORM_SHA, 'outline_transform')
        # This dedicated process owns these module names; no subprocess or app-global patching.
        sys.modules['five_method_result'] = load_module(CODE/'five_method_result.py', profile['files']['five_method_result.py'], 'five_method_result')
        self.p = load_module(CODE/'outline_phase_evaluator.py', profile['files']['outline_phase_evaluator.py'], 'outline_evaluator')
        self.e = load_module(CODE/'operator_endpoints.py', profile['files']['operator_endpoints.py'], 'outline_endpoints')
        self.jar = CODE/'native-outline-floating.jar'
        raw = safe_bytes(self.jar, profile['helper_sha256']); need(len(raw) == profile['helper_bytes'], 'helper_size')
        self.binding = dict(test_revision=profile['source_commit'], production_revision=profile['production_revision'],
                            fixture_sha256=profile['fixture_sha256'], helper_sha256=profile['helper_sha256'],
                            fixture_uid=TEST_UID, nonce=secrets.token_hex(16), left=left, top=top)
        self.helpers = {}; self.phases = []; self.dispatch = None; self.fit = None
        self.launch_state = 'not_dispatched'; self.admit_dispatched = False; self.failure = None
        self.command_number = 0

    def command(self, argv, label, helper=False):
        save(self.out, label+'-unknown.json', dict(argv=argv, retry_allowed=False))
        capture=Capture(self.out,label);process = None
        self.pending_capture=capture
        try:
            process=capture.start(argv,environment(self.jar if helper else None))
            while capture.eof!={'stdout','stderr'}:
                kind,data=capture.queue.get()
                need(kind!='capture_error','helper_capture_error')
            terminal=capture.terminal()
            stdout=(self.out/(label+'.stdout')).read_bytes();stderr=(self.out/(label+'.stderr')).read_bytes()
        except BaseException as error:
            save(self.out, label+'-unknown-exit.json', dict(error=type(error).__name__,
                 dispatcher_pid=None if process is None else process.pid, retry_allowed=False,
                 raw_paths=[str(self.out/(label+'.'+k)) for k in ('stdout','stderr')],
                 observed_eof=sorted(capture.eof),capture_errors=capture.errors))
            if capture.process is None:capture.close()
            raise
        capture.close();self.pending_capture=None
        result = dict(terminal,argv=argv,
                      stdout=stdout.decode('utf-8', 'strict'), stderr=stderr.decode('utf-8', 'strict'),
                      raw_streams_retained=True)
        if helper:
            result['helper_sha256'] = self.profile['helper_sha256']
        save(self.out, label+'-terminal.json', result)
        return result

    def helper(self, mode, args):
        safe_bytes(self.jar, self.profile['helper_sha256'])
        value = self.command(['/system/bin/app_process', '/system/bin', 'NativeOutlineFloatingLaunch', mode, *args], mode, True)
        self.helpers[mode] = value
        self.p.helper_receipt(value, mode, self.binding)
        receipt=json.loads(value['stdout'])
        if mode in ('probe','launch'):
            b=self.binding;rect=[b['left'],b['top'],b['left']+1560,b['top']+1220]
            need(receipt.get('target_package')==PACKAGE and receipt.get('target_activity')==ACTIVITY
                 and receipt.get('display')==0 and receipt.get('windowing_mode')==5
                 and receipt.get('bounds')==' '.join(map(str,rect)),mode+'_target_or_geometry')
        return receipt

    def installed(self):
        text = self.q.command('/system/bin/cmd','package','list','packages','-U','--user','0',PACKAGE)
        need(self.q.package_uid(text, PACKAGE) == TEST_UID, 'fixture_uid')
        paths = self.q.command('/system/bin/pm','path','--user','0',PACKAGE).splitlines()
        need(len(paths) == 1 and paths[0].startswith('package:/data/app/') and paths[0].endswith('/base.apk'), 'fixture_apk_path')
        value = self.q.digest_file(paths[0][8:])
        need(value['sha256'] == self.profile['fixture_sha256'] and value['bytes'] == self.profile['fixture_bytes'], 'fixture_installed_identity')
        expected = 'instrumentation:'+PACKAGE+'/'+self.p.RUNNER+' (target='+PACKAGE+')'
        need(self.q.command('/system/bin/pm','list','instrumentation',PACKAGE).splitlines() == [expected], 'registered_fixture_runner')
        return dict(uid=TEST_UID, apk_sha256=value['sha256'], apk_bytes=value['bytes'], runner=self.p.RUNNER)

    def fixture_inactive(self, label):
        text = self.rt.original.command('/system/bin/dumpsys','activity','-p',PACKAGE,'processes')
        (self.out/(label+'-fixture-processes-private.txt')).write_text(text)
        lines = self.c.checked_text(text).rstrip().splitlines()
        prefix = '[dump_debug] dumpAppId:'+str(TEST_UID)+', dumpPackage:'+PACKAGE
        oem = bool(lines and lines[0] == prefix)
        if oem: lines = lines[1:]
        need(lines and lines[0] == 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)', 'fixture_process_header')
        need(len(re.findall(r'^  mForceBackgroundCheck=(true|false)$', text, re.M)) == 1, 'fixture_process_incomplete')
        need(re.fullmatch(r'  mCastPid = -?\d+' if oem else r'  mForceBackgroundCheck=(true|false)',lines[-1]), 'fixture_process_footer')
        need(not re.search(r'^  Active instrumentation:',text,re.M), 'fixture_instrumentation_active')
        return True

    def sample(self, label):
        need(self.rt.identity() == dict(device='amethyst',boot_id=BOOT), 'device_changed')
        snap = self.rt.snapshot(QA_SHA)
        value = self.rt.collect()
        raw = json.loads((self.out/('raw-'+str(self.rt.sample-1)+'.json')).read_text())
        self.u.inactive(snap,value)
        transform = self.g.display0_transform(raw['input'])
        need(value['focus']['rotation'] == 0 and transform == [1.,0.,0.,0.,1.,0.,0.,0.,1.], 'display_transform')
        globals_ = dict(size=self.q.command('/system/bin/wm','size'), density=self.q.command('/system/bin/wm','density'),
                        font_scale=self.q.command('/system/bin/settings','get','system','font_scale'),
                        boot=BOOT, focus=value['focus'])
        self.e.admission(globals_)
        rows = re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
        all_rows = [r for r in rows if 'displayId=0,' in r]
        visible = [r for r in all_rows if 'NOT_VISIBLE' not in r]
        result = dict(snapshot=snap, projection=value, globals=globals_, input_rows=visible,
                      all_input_rows=all_rows,
                      raw_sha256={k:sha(v.encode()) for k,v in raw.items()}, raw_index=self.rt.sample-1)
        save(self.out,label+'.json',result)
        return result

    @staticmethod
    def same_context(first, second):
        return all(first[k] == second[k] for k in ('globals','input_rows')) and first['projection']['input'] == second['projection']['input']

    def no_fixture(self, sample):
        need(not any(a['component'].split('/')[0] == PACKAGE for a in sample['projection']['activities'].values()), 'fixture_activity_present')
        rows=sample['all_input_rows']  # Absence includes hidden rows; fit comparison remains visible-only.
        need(not any(PACKAGE in row for row in rows), 'fixture_window_present')
        owner=getattr(self,'owned_identity',None)
        if owner is not None:
            task=str(owner['task'])
            owned_names={'Embedded{Miui Caption of Task='+task+'}',
                         'Embedded{Miui Bottom Caption of Task='+task+'}',
                         owner['activity']+' ActivityRecordInputSink '+COMPONENT}
            need(not any(row.split(', id=',1)[0] in owned_names for row in rows),'owned_fixture_window_remains')

    def preflight(self):
        self.installed(); self.fixture_inactive('before')
        first=self.sample('before-first');second=self.sample('before-dispatch')
        self.no_fixture(first);self.no_fixture(second)
        need(self.same_context(first,second),'fresh_caller_input_changed')
        self.before=second
        rect=[self.binding['left'],self.binding['top'],self.binding['left']+1560,self.binding['top']+1220]
        reference=dict(schema=1,source=self.profile['source_commit'],fixture_sha256=self.profile['fixture_sha256'],
                       helper_sha256=self.profile['helper_sha256'],rect=rect,before=second)
        data=json.dumps(reference,sort_keys=True,separators=(',',':')).encode()
        self.binding['reference_sha256']=sha(data)
        (self.out/'reference.json').write_bytes(data)
        save(self.out,'binding-before-launch.json',self.binding)
        self.p.arguments(self.binding)

    def phase(self, fields):
        name=fields.get('outline_phase')
        save(self.out,'phase-%03d.json'%(len(self.phases)+1),fields)
        self.phases.append(fields)
        need(name not in self.p.NEGATIVE,'negative_phase:'+str(name))
        values=self.p.arguments(self.binding)
        expected=dict(outline_contract=self.p.VERSION,outline_package=PACKAGE,outline_runner=self.p.RUNNER,
                      outline_selection=values['class'],outline_uid=str(TEST_UID),outline_nonce=self.binding['nonce'],
                      outline_fixture_sha256=self.binding['fixture_sha256'],outline_test_revision=self.profile['source_commit'],
                      outline_production_revision=self.profile['production_revision'],outline_reference_sha256=self.binding['reference_sha256'])
        need(all(fields.get(k)==v for k,v in expected.items()),'readiness_identity')
        need(fields.get('outline_sequence')==str(len(self.phases)),'readiness_sequence')
        names=['outline_artifacts_verified','outline_launch_armed','outline_host_before_visible','outline_host_waiting_fit','outline_fit_admitted']
        names += [n for _ in range(8) for n in ('outline_fixture_begin','outline_fixture_closed')]
        names += ['outline_cleanup_requested','outline_cleanup_terminal']
        need(len(self.phases)<=len(names) and name==names[len(self.phases)-1],'readiness_phase_order')
        emit(dict(phase=name,sequence=len(self.phases),task=fields.get('outline_task_id'),output=str(self.out)))

    def launch(self):
        need(not self.failure and [p['outline_phase'] for p in self.phases]==['outline_artifacts_verified','outline_launch_armed'], 'launch_not_armed')
        need(self.launch_state=='not_dispatched' and not (self.out/'launch-unknown.json').exists(),'launch_already_dispatched_or_unknown')
        first=self.sample('launch-first');second=self.sample('launch-dispatch')
        self.no_fixture(first);self.no_fixture(second)
        need(self.same_context(self.before,first) and self.same_context(first,second),'launch_context_changed')
        self.installed()
        b=self.binding;rect=[b['left'],b['top'],b['left']+1560,b['top']+1220]
        probe=self.helper('probe',[b['nonce'],*map(str,rect)])
        need(probe.get('launched') is False and probe.get('bounds')==' '.join(map(str,rect)),'probe_receipt')
        final=self.sample('launch-after-probe');need(self.same_context(second,final),'postprobe_context_changed')
        self.dispatch=final
        self.launch_state='unknown'  # Set before any possible helper side effect.
        receipt=self.helper('launch',[b['nonce'],*map(str,rect)])
        need(type(receipt.get('start_result')) is int and receipt['start_result']==0,'launch_result_not_new')
        self.launch_state='terminal_known'
        emit(dict(phase='operator_launch_terminal',start_result=receipt['start_result'],fit_pending=True))

    def positive_owner(self, value):
        """Creation/cleanup authority only. Does not grant fit, focus or input acceptance."""
        need(self.launch_state in ('terminal_known','known_owned') and self.dispatch is not None,'launch_unreconciled')
        members=[a for a in value['activities'].values() if a['component'].split('/')[0]==PACKAGE]
        need(len(members)==1,'fixture_activity_not_unique');a=members[0];t=value['tasks'][a['task']]
        need(a['component']==COMPONENT and a['task'] not in self.dispatch['projection']['tasks']
             and a['token'] not in self.dispatch['projection']['activities'] and a['root'] and a['root_caller']
             and a['flags'] and a['index']==0 and a['user']==0,'new_fixture_root_provenance')
        need(t['user']==0 and t['affinity']==[str(TEST_UID)+':'+PACKAGE],'fixture_owned_uid')
        need(self.phases and self.phases[-1]['outline_phase']=='outline_host_waiting_fit'
             and self.phases[-1].get('outline_task_id')==a['task'],'runner_host_task')
        owner=dict(task=int(a['task']),task_token=t['token'],activity=a['token'],uid=TEST_UID)
        if getattr(self,'owned_identity',None) is not None:need(owner==self.owned_identity,'owned_identity_changed')
        self.owned_identity=owner;self.launch_state='known_owned';self.binding['task_id']=owner['task']
        return owner,a,t

    def own(self, sample):
        v=sample['projection'];owner,a,t=self.positive_owner(v)
        need(t['display']==0 and t['mode']=='freeform'
             and t['visible'] and t['requested'] and a['resumed'] and a['requested'] and a['freeform'],'fixture_task_mode_visibility')
        b=self.binding;bounds=[b['left'],b['top'],b['left']+1560,b['top']+1220]
        need(a['bounds']==bounds,'fixture_geometry_no_repair')
        need(v['focus']['task']==a['task'] and v['focus']['token']==a['token'] and v['input']['uid']==TEST_UID,'fixture_focus')
        need(v['input']['frame']==[b['left'],b['top'],b['left']+1092,b['top']+854],'fixture_actual_scale_no_repair')
        pid=v['input']['pid'];status=Path('/proc/'+str(pid)+'/status').read_text()
        uids=re.findall(r'^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*$',status,re.M)
        need(uids==[(str(TEST_UID),)*4] and Path('/proc/'+str(pid)+'/cmdline').read_bytes().split(b'\0')[0]==PACKAGE.encode(),'fixture_process_identity')
        rowname=v['focus']['window']+' '+COMPONENT
        rows=sample['input_rows'];ix=[i for i,r in enumerate(rows) if r.split(', id=',1)[0]==rowname]
        need(len(ix)==1,'fixture_input_row')
        # All other currently visible display0 rows are retained as the external comparison.
        # Observed CM OEM caption names bind the exact new task; no package-substring exclusion.
        own_caption={'Embedded{Miui Caption of Task='+a['task']+'}',
                     'Embedded{Miui Bottom Caption of Task='+a['task']+'}'}
        sink=a['token']+' ActivityRecordInputSink '+COMPONENT
        external=[]
        for i,row in enumerate(rows):
            name=row.split(', id=',1)[0]
            if name==rowname:continue
            if name in own_caption:
                need(self.c.unique(r'\bownerUid=(\d+)',row,'caption_uid')=='1000'
                     and 'NOT_FOCUSABLE' in row and 'TRUSTED_OVERLAY' in row,'caption_identity')
                continue
            if name==sink:
                need(i>ix[0] and self.c.unique(r'\bownerUid=(\d+)',row,'sink_uid')=='1000'
                     and 'NO_INPUT_CHANNEL' in row and 'NOT_FOCUSABLE' in row,'owned_sink_order')
                continue
            external.append(row)
        need(external==self.dispatch['input_rows'],'external_visible_window_changed')
        need(sample['globals']|{'focus':self.before['globals']['focus']}==self.before['globals'],'global_changed')
        return dict(task=int(a['task']),task_token=t['token'],activity=a['token'],window=v['focus']['window'],pid=pid,
                    uid=TEST_UID,logical_bounds=bounds,physical_frame=v['input']['frame'],focus=v['focus'])

    def abort_owner(self):
        # Read-only authority reconciliation intentionally does not require focus, IME-hidden or fit.
        need(self.rt.identity()==dict(device='amethyst',boot_id=BOOT),'device_changed')
        self.installed()
        raw=self.rt.original.command('/system/bin/dumpsys','activity','activities')
        (self.out/'abort-owned-activities-private.txt').write_text(raw)
        value=self.c.task_inventory(raw)
        owner,_,_=self.positive_owner(value)
        save(self.out,'abort-owned-identity.json',owner)
        return owner

    def inspect_fit(self):
        need(not self.failure and not self.admit_dispatched,'fit_inspection_not_available')
        sample=self.sample('fit-inspect-%02d'%self.command_number);owned=self.own(sample)
        png=self.out/('fit-inspect-%02d.png'%self.command_number)
        self.rt.original.command('/system/bin/screencap','-p',str(png))
        screen=dict(path=str(png),sha256=sha(png.read_bytes()),bytes=png.stat().st_size)
        self.fit=dict(sample=sample,owned=owned,screenshot=screen)
        save(self.out,'fit-evidence-%02d.json'%self.command_number,self.fit)
        emit(dict(phase='operator_visual_review_required',owned=owned,screenshot=screen,
                  next='View this actual PNG; then send proceed with exact visual_sha256 or safe abort.'))

    def decide(self, decision, command):
        need(not self.admit_dispatched,'admission_already_dispatched_or_unknown')
        if decision=='proceed':
            need(not self.failure and self.fit is not None and command=={'command':'proceed','visual_sha256':self.fit['screenshot']['sha256']},'actual_visual_review_required')
            fresh=self.sample('fit-dispatch');owned=self.own(fresh)
            need(owned==self.fit['owned'] and self.same_context(self.fit['sample'],fresh),'fit_context_changed')
            evidence=dict(fit=self.fit,fresh=fresh,operator_visual_sha256=command['visual_sha256'])
            task=owned['task'];state='known_owned'
        else:
            if self.launch_state=='not_dispatched':
                need(not (self.out/'launch-unknown.json').exists(),'possible_launch_dispatch')
                task=-1;state='not_dispatched';evidence=dict(reason='operator_abort_before_any_launch_dispatch')
            else:
                owned=self.abort_owner()
                task=owned['task'];state='known_owned';evidence=dict(reason='operator_abort_known_owned_fit_not_required',owned=owned)
        data=json.dumps(evidence,sort_keys=True,separators=(',',':')).encode();self.binding['fit_evidence_sha256']=sha(data)
        (self.out/'actual-fit-decision.json').write_bytes(data)
        records=[p for p in self.phases if p['outline_phase'] in ('outline_artifacts_verified','outline_launch_armed','outline_host_waiting_fit')]
        need(records,'runner_inode_not_observed');first=records[0]
        keys=self.p.api()['admission_inode_fields'];need(all(all(r.get(k)==first.get(k) for k in keys) for r in records),'runner_inode_changed')
        inode=dict(uid=int(first['outline_admission_uid']),parent_dev=int(first['outline_admission_parent_dev']),
                   parent_ino=int(first['outline_admission_parent_ino']),file_dev=int(first['outline_admission_dev']),file_ino=int(first['outline_admission_ino']))
        need(inode['uid']==TEST_UID,'admission_uid')
        record=self.p.admission_record(self.binding,decision,task,sha(data),launch_state=state)
        args=self.p.admit_argv(self.binding,decision,task,sha(data),inode,launch_state=state)
        (self.out/'expected-admission.txt').write_bytes(record)
        self.admit_dispatched=True
        receipt=self.helper('admit',args[1:])
        need(receipt.get('admission_sha256')==sha(record) and receipt.get('decision')==decision,'admit_receipt')
        path=Path(first['outline_admission_path'])
        expected=Path('/data/user/0')/PACKAGE/'files'/('outline-floating-'+self.binding['nonce'])/'admission.txt'
        need(path==expected,'admission_exact_path')
        actual=path.read_bytes();need(actual==record,'actual_admission_record')
        (self.out/'actual-admission.txt').write_bytes(actual)
        save(self.out,'binding-final.json',self.binding)
        emit(dict(phase='operator_admission_terminal',decision=decision,task=task,record_sha256=sha(actual)))

    def operator_command(self, command):
        self.command_number+=1
        save(self.out,'operator-command-%02d.json'%self.command_number,command)
        need(type(command) is dict,'operator_command_shape')
        name=command.get('command')
        need(name in ('launch','inspect','proceed','abort'),'unknown_operator_command')
        if name!='proceed':need(command=={'command':name},'unexpected_command_fields')
        if name=='launch':self.launch()
        elif name=='inspect':self.inspect_fit()
        else:self.decide(name,command)

    def final(self, terminal):
        stdout=(self.out/'instrumentation.stdout').read_bytes();stderr=(self.out/'instrumentation.stderr').read_bytes()
        admission=(self.out/'actual-admission.txt').read_bytes() if (self.out/'actual-admission.txt').exists() else b''
        protocol=self.p.evaluate(stdout,stderr,terminal,self.binding,self.helpers,admission)
        save(self.out,'protocol-result.json',protocol)
        result=dict(status='held',protocol=protocol,operator_failure=self.failure,retry_allowed=False,
                    launch_state=self.launch_state,admit_dispatched=self.admit_dispatched,cleanup_debt=True)
        try:
            after=self.sample('after-eof');self.no_fixture(after);self.fixture_inactive('after-eof');self.installed()
            comparison=self.rt.compare(self.before['snapshot'],after['snapshot']);save(self.out,'comparison.json',comparison)
            checks=self.e.compare(self.before['globals'],after['globals'])
            checks.update(fixture_activities_absent=True,fixture_windows_absent=True,fixture_instrumentation_absent=True,
                          qa_and_production_preserved=comparison['checks_passed'],observed_after_instrumentation_eof=True)
            save(self.out,'endpoint-checks.json',checks)
            result.update(endpoint_checks=checks,cleanup_debt=False,status='passed' if not self.failure and self.e.complete(protocol,checks) else 'failed_reconciled')
        except Exception as error:
            result['endpoint_reason']=str(error)
        save(self.out,'result.json',result);emit(result)
        return 0 if result['status']=='passed' else 1


def run(rt):
    rt.preflight()
    argv=rt.p.instrumentation_argv(rt.binding)
    capture=Capture(rt.out,'instrumentation');rt.active_capture=capture
    selector=selectors.DefaultSelector();process=None
    try:
        # Both exclusive raw sinks, reader/wake resources and stdin readiness exist before dispatch.
        selector.register(capture.wake_r,selectors.EVENT_READ,'capture')
        selector.register(sys.stdin.buffer,selectors.EVENT_READ,'stdin')
        save(rt.out,'instrumentation-dispatch-unknown.json',dict(argv=argv,retry_allowed=False))
        process=capture.start(argv,environment())
    except BaseException as error:
        save(rt.out,'instrumentation-dispatch-error.json',dict(error=type(error).__name__,outcome='unknown_no_replay'))
        if capture.process is None:capture.close()
        selector.close()
        raise
    save(rt.out,'instrumentation-process.json',dict(dispatcher_pid=process.pid))
    wire=Wire();commands=b'';open_streams={'stdout','stderr'};input_line=0
    def ingest():
        for kind,data in capture.events():
            if kind=='capture_error':
                open_streams.discard(data['stream']);rt.failure='capture_error:'+data['error']
                # The reader can report both a read and final-flush error; retain each event.
                save(rt.out,'capture-failure-'+secrets.token_hex(8)+'.json',data)
                emit(dict(phase='capture_failure_retained',detail=data,replay_allowed=False));continue
            if data is None:
                open_streams.discard(kind);continue
            if kind=='stdout' and not rt.failure:
                try:
                    for fields in wire.feed(data):rt.phase(fields)
                except Exception as error:
                    rt.failure=str(error);save(rt.out,'stream-failure.json',dict(reason=rt.failure))
                    emit(dict(phase='stream_failure_retained',reason=rt.failure,replay_allowed=False))
    while open_streams:
        ready=selector.select()  # No overall timeout, watchdog, polling or automatic mutation.
        ingest()  # Consume every currently retained phase/negative before any operator action.
        for key,_ in ready:
            if key.data!='stdin':continue
            data=os.read(key.fd,65536)
            if not data:
                selector.unregister(key.fileobj)
                emit(dict(phase='operator_stdin_closed',replay_allowed=False,pending_operation_requires_reconciliation=True))
                continue
            commands+=data
            while b'\n' in commands:
                line,commands=commands.split(b'\n',1);input_line+=1
                try:
                    ingest()
                    need(not wire.terminal and open_streams=={'stdout','stderr'},'instrumentation_terminal_or_eof')
                    rt.operator_command(json.loads(line.decode('utf-8','strict')))
                except Exception as error:
                    save(rt.out,'operator-input-%02d-error.json'%input_line,dict(reason=str(error),retry_allowed=False))
                    emit(dict(phase='operator_command_held',reason=str(error),launch_state=rt.launch_state,admit_dispatched=rt.admit_dispatched))
    terminal=capture.terminal()  # Actual read EOF on both pipes, reader flush, then known process wait.
    selector.close();capture.close();rt.active_capture=None
    save(rt.out,'instrumentation-terminal.json',terminal)
    return rt.final(terminal)


def main():
    parser=argparse.ArgumentParser();parser.add_argument('--attempt',required=True);parser.add_argument('--left',required=True,type=int);parser.add_argument('--top',required=True,type=int)
    args=parser.parse_args()
    try:
        profile=load_profile()  # Must remain first: no state/modules/processes on unsealed profile.
        need(re.fullmatch(r'cm-nativeui-outline-run-[a-zA-Z0-9_-]+',args.attempt),'attempt_name')
        need(0<=args.left<=999999 and 0<=args.top<=999999,'rectangle_origin')
        need(os.geteuid()==0,'CM_root_required')
    except Exception as error:
        emit(dict(status='held_before_runtime',reason=str(error),instrumentation_dispatched=False));return 2
    os.umask(0o077);out=BASE/args.attempt;out.mkdir(mode=0o700)
    rt=Runtime(profile,out,args.left,args.top)
    try:return run(rt)
    except BaseException as error:
        save(out,'operator-unknown-exit.json',dict(error=type(error).__name__,reason=str(error),replay_allowed=False,
             launch_state=rt.launch_state,admit_dispatched=rt.admit_dispatched))
        emit(dict(status='operator_exit_reconciliation_required',reason=str(error),output=str(out),replay_allowed=False));return 1


if __name__=='__main__':
    raise SystemExit(main())
