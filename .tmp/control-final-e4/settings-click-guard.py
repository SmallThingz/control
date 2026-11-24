#!/usr/bin/env python3
"""Root-only, one-shot normal Settings gear tap; never reveals/restores a window.

Only the same already-visible, focused Home window may pass. Unsupported dump
formats, any changed identity/geometry/flags/overlap or any QA-crop RGB pixel
change HOLD. No polling, refocus, permission/security change, intent, retry,
process signal or overall timeout. Root must review the after image manually.
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import time
import types

sys.dont_write_bytecode = True
BASE = Path('/data/local/tmp/control-qa-active-recovery-20261124')
HISTORY = BASE/'final-e4-visible-home-v2'
REFERENCE = HISTORY/'first-window.png'
REFERENCE_SHA = 'ab169303b0212d2ab0bbf6a740ab3d59b85cd18ee7ac83d292c25d7ce82e31d1'
APP = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
SOURCE = 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
Q_SHA = '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'
IO_SHA = '5fd25c4ffe6f0b26a42eee06065132639a52a410c586434ac6de55787c384fe5'
JAR_SHA = '3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7'
PACKAGE = 'app.smallthingz.control.uiqa.cloud'
COMPONENT = PACKAGE+'/dev.aicore.app.phone.PhoneActivity'
TASK, ACTIVITY, PID = 8831, '167045163', 17791
FRAME = (0, 250, 854, 1616)
LOGICAL = (0, 250, 1220, 2202)
TAP = (779, 385)
HISTORY_FILES = ('invocation.json', 'launch.json', 'owned-activity.json', 'after.json',
                 'new-task.json', 'input.txt', 'windows.txt', 'displays.txt')
TAP_ARGV = ['/system/bin/input', '-d', '0', 'tap', '779', '385']

class Hold(Exception):
    pass

def need(value, code):
    if not value:
        raise Hold(code)

def strict_json(raw):
    def pairs(rows):
        result = {}
        for k, v in rows:
            need(k not in result, 'duplicate_json_key')
            result[k] = v
        return result
    return json.loads(raw, object_pairs_hook=pairs)

def sha(value):
    need(isinstance(value, str) and re.fullmatch('[0-9a-f]{64}', value), 'sha256_required')
    return value

def read_private(path, expected):
    path = Path(path)
    need(path.parent in (BASE, HISTORY), 'unapproved_input_parent')
    parent = os.open('/', os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        current = Path('/')
        for part in path.parent.parts[1:]:
            child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
            os.close(parent); parent = child; current = current/part
            if current in (BASE, HISTORY):
                s = os.fstat(parent)
                need(s.st_uid == 0 and stat.S_IMODE(s.st_mode) == 0o700, 'input_parent_not_private')
        fd = os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
        with os.fdopen(fd, 'rb') as stream:
            before = os.fstat(stream.fileno())
            need(stat.S_ISREG(before.st_mode) and before.st_uid == 0 and before.st_nlink == 1
                 and stat.S_IMODE(before.st_mode) in (0o400, 0o600)
                 and before.st_size <= 16*1024*1024, 'input_not_private_regular')
            raw = stream.read()
            after = os.fstat(stream.fileno())
            fields = ('st_dev','st_ino','st_mode','st_uid','st_nlink','st_size','st_mtime_ns','st_ctime_ns')
            need(all(getattr(before,k) == getattr(after,k) for k in fields), 'input_changed')
    finally:
        os.close(parent)
    need(hashlib.sha256(raw).hexdigest() == sha(expected), 'input_hash_mismatch')
    return raw

def module(path, expected):
    value = types.ModuleType('verified_'+Path(path).stem)
    value.__file__ = str(path)
    exec(compile(read_private(path, expected), str(path), 'exec'), value.__dict__)
    return value

def unique(pattern, raw, code):
    matches = re.findall(pattern, raw, re.M)
    need(len(matches) == 1, code)
    return matches[0]

def rectangles(text):
    return [tuple(map(int, row)) for row in re.findall(r'\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', text)]

def overlaps(a, b):
    return max(a[0],b[0]) < min(a[2],b[2]) and max(a[1],b[1]) < min(a[3],b[3])

def parse_state(raw, uid):
    activities, windows, displays, inputs = (raw[k] for k in ('activities','windows','displays','input'))
    records = set(re.findall(r'ActivityRecord\{([0-9a-f]+) u(\d+) ('+re.escape(PACKAGE)+r'/[A-Za-z0-9_.$]+) t(\d+)[^}]*\}', activities))
    need(records == {(ACTIVITY,'0',COMPONENT,str(TASK))}, 'qa_activity_changed_or_multiple')
    task_heads = [s.strip() for s in activities.splitlines() if '* Task{' in s
                  and (PACKAGE in s or re.search(r'#'+str(TASK)+r'\b', s))]
    need(task_heads, 'qa_task_missing')
    for head in task_heads:
        need(re.search(r'#'+str(TASK)+r'\b', head) and 'A='+str(uid)+':'+PACKAGE in head
             and re.search(r'\bU=0\b',head) and 'visible=true' in head
             and 'visibleRequested=true' in head and 'mode=freeform' in head
             and re.search(r'\bsz=1\b',head), 'qa_task_hidden_or_changed')
    start = unique(r'^([ \t]*\* Hist\s+#0: ActivityRecord\{'+ACTIVITY+r' u0 '+re.escape(COMPONENT)+r' t'+str(TASK)+r'\}[^\n]*)$', activities, 'owned_history_record_missing')
    block = activities[activities.index(start)+len(start):]
    block = re.split(r'\n[ \t]*\* (?:Hist|Task)\b',block, maxsplit=1)[0]
    need(not re.search(r'\* Hist\s+#\d+:',block), 'foreign_activity_in_task')
    need('launchedFromUid=0 launchedFromPackage=com.android.shell launchedFromFeature=null userId=0' in block
         and 'rootOfTask=true' in block and 'state=RESUMED' in block
         and 'mVisibleRequested=true' in block, 'activity_provenance_or_visibility')
    config = unique(r'^\s*mOverrideConfig=(.+)$',block,'activity_configuration_missing')
    need(re.search(r'\b464dpi\b',config) and 'mWindowingMode=freeform' in config
         and re.search(r'mBounds=Rect\(0,\s*250\s*-\s*1220,\s*2202\)',config), 'logical_configuration_changed')
    focus = unique(r'^\s*mCurrentFocus=Window\{([0-9a-f]+) u0 '+re.escape(COMPONENT)+r'\}\s*$',displays,'qa_not_current_focus')
    need(len(re.findall(r'mCurrentFocus=',displays)) == 1
         and re.findall(r'\bmDisplayRotation=ROTATION_(0|90|180|270)\b',displays) == ['0'], 'focus_or_rotation_ambiguous')
    sections = re.split(r'(?=^[ \t]*Window #\d+ Window\{)',windows,flags=re.M)[1:]
    selected = [b for b in sections if COMPONENT in b.splitlines()[0]]
    need(len(selected) == 1, 'qa_window_missing_or_multiple')
    window = selected[0]
    need(re.search(r'Window\{'+re.escape(focus)+r' u0 '+re.escape(COMPONENT)+r'\}',window.splitlines()[0]), 'focus_window_changed')
    for key in ('mHasSurface','isOnScreen','isVisible'):
        need(unique(r'\b'+key+r'=(true|false)\b',window,'window_'+key+'_unknown') == 'true', 'window_not_visible')
    need(unique(r'\bmViewVisibility=(0x[0-9a-fA-F]+|\d+)\b',window,'view_visibility_unknown') in ('0','0x0'), 'view_hidden')
    need(not re.search(r'\b(?:mDestroying|mRemoved|mAnimatingExit|isSecure|mHidden|mHiddenByPolicy)=true\b',window), 'unsafe_window_state')
    flags = unique(r'(?<!\w)fl=([^\n}]+)',window,'window_flags_unknown')
    flags = re.split(r'\s+[a-zA-Z]\w*=',flags,maxsplit=1)[0].strip()
    if re.fullmatch(r'0x[0-9a-fA-F]+',flags):
        need(int(flags,16) & (0x8|0x10|0x400|0x2000|0x20000) == 0, 'unsafe_window_flags')
    else:
        need(re.fullmatch(r'[A-Z][A-Z0-9_| ]*',flags), 'window_flags_unrecognized')
        need(not set(re.findall('[A-Z_]+',flags)) & {'NOT_FOCUSABLE','NOT_TOUCHABLE','FULLSCREEN','SECURE','ALT_FOCUSABLE_IM'}, 'unsafe_window_flags')
    lines = re.findall(r'^\s*\d+: name=.+$',inputs,re.M)
    need(lines, 'input_windows_missing')
    parsed = []
    for line in lines:
        name = unique(r'\bname=(.*?), id=',line,'input_name_unknown')
        display = int(unique(r'\bdisplayId=(\d+)',line,'input_display_unknown'))
        frame = rectangles(unique(r'\bframe=(.*?), globalScale=',line,'input_frame_unknown'))
        need(len(frame) == 1, 'input_frame_unrecognized')
        config = unique(r'\binputConfig=(.*?), miuiFlags=',line,'input_config_unknown').strip()
        region_text = unique(r'\btouchableRegion=(.*?), ownerPid=',line,'input_region_unknown')
        regions = rectangles(region_text)
        need(regions or region_text.strip() == '<empty>', 'input_region_unrecognized')
        parsed.append(dict(name=name,display=display,frame=frame[0],config=config,regions=regions,line=line))
    targets = [i for i,row in enumerate(parsed) if PACKAGE in row['name']]
    need(len(targets) == 1, 'qa_input_window_missing_or_multiple')
    index = targets[0]; target = parsed[index]; line = target['line']
    need(target['name'] == focus+' '+COMPONENT and target['display'] == 0 and target['frame'] == FRAME, 'physical_frame_or_window_changed')
    need(target['config'] in ('','TRUSTED_OVERLAY'), 'input_not_focusable_or_visible')
    need(unique(r'\bownerUid=(\d+)',line,'input_uid_unknown') == str(uid)
         and unique(r'\bownerPid=(\d+)',line,'input_pid_unknown') == str(PID), 'input_owner_changed')
    need(unique(r'\balpha=([^,]+)',line,'input_alpha_unknown') in ('1','1.0')
         and unique(r'\bglobalScale=([^,]+)',line,'input_scale_unknown') in ('1','1.0'), 'input_alpha_or_scale_changed')
    need('applicationInfo.name=ActivityRecord{'+ACTIVITY+' u0 '+COMPONENT+' t'+str(TASK)+'}' in line, 'input_activity_changed')
    need(any(r[0] <= TAP[0] < r[2] and r[1] <= TAP[1] < r[3] for r in target['regions']), 'gear_not_touchable')
    for row in parsed[:index]:
        if row['display'] == 0 and not re.search(r'\bNOT_VISIBLE\b',row['config']):
            need(not any(overlaps(r,FRAME) for r in [row['frame'],*row['regions']]), 'overlay_intersects_qa')
    return dict(task=TASK,activity=ACTIVITY,uid=uid,pid=PID,focus_window=focus,frame=list(FRAME),
                logical=list(LOGICAL),density=464,rotation=0,window_flags=flags,
                input_config=target['config'],touchable_regions=[list(r) for r in target['regions']])

def physical_quiet(raw):
    need(re.findall(r'\bmInputShown=(true|false)\b',raw['ime']) == ['false'], 'ime_not_hidden')
    audio = raw['audio']; start='RecordActivityMonitor dump time:'; end='Events log: recording activity received'
    need(audio.count(start)==audio.count(end)==1 and audio.index(start)<audio.index(end), 'recording_state_unknown')
    current=audio.split(start,1)[1].split(end,1)[0]
    need('\n' in current and not any(s.strip() for s in current.splitlines()[1:]), 'recording_active')

def validate_admission(value, attempt):
    fields={'schema','authorized','attempt_name','app_sha256','reference_sha256','boot_id',
            'not_before_wall_ms','expires_wall_ms','history_sha256'}
    need(set(value)==fields and value['schema']=='control-e4-settings-gear-admission-v1', 'admission_fields')
    need(value['authorized'] is True and value['attempt_name']==attempt, 'explicit_one_tap_admission_required')
    need(value['app_sha256']==APP and value['reference_sha256']==REFERENCE_SHA, 'admission_identity')
    need(re.fullmatch(r'[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}',value['boot_id']), 'admission_boot')
    need(all(type(value[k]) is int for k in ('not_before_wall_ms','expires_wall_ms'))
         and 0<=value['not_before_wall_ms']<value['expires_wall_ms']<=value['not_before_wall_ms']+120000, 'admission_freshness_interval')
    need(set(value['history_sha256'])==set(HISTORY_FILES), 'history_files_required')
    for digest in value['history_sha256'].values():sha(digest)

def freshness(admission, start_wall, start_mono):
    now=time.time_ns()//1000000
    elapsed=(time.monotonic_ns()-start_mono)//1000000
    need(admission['not_before_wall_ms']<=start_wall<=now<=admission['expires_wall_ms']
         and 0<=elapsed<=admission['expires_wall_ms']-start_wall, 'admission_expired')

def history_binding(raw, snapshot):
    inv, launch, owned, after, task = (strict_json(raw[n]) for n in HISTORY_FILES[:5])
    argv=inv['argv']; need(len(argv)==9, 'history_launch_argv')
    nonce=argv[4]; need(re.fullmatch('[0-9a-f]{32}',nonce), 'history_nonce')
    need(argv==['/system/bin/app_process','/system/bin','ControlFloatingLaunch','launch',nonce,*map(str,LOGICAL)]
         and inv['app_sha256']==APP and inv['helper_sha256']==JAR_SHA
         and inv['source']==SOURCE and inv['library']==LIBRARY, 'history_source_or_command')
    result=strict_json(launch['stdout'])
    need(launch['exit_code']==0 and not launch['stderr'] and result['uid']==0
         and result['mode']=='launch' and result['nonce']==nonce and result['start_result']==0
         and result['display']==0 and result['windowing_mode']==5
         and result['bounds']==' '.join(map(str,LOGICAL)), 'history_launch_outcome')
    need(owned==dict(record_id=ACTIVITY,user=0,component=COMPONENT,task_id=TASK,
                    root_of_task=True,launcher_uid=0,launcher_package='com.android.shell'), 'history_owner')
    need(after['boot_id']==snapshot['boot_id'] and after['qa']['apk_sha256']==APP
         and after['qa']['uid']==snapshot['qa']['uid'] and after['qa']['processes']==snapshot['qa']['processes']
         and len(snapshot['qa']['processes'])==1 and snapshot['qa']['processes'][0]['pid']==PID
         and 'start_ticks' in snapshot['qa']['processes'][0], 'history_process_or_boot_changed')
    need(task['id']==TASK, 'history_task')
    state=parse_state(dict(activities=task['block'],windows=raw['windows.txt'].decode(),
                          displays=raw['displays.txt'].decode(),input=raw['input.txt'].decode()),snapshot['qa']['uid'])
    return dict(nonce=nonce,state=state,process=snapshot['qa']['processes'][0],uid=snapshot['qa']['uid'])

def rgb_crop(raw):
    from PIL import Image
    image=Image.open(io.BytesIO(raw))
    need(image.format=='PNG' and getattr(image,'n_frames',1)==1, 'png_required')
    image.load()
    need(image.width>=FRAME[2] and image.height>=FRAME[3], 'screenshot_too_small')
    return image.size,image.convert('RGB').crop(FRAME).tobytes()

def compare_pixels(reference, fresh):
    size,pixels=rgb_crop(fresh)
    need(size==reference[0], 'screenshot_size_changed')
    need(pixels==reference[1], 'qa_crop_pixel_changed')
    return dict(frame=list(FRAME),rgb_sha256=hashlib.sha256(pixels).hexdigest(),pixels_equal=True)

def one_tap(history_state, reference, observe, capture, dispatch, fresh, save):
    before=observe(); need(before==history_state, 'owned_home_changed')
    save('guard-before.json',before)
    final=observe(); need(final==before, 'focus_or_owned_window_changed')
    save('guard-final.json',final)
    fresh()
    png=capture('before')
    try:
        pixels=compare_pixels(reference,png)
    except Hold as error:
        save('pixel-guard-rejection.json',dict(reason=str(error),input_dispatched=False))
        raise
    # No further device observation, hash read, file creation or receipt write here.
    fresh()
    code=dispatch()
    save('pixel-guard.json',pixels)
    return code

def main(argv=None):
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--private-io',required=True,type=Path)
    parser.add_argument('--admission',required=True,type=Path)
    parser.add_argument('--admission-sha256',required=True)
    parser.add_argument('--attempt-dir',required=True,type=Path)
    args=parser.parse_args(argv)
    os.umask(0o077)
    fd=None; io_mod=None; phase='not_submitted'; tap_code=None; errors=[]; artifacts={}
    children={}; reserved=[]
    def safe_error(error):return str(error) if isinstance(error,Hold) else type(error).__name__
    try:
        need(os.geteuid()==0 and Path('/system/bin/input').is_file(), 'android_root_required')
        need(args.private_io.parent==args.admission.parent==BASE, 'staged_direct_inputs_required')
        io_mod=module(args.private_io,IO_SHA); q=module(BASE/'qa_recovery.py',Q_SHA)
        need(args.attempt_dir.parent==BASE and re.fullmatch(r'final-e4-settings-gear-[A-Za-z0-9_-]+',args.attempt_dir.name), 'fresh_attempt_name')
        admission=strict_json(read_private(args.admission,args.admission_sha256))
        validate_admission(admission,args.attempt_dir.name)
        start_wall=time.time_ns()//1000000; start_mono=time.monotonic_ns()
        fresh=lambda:freshness(admission,start_wall,start_mono)
        fresh()
        parent=io_mod.open_directory(BASE)
        try:
            io_mod.private_directory(parent)
            os.mkdir(args.attempt_dir.name,0o700,dir_fd=parent);os.fsync(parent)
            fd=os.open(args.attempt_dir.name,os.O_RDONLY|os.O_DIRECTORY|io_mod.FLAGS,dir_fd=parent)
            io_mod.private_directory(fd)
        finally:os.close(parent)
        save=lambda name,value:io_mod.save(fd,name,value)
        save('admission.json',admission)
        reference_bytes=read_private(REFERENCE,REFERENCE_SHA)
        reference=rgb_crop(reference_bytes)
        history={name:read_private(HISTORY/name,admission['history_sha256'][name]) for name in HISTORY_FILES}
        before=q.snapshot(APP); save('public-before.json',before)
        need(before['boot_id']==admission['boot_id'] and not before['qa_service']['present']
             and not q.port_scope(before,{18765,18766}), 'boot_or_qa_service_changed')
        bound=history_binding(history,before);save('history-binding.json',bound)
        env=dict(os.environ)
        env.pop('LD_LIBRARY_PATH',None);env.pop('LD_PRELOAD',None)
        # Reserve every action output before the last metadata/capture guard.
        streams={}
        for name in ('before.png','before.stderr','tap.stdout','tap.stderr','after.png','after.stderr'):
            streams[name]=io_mod.output(fd,name);reserved.append(streams[name])
        save('tap-intent.json',dict(argv=TAP_ARGV,reference_sha256=REFERENCE_SHA,
             dispatch_state='prepared_only_not_proof_of_submission',settings_verified=False))
        def child(name,command,out,err):
            children[name]=dict(submission='unknown',exit_code=None,pid=None)
            proc=subprocess.Popen(command,env=env,stdin=subprocess.DEVNULL,stdout=out,stderr=err)
            children[name]['pid']=proc.pid
            code=proc.wait()  # No timeout or implicit context-manager kill.
            children[name].update(submission='known',exit_code=code)
            out.flush();err.flush();os.fsync(out.fileno());os.fsync(err.fileno())
            return code
        def capture(label):
            name=label+'.png'
            code=child(label+'-capture',['/system/bin/screencap','-p'],streams[name],streams[label+'.stderr'])
            need(code==0, 'capture_failed')
            png=(args.attempt_dir/name).read_bytes()
            artifacts[name]=dict(bytes=len(png),sha256=hashlib.sha256(png).hexdigest())
            return png
        def observe():
            fresh()
            uid=q.package_uid(q.command('/system/bin/cmd','package','list','packages','-U','--user','0',PACKAGE),PACKAGE)
            need(uid==bound['uid'], 'qa_uid_changed')
            need(q.command('/system/bin/pidof',PACKAGE).split()==[str(PID)], 'qa_pid_changed')
            need(q.process_identity(PID,uid)==bound['process'], 'qa_process_changed')
            raw={name:q.command('/system/bin/dumpsys',*command) for name,command in (
                ('activities',('activity','activities')),('windows',('window','windows')),
                ('displays',('window','displays')),('input',('input',)),('audio',('audio',)),('ime',('input_method',)))}
            physical_quiet(raw)
            state=parse_state(raw,uid)
            fresh()
            return state
        def dispatch():
            nonlocal phase,tap_code
            phase='unknown'  # Popen failure may still be an uncertain submission; never retry.
            tap_code=child('tap',TAP_ARGV,streams['tap.stdout'],streams['tap.stderr'])
            phase='known'
            return tap_code
        tap_code=one_tap(bound['state'],reference,observe,capture,dispatch,fresh,save)
    except BaseException as error:
        errors.append(safe_error(error))
    if phase!='not_submitted':
        try:
            capture('after')
            save('public-after.json',q.snapshot(APP))
        except BaseException as error:errors.append('after_'+safe_error(error))
    for stream in reserved:
        try:stream.close()
        except BaseException as error:errors.append('close_'+safe_error(error))
    if fd is not None:
        for name in ('before.png','before.stderr','tap.stdout','tap.stderr','after.png','after.stderr'):
            path=args.attempt_dir/name
            if path.exists():
                try:
                    artifacts[name]=dict(q.digest_file(path,uid=0),mode=oct(stat.S_IMODE(path.stat().st_mode)))
                except BaseException as error:errors.append('artifact_'+safe_error(error))
    unknown=phase=='unknown' or any(row['submission']=='unknown' for row in children.values())
    status=3 if unknown else 2 if phase=='not_submitted' else 1 if tap_code!=0 or errors else 0
    summary=dict(exit_code=status,tap_submission=phase,tap_exit_code=tap_code,unknown_outcome=unknown,errors=errors,
        children=children,artifacts=artifacts,settings_verified=False,test_pass_claimed=False,
        manual_review_required=True,root_reconciliation_required=unknown or phase!='not_submitted',
        scope='One normal gear tap only. Command completion is not Settings acceptance; inspect private after image.')
    if fd is not None:
        try:io_mod.save(fd,'receipt.json',summary)
        except BaseException:
            status=3;summary.update(exit_code=3,evidence_retention_failed=True,root_reconciliation_required=True)
        finally:os.close(fd)
    print(json.dumps(summary))
    return status

if __name__=='__main__':
    raise SystemExit(main())
