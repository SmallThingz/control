"""One pending root-operated USB fixed public-page preview attempt. No install, retry, kill or recovery UI.

Uses existing ADB server and immutable f6 transport/6ef parsers. The shell channel
is UID2000; root is the human operator, not an assumed Android caller. This CLI
does not call Planck's manual/perf entrypoint. Raw sinks precede each dispatch.
"""
import argparse
import contextlib
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import struct
import time
import types

APP = None  # Future exact sealed pair only; no command admission while null.
APP_BYTES = None  # Future exact sealed pair only; no command admission while null.
TEST = None  # Future exact sealed pair only; no command admission while null.
TEST_BYTES = None  # Future exact sealed pair only; no command admission while null.
SOURCE = None  # Future exact sealed pair only; no command admission while null.
LIBRARY = None  # Future exact sealed pair only; no command admission while null.
CERT = None  # Future exact sealed pair only; no command admission while null.
QA = 'app.smallthingz.control.uiqa.cloud'
COMPONENT = QA + '.test/dev.aicore.app.phone.qa.ControlPhysicalRunner'
HELPER = '5fb14ee5c6f9d00eb6b5999670fe769b8655396bc2ea7d9a4ae0f564bd730cdd'
JAR = '/data/local/tmp/control-usb-newui-wide-short-20261125-01/control-floating-launch-usb-wide-short.jar'
RECT = [40, 300, 1040, 1082]
DEPS = {'engine.py':'f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6',
        'reader.py':'6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71',
        'browser_wire.py':'8e58426ea7d9ec9a55f5778d90a72c767a2347341269079992673835ff0aed13'}


def need(ok, why):
    if not ok:
        raise ValueError(why)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def load_module(path, expected):
    raw = path.read_bytes(); need(sha(raw) == expected, 'dependency_hash_' + path.name)
    mod = types.ModuleType(path.stem); mod.__file__ = str(path)
    exec(compile(raw, str(path), 'exec'), mod.__dict__)
    return mod


def private_json(path):
    need(path.is_absolute() and not any(p.is_symlink() for p in (path, *path.parents)), 'private_path')
    st = path.stat(); need(st.st_uid == os.geteuid() and st.st_mode & 0o077 == 0 and st.st_nlink == 1, 'private_file')
    raw = path.read_bytes()
    return json.loads(raw), sha(raw)


def save(directory, name, value):
    raw = (json.dumps(value, indent=2, sort_keys=True) + '\n').encode()
    fd = os.open(directory/name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, 'wb') as f:
        f.write(raw); f.flush(); os.fsync(f.fileno())


class Capture:
    """Exclusive sinks open before dispatch; interrupted transport leaves partial bytes."""
    def __init__(self, directory, name):
        self.directory, self.name, self.streams = directory, name, []
        self.delivered = [0, 0]; self.delivered_hash = [hashlib.sha256(), hashlib.sha256()]
        self.storage_errors = [[], []]
        self.side_effect_feed_held = False
        try:
            for channel in ('stdout', 'stderr'):
                fd = os.open(directory/(name+'.'+channel), os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW, 0o600)
                self.streams.append(os.fdopen(fd, 'wb', buffering=0))
        except BaseException:
            self.close(); raise
        self.dispatched = False; self.exit_code = None; self.eof = False

    def write(self, index, data):
        self.delivered[index] += len(data); self.delivered_hash[index].update(data)
        if self.storage_errors[index]:
            return False  # Continue draining/counting without creating a false contiguous stream.
        try:
            remaining = memoryview(data)
            while remaining:
                count = self.streams[index].write(remaining)
                need(type(count) is int and 0 < count <= len(remaining), 'raw_sink_no_progress')
                remaining = remaining[count:]
            return True
        except BaseException as error:
            self.storage_errors[index].append(type(error).__name__ + ':' + str(error))
            return False

    def close(self):
        for index, f in enumerate(self.streams):
            if not f.closed:
                try:
                    os.fsync(f.fileno())
                except BaseException as error:
                    self.storage_errors[index].append('fsync:' + type(error).__name__)
                finally:
                    try: f.close()
                    except BaseException as error:
                        self.storage_errors[index].append('close:' + type(error).__name__)

    def receipt(self):
        r = dict(exit_code=self.exit_code, signal=None, dispatched=self.dispatched,
                 outcome='known_terminal_eof' if self.eof else 'unknown' if self.dispatched else 'not_dispatched',
                 retry_allowed=False, side_effect_feed_held=self.side_effect_feed_held)
        for index, channel in enumerate(('stdout', 'stderr')):
            raw = (self.directory/(self.name+'.'+channel)).read_bytes()
            stored = (not self.storage_errors[index] and len(raw) == self.delivered[index]
                      and sha(raw) == self.delivered_hash[index].hexdigest())
            r.update({channel+'_bytes':len(raw), channel+'_sha256':sha(raw), channel+'_closed':self.eof,
                      channel+'_eof_observed':self.eof, channel+'_lost_bytes':0 if self.eof and stored else None,
                      channel+'_delivered_bytes':self.delivered[index],
                      channel+'_delivered_sha256':self.delivered_hash[index].hexdigest(),
                      channel+'_storage_complete':stored, channel+'_storage_errors':self.storage_errors[index]})
        return r


def channel(e, adb, argv, capture, before_dispatch, on_stdout=None):
    """Pin transport before service; no global monkeypatch and no reconnect fallback."""
    try:
        need(adb.inventory() == adb.selected, 'transport_changed')
        with adb.connect() as stream:
            e.request(stream, 'host:transport-id:' + str(adb.selected['transport_id']))
            before_dispatch()
            save(capture.directory, capture.name+'.unknown.json', dict(argv=argv, retry_allowed=False, outcome='unknown'))
            capture.dispatched = True  # Service rejection/lost response must never permit retry.
            e.request(stream, 'shell,v2,raw:' + shlex.join(argv))
            stream.sendall(struct.pack('<BI', 4, 0))
            def output(data):
                stored = capture.write(0, data)
                if on_stdout is not None:
                    if stored and not any(capture.storage_errors) and not capture.side_effect_feed_held:
                        on_stdout(data)
                    else:
                        capture.side_effect_feed_held = True
            capture.exit_code = e.shell_packets(stream, output, lambda data: capture.write(1, data))
            capture.eof = True  # f6 returns only after exit packet AND actual multiplexed socket EOF.
    finally:
        capture.close()
        save(capture.directory, capture.name+'.terminal.json', capture.receipt())


class ReaderTransport:
    def __init__(self, adb):
        self.adb = adb
    def shell(self, command):
        return self.adb.shell(command, script=True)


class Runtime:
    def __init__(self, directory, transport, app_uid, test_uid):
        root = Path(__file__).resolve().parent/'deps'
        self.e = load_module(root/'engine.py', DEPS['engine.py'])
        self.m = load_module(root/'reader.py', DEPS['reader.py'])
        self.ev = load_module(root/'browser_wire.py', DEPS['browser_wire.py'])
        self.directory = directory; self.number = 0
        self.adb = self.e.Adb(); need(self.adb.selected == transport, 'initial_transport_changed')
        self.reader = self.m.Reader(ReaderTransport(self.adb))
        self.app_uid, self.test_uid = app_uid, test_uid

    def raw(self):
        raw = self.m.collect(self.reader)
        save(self.directory, 'raw-'+str(self.number)+'.json', raw); self.number += 1
        return raw

    def input_rows(self, raw):
        # Exact fresh pair, no historical overlay normalization or unknown overlay exclusion.
        return [s for s in raw['input'].splitlines() if re.match(r'^\s*\d+: name=', s)
                and re.search(r'\bdisplayId=0(?:,|\s)', s) and 'NOT_VISIBLE' not in s]

    def no_qa(self, raw):
        need(raw['activities'].startswith('ACTIVITY MANAGER ACTIVITIES')
             and raw['recents'].startswith('ACTIVITY MANAGER RECENT TASKS'), 'activity_inventory_unknown')
        pattern = re.compile(r'(?<![\w.])'+re.escape(QA)+r'(?![\w.])')
        need(not any(pattern.search(raw[k]) for k in ('activities','recents','windows','input')), 'qa_reference_present')

    def instruments(self, raw, active):
        info = self.m.instrumentation(raw['processes'])
        if not active:
            need(not info['active_section_present'], 'instrumentation_present')
        else:
            rows = info['allowed_fields']
            heads = [s for s in rows if s.startswith('Instrumentation #')]
            classes = [s for s in rows if s.startswith('mClass=')]
            need(info['active_section_present'] and len(heads) == len(classes) == 1, 'own_instrumentation_not_unique')
            need(COMPONENT in heads[0], 'foreign_instrumentation_header')
            need(re.fullmatch(r'mClass=(?:ComponentInfo\{)?'+re.escape(COMPONENT)+r'\}?(?: mFinished=false)?', classes[0])
                 is not None, 'foreign_or_finished_instrumentation')
            need(not any('mFinished=true' in s for s in rows), 'instrumentation_finished_early')
        return info

    def window_guard(self, raw, active):
        self.no_qa(raw); self.instruments(raw, active)
        self.m.quiet(raw['audio'], raw['ime']); self.m.keyguard(raw['policy'])
        display = self.m.display_zero(raw['displays'])
        config = self.m.only(r'^  overrideConfig=(.+)$', display, 'display_configuration')
        need(self.m.only(r'\bmDisplayRotation=ROTATION_(0|90|180|270)\b', config, 'rotation') == '0', 'rotation_changed')
        need(self.m.only(r'\b(\d+)dpi\b', config, 'density') == '421', 'density_changed')
        return dict(focus=self.m.focus(display), input_rows=self.input_rows(raw))

    def observe(self):
        e,m,b = self.e,self.m,self.adb
        raw = self.raw(); guard = self.window_guard(raw, False)
        public = e.public_sample(b)
        target = e.package_identity(b, QA)
        need(target['uid'] == self.app_uid and target['apk']['sha256'] == APP
             and target['apk']['bytes'] == APP_BYTES, 'installed_target')
        e.QA = QA+'.test'
        try: observer = e.package_identity(b, e.QA)
        finally: e.QA = QA
        need(observer['uid'] == self.test_uid and observer['apk']['sha256'] == TEST
             and observer['apk']['bytes'] == TEST_BYTES, 'installed_test')
        need(self.app_uid == 11519 and self.test_uid not in (self.app_uid,public['production']['uid']), 'uids')
        need(e.checked(b, ['/system/bin/pm','list','instrumentation',QA]).strip() ==
             'instrumentation:'+COMPONENT+' (target='+QA+')', 'runner_registration')
        e.PRODUCTION = QA
        try:
            services,_ = e.filtered_dump(b, ['/system/bin/dumpsys','activity','services',QA], 'services')
            need(not e.service_sample(services), 'qa_backend_active')
        finally: e.PRODUCTION = 'app.smallthingz.control'
        ime = e.checked(b, ['/system/bin/settings','--user','0','get','secure','default_input_method']).strip()
        need(re.fullmatch(r'[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+', ime), 'ime_identity')
        tasks = sorted(set(map(int,re.findall(r'\bTask\{[^\n}]*#(\d+)\b',raw['activities']+raw['recents']))))
        return dict(public=public, target=target, observer=observer, ime=ime, guard=guard,
                    existing_tasks=tasks, external_activities=sorted(m.activity_records(raw['activities'])))

    def compare(self, before, after, *, input_equal):
        checks = dict(self.e.unchanged(before['public'], after['public']))
        checks.update({k:before[k] == after[k] for k in ('target','observer','ime','external_activities')})
        checks['caller'] = before['guard']['focus'] == after['guard']['focus']
        if input_equal: checks['input_rows'] = before['guard']['input_rows'] == after['guard']['input_rows']
        return checks

    def helper_hash(self):
        need(self.e.checked(self.adb,['/system/bin/sha256sum',JAR]).strip() == HELPER+'  '+JAR, 'device_helper_hash')


def invocation(evaluator, admission, fit_sha, nonce):
    floating = dict(version='external-floating-fresh-v3', nonce=nonce, reference_sha256=fit_sha,
                    content_width_px=1000, content_height_px=782, density_dpi=421, rotation=0, display_id=0)
    binding = dict(app_sha256=APP, test_sha256=TEST, source_revision=SOURCE, library_revision=LIBRARY,
                   certificate_sha256=CERT, target_uid=admission['target_uid'], owned_task_id=1,
                   admitted_existing_ime=admission['selected_ime'], geometry='1000x782@0',
                   floating_reference=json.dumps(floating,separators=(',',':')))
    identity = evaluator.expected_identity(binding)  # Task1 is validation-only; never final ownership.
    binding.pop('owned_task_id')
    params = {'class':evaluator.SELECTION, 'controlqa_mode':evaluator.MODE, 'controlqa_contract':evaluator.CONTRACT,
              'controlqa_app_sha256':APP, 'controlqa_test_sha256':TEST, 'controlqa_source_revision':SOURCE,
              'controlqa_library_revision':LIBRARY, 'disableAnalytics':'true', 'controlqa_geometry':'1000x782@0',
              'controlqa_floating':binding['floating_reference']}
    argv = ['/system/bin/am','instrument','-w','-r','--user','0']
    for k,v in params.items(): argv += ['-e',k,v]
    argv += [COMPONENT]
    helper = ['/system/bin/env','-u','LD_LIBRARY_PATH','-u','LD_PRELOAD','CLASSPATH='+JAR,
              '/system/bin/app_process','/system/bin','ControlFloatingLaunch']
    return dict(binding=binding, identity=identity, parameters=params, instrumentation_argv=argv,
                probe=helper+['probe',nonce,*map(str,RECT)], launch=helper+['launch',nonce,*map(str,RECT)],nonce=nonce)


class Dispatch:
    """Only complete matching STATUS_CODE0 armed bundle consumes one external launch."""
    def __init__(self, identity, launch, existing_tasks):
        self.identity,self.launch,self.existing_tasks = identity,launch,existing_tasks
        self.pending = bytearray(); self.row = {}; self.failed = False
        self.artifacts = False; self.consumed = False; self.task = None; self.errors = []

    def feed(self, data):
        self.pending.extend(data)
        while b'\n' in self.pending:
            line,_,tail = self.pending.partition(b'\n'); self.pending[:] = tail
            try: self.line(line.decode('utf-8','strict').rstrip('\r'))
            except Exception as failure:
                self.failed = True; self.errors.append(str(failure))  # Keep draining; never replay.

    def line(self, line):
        if self.failed: return
        if line.startswith('INSTRUMENTATION_STATUS: '):
            key,sep,value = line[len('INSTRUMENTATION_STATUS: '):].partition('=')
            need(sep and key not in self.row, 'duplicate_status_field')
            self.row[key] = value
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            row,self.row = self.row,{}
            code = line.split(': ',1)[1]
            need(code in ('0','1'), 'negative_or_unknown_status')
            phase = row.get('qa_phase')
            if phase:
                need(code == '0' and phase in ('physical_artifacts_verified','physical_float_launch_armed',
                     'physical_float_window_observed','physical_float_before_visible',
                     'browser_preview_copy_requested','browser_preview_page_ready',
                     'browser_preview_bitmap_observed','browser_image_begin','browser_image_chunk',
                     'browser_image_end','browser_preview_case_result'), 'negative_or_unknown_phase')
                need(all(row.get(k)==v for k,v in self.identity.items()), 'armed_or_phase_identity')
            if phase and phase.startswith(('browser_preview_','browser_image_')):
                need(self.consumed, 'browser_evidence_before_launch')
            if phase == 'physical_artifacts_verified':
                need(not self.artifacts and not self.consumed, 'duplicate_artifacts')
                self.artifacts = True
            elif phase == 'physical_float_launch_armed':
                need(self.artifacts and not self.consumed, 'unverified_or_duplicate_arm')
                self.consumed = True
                self.launch()
            elif phase in ('physical_float_window_observed','physical_float_before_visible'):
                need(self.consumed, 'owner_before_launch')
                value = row.get('physical_owned_task_id','')
                need(value.isdigit() and int(value)>0 and int(value) not in self.existing_tasks, 'not_fresh_owned_task')
                need(self.task is None or self.task == int(value), 'recreation_task_changed')
                self.task = int(value)


def validate_inputs(ad, fit, driver_sha, fit_sha, attempt):
    need(all(type(x) is str and re.fullmatch('[0-9a-f]{64}',x) for x in (APP,TEST,CERT))
         and all(type(x) is str and re.fullmatch('[0-9a-f]{40}',x) for x in (SOURCE,LIBRARY))
         and all(type(x) is int and x>0 for x in (APP_BYTES,TEST_BYTES)), 'future_signed_pair_unbound')
    need(ad.get('schema') == 'control-browser-public-preview-usb-admission-v1' and ad.get('allowed') is True, 'root_admission')
    need(ad.get('driver_sha256') == driver_sha and ad.get('fit_sha256') == fit_sha
         and ad.get('attempt_id') == attempt, 'admission_binding')
    need(ad.get('app_sha256') == APP and ad.get('test_sha256') == TEST, 'pair_admission')
    for k in ('fresh_exclusive_usb_turn','no_conflicting_input_or_recording','fixed_public_example_com_allowed','fresh_blank_browser_history',
              'normal_onboarding_complete','caller_restore_reviewed'):
        need(ad.get('checks',{}).get(k) is True, 'root_check_'+k)
    need(ad.get('target_uid') == 11519 and type(ad.get('test_uid')) is int and ad['test_uid']>=10000,
         'admission_uids')
    need(fit.get('app_sha256') == APP and fit.get('manual_visual_fit') is True
         and fit.get('logical_bounds') == RECT and fit.get('density_dpi') == 421
         and fit.get('rotation') == 0 and fit.get('display_id') == 0, 'actual_fit_required')
    need(type(fit.get('evidence_sha256')) is str and re.fullmatch('[0-9a-f]{64}',fit['evidence_sha256']), 'fit_evidence')
    need(type(ad.get('not_after_host_wall_ns')) is int, 'fresh_admission_expiry')


def run(admission_path, fit_path, directory, runtime_factory=Runtime):
    ad,ad_sha = private_json(admission_path); fit,fit_sha = private_json(fit_path)
    validate_inputs(ad,fit,sha(Path(__file__).read_bytes()),fit_sha,directory.name)
    def fresh():
        need(time.time_ns() < ad['not_after_host_wall_ns'], 'dispatch_admission_expired')
        need(private_json(admission_path)[1]==ad_sha and private_json(fit_path)[1]==fit_sha, 'admission_inputs_changed')
    fresh()
    need(directory.is_absolute() and not any(p.is_symlink() for p in (directory,*directory.parents)), 'attempt_path')
    directory.mkdir(mode=0o700, exist_ok=False)
    save(directory,'admission.json',ad); save(directory,'fit.json',fit)
    result = dict(status='held',instrument_dispatched=False,launch_consumed=False,
                  retry_allowed=False,visual_qualification=False,keyboard_delivery=False,performance_accepted=False)
    rt=None; before=None; dispatcher=None; capture=None
    try:
        rt=runtime_factory(directory,ad['device']['transport'],ad['target_uid'],ad['test_uid'])
        before=rt.observe(); save(directory,'before.json',before)
        need(before['public']['device']==ad['device'] and before['guard']['focus']==ad['focus']
             and before['ime']==ad['selected_ime'], 'fresh_identity_or_caller_changed')
        rt.helper_hash(); inv=invocation(rt.ev,ad,fit_sha,os.urandom(16).hex());save(directory,'invocation.json',inv)
        def helper(mode):
            cap=Capture(directory,mode)
            channel(rt.e,rt.adb,inv[mode],cap,fresh)
            receipt=cap.receipt(); raw=(directory/(mode+'.stdout')).read_bytes()
            need(receipt['exit_code']==0 and receipt['stderr_bytes']==0 and receipt['stdout_eof_observed']
                 and receipt['stdout_lost_bytes']==receipt['stderr_lost_bytes']==0, 'helper_terminal')
            v=json.loads(raw)
            need(v.get('uid')==2000 and v.get('mode')==mode and v.get('nonce')==inv['nonce']
                 and v.get('display')==0 and v.get('windowing_mode')==5 and v.get('bounds')=='40 300 1040 1082', 'helper_identity')
            need(v.get('launched') is False if mode=='probe' else v.get('start_result')==0, 'helper_result')
        helper('probe')
        latest=rt.observe();save(directory,'pre-dispatch.json',latest)
        checks=rt.compare(before,latest,input_equal=True);save(directory,'pre-dispatch-checks.json',checks)
        need(all(checks.values()), 'pre_dispatch_changed')
        def launch():
            fresh()
            raw=rt.raw(); guard=rt.window_guard(raw,True);save(directory,'armed-launch-guard.json',guard)
            need(guard==latest['guard'], 'armed_caller_or_input_changed')
            rt.helper_hash()
            helper('launch')
        dispatcher=Dispatch(inv['identity'],launch,before['existing_tasks'])
        capture=Capture(directory,'instrument')
        channel(rt.e,rt.adb,inv['instrumentation_argv'],capture,fresh,dispatcher.feed)
        terminal=capture.receipt()
        stdout=(directory/'instrument.stdout').read_bytes();stderr=(directory/'instrument.stderr').read_bytes()
        need(dispatcher.consumed and not dispatcher.failed and not dispatcher.pending
             and dispatcher.task is not None, 'dispatch_or_positive_owner_incomplete')
        binding=dict(inv['binding'],owned_task_id=dispatcher.task);save(directory,'actual-owner-binding.json',binding)
        evaluation=rt.ev.evaluate(stdout,stderr,terminal,binding)
        images=evaluation.pop('_images',{})
        save(directory,'evaluation.json',evaluation)
        need(evaluation['passed'], 'wire_evaluation_failed:'+evaluation.get('reason','unknown'))
        for name,raw in images.items():
            need(name in ('page.png','preview.png','overview.png'), 'exact_export_scope')
            fd=os.open(directory/name,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
            with os.fdopen(fd,'wb') as sink:
                sink.write(raw);sink.flush();os.fsync(sink.fileno())
        result['scoped_images']=evaluation['images']
        result['status']='transcript_pass_endpoint_pending'
    except BaseException as error:
        result['error_type']=type(error).__name__;result['reason']=str(error)
    finally:
        if capture is not None:
            result['instrument_dispatched']=capture.dispatched
            result['instrument_terminal']=capture.receipt()
        if dispatcher is not None:
            result.update(launch_consumed=dispatcher.consumed,owned_task_id=dispatcher.task,dispatch_errors=dispatcher.errors)
        # A read-only endpoint never closes/replays/changes preferences, even on failure.
        if rt is not None and before is not None:
            try:
                after=rt.observe();save(directory,'after.json',after)
                checks=rt.compare(before,after,input_equal=False);save(directory,'endpoint-checks.json',checks)
                result['endpoint_preservation']=checks
                if result['status']=='transcript_pass_endpoint_pending' and all(checks.values()):
                    result['status']='browser_structural_case_and_caller_restored_visual_pending'
            except Exception as error:
                result['endpoint_error']=str(error)
        result['root_reconciliation_required']=result['status']!='browser_structural_case_and_caller_restored_visual_pending'
        save(directory,'result.json',result)
    return result


def main():
    p=argparse.ArgumentParser(description=__doc__)
    for n in ('admission','fit','attempt-dir'):p.add_argument('--'+n,type=Path,required=True)
    a=p.parse_args();os.umask(0o077)
    r=run(a.admission,a.fit,a.attempt_dir)
    print(json.dumps(r,sort_keys=True),flush=True)
    return 0 if r['status']=='browser_structural_case_and_caller_restored_visual_pending' else 1


if __name__=='__main__':
    raise SystemExit(main())
