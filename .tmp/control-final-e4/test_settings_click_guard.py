#!/usr/bin/env python3
# Synthetic dump/pixel/dispatch tests only; no Android or phone pixels.
import argparse
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import types
import unittest
from PIL import Image

HERE=Path(__file__).resolve().parent
DRIVER=HERE/'settings-click-guard.py'
m=types.ModuleType('settings_guard_test_target')
exec(compile(DRIVER.read_bytes(),str(DRIVER),'exec'),m.__dict__)
P=m.PACKAGE;C=m.COMPONENT;UID=12345
BASE={
 'activities':f'''ACTIVITY MANAGER ACTIVITIES
  * Task{{abc #8831 type=standard A={UID}:{P} U=0 visible=true visibleRequested=true mode=freeform translucent=true sz=1}}
    * Hist  #0: ActivityRecord{{167045163 u0 {C} t8831}}
      launchedFromUid=0 launchedFromPackage=com.android.shell launchedFromFeature=null userId=0
      rootOfTask=true state=RESUMED mVisibleRequested=true
      mOverrideConfig={{1.0 464dpi mBounds=Rect(0, 250 - 1220, 2202) mWindowingMode=freeform}}
''',
 'windows':f'''WINDOW MANAGER WINDOWS

  Window #1 Window{{abc123 u0 {C}}}:
    mAttrs={{(0,0)(fillxfill) fl=LAYOUT_IN_SCREEN HARDWARE_ACCELERATED}}
    mHasSurface=true mViewVisibility=0x0
    isOnScreen=true
    isVisible=true
''',
 'displays':f'''WINDOW MANAGER DISPLAY CONTENTS
 mCurrentFocus=Window{{abc123 u0 {C}}}
 mDisplayRotation=ROTATION_0
''',
 'input':f'''Input Dispatcher State:
 Windows:
  0: name=status, id=1, displayId=0, inputConfig=NOT_FOCUSABLE, miuiFlags=0x0, alpha=1, frame=[0,0][1220,100], globalScale=1, touchableRegion=[0,0][1220,100], ownerPid=1, ownerUid=1000
  1: name=abc123 {C}, id=2, displayId=0, inputConfig=TRUSTED_OVERLAY, miuiFlags=0x0, alpha=1, frame=[0,250][854,1616], globalScale=1, applicationInfo.name=ActivityRecord{{167045163 u0 {C} t8831}}, applicationInfo.token=synthetic, touchableRegion=[-31,219][886,1648], ownerPid=17791, ownerUid={UID}, token=synthetic
''',
 'audio':'RecordActivityMonitor dump time: synthetic\n\nEvents log: recording activity received\n',
 'ime':'mInputShown=false\n',
}

def png(change=None):
    image=Image.new('RGB',(1220,2400),(32,48,64))
    if change:image.putpixel(change,(33,48,64))
    data=io.BytesIO();image.save(data,format='PNG');return data.getvalue()

REFERENCE=png();EXPECTED=m.parse_state(BASE,UID);RECORDS=[]
CASES=[
 ('matching',None,None,None,1),
 ('pixel_changed_far_from_gear',None,None,(1,1615),0),
 ('outside_crop_change',None,None,(1000,2000),1),
 ('geometry','input',('frame=[0,250][854,1616]','frame=[1,250][855,1616]'),None,0),
 ('hidden','activities',('visible=true','visible=false'),None,0),
 ('fullscreen','activities',('mode=freeform','mode=fullscreen'),None,0),
 ('foreign_activity','activities',(f'ActivityRecord{{167045163 u0 {C} t8831}}',f'ActivityRecord{{167045163 u0 {P}/ForeignActivity t8831}}'),None,0),
 ('foreign_launcher','activities',('launchedFromUid=0 launchedFromPackage=com.android.shell','launchedFromUid=10158 launchedFromPackage=com.miui.home'),None,0),
 ('not_focusable','input',('inputConfig=TRUSTED_OVERLAY','inputConfig=TRUSTED_OVERLAY|NOT_FOCUSABLE'),None,0),
 ('secure','windows',('fl=LAYOUT_IN_SCREEN','fl=SECURE LAYOUT_IN_SCREEN'),None,0),
 ('overlay','input',('[0,0][1220,100]','[0,0][1220,600]'),None,0),
 ('foreign_focus','displays',(C,'other/.Activity'),None,0),
 ('recording','audio',('synthetic\n\n','synthetic\n active recording\n'),None,0),
 ('ime','ime',('mInputShown=false','mInputShown=true'),None,0),
 ('late_focus_change',None,None,None,0),
 ('expired_after_capture',None,None,None,0),
 ('ambiguous_dispatch',None,None,None,1),
]
class GuardTests(unittest.TestCase):
    def test_history_nonce_and_process_continuity(self):
        nonce='a'*32
        snapshot=dict(boot_id='synthetic-boot',qa=dict(apk_sha256=m.APP,uid=UID,processes=[dict(pid=17791,start_ticks=900)]))
        history={
          'invocation.json':dict(argv=['/system/bin/app_process','/system/bin','ControlFloatingLaunch','launch',nonce,'0','250','1220','2202'],app_sha256=m.APP,helper_sha256=m.JAR_SHA,source=m.SOURCE,library=m.LIBRARY),
          'launch.json':dict(exit_code=0,stderr='',stdout=json.dumps(dict(uid=0,mode='launch',nonce=nonce,start_result=0,display=0,windowing_mode=5,bounds='0 250 1220 2202'))),
          'owned-activity.json':dict(record_id=m.ACTIVITY,user=0,component=C,task_id=8831,root_of_task=True,launcher_uid=0,launcher_package='com.android.shell'),
          'after.json':snapshot,'new-task.json':dict(id=8831,block=BASE['activities']),
        }
        raw={name:json.dumps(value).encode() for name,value in history.items()}
        raw.update({name+'.txt':BASE[key].encode() for name,key in [('windows','windows'),('displays','displays'),('input','input')]})
        self.assertEqual(m.history_binding(raw,snapshot)['uid'],UID)
        changed=copy.deepcopy(raw)
        result=json.loads(history['launch.json']['stdout']);result['nonce']='b'*32
        changed['launch.json']=json.dumps(dict(history['launch.json'],stdout=json.dumps(result))).encode()
        with self.assertRaisesRegex(m.Hold,'history_launch_outcome'):m.history_binding(changed,snapshot)
        changed_snapshot=copy.deepcopy(snapshot);changed_snapshot['qa']['processes'][0]['start_ticks']=901
        with self.assertRaisesRegex(m.Hold,'history_process_or_boot_changed'):m.history_binding(raw,changed_snapshot)

    def test_explicit_admission_and_120_second_boundary(self):
        value=dict(schema='control-e4-settings-gear-admission-v1',authorized=True,attempt_name='synthetic',app_sha256=m.APP,reference_sha256=m.REFERENCE_SHA,
          boot_id='12345678-1234-1234-1234-123456789abc',not_before_wall_ms=1,expires_wall_ms=120001,history_sha256={name:'a'*64 for name in m.HISTORY_FILES})
        m.validate_admission(value,'synthetic')
        for bad in [dict(value,authorized=None),dict(value,expires_wall_ms=120002),dict(value,history_sha256={})]:
            with self.assertRaises(m.Hold):m.validate_admission(bad,'synthetic')

def case_test(case):
    def test(self):
        name,key,replace,change,expected=case
        raw=copy.deepcopy(BASE);events=[];saved={};calls=0;fresh_count=0
        if key:raw[key]=raw[key].replace(*replace)
        def observe():
            nonlocal calls
            value=copy.deepcopy(raw)
            if name=='late_focus_change' and calls:value['displays']=value['displays'].replace(C,'other/.Activity')
            calls+=1;events.append('observe');m.physical_quiet(value)
            return m.parse_state(value,UID)
        def capture(label):events.append('capture:'+label);return png(change)
        def dispatch():
            events.append('tap:'+str(m.TAP_ARGV))
            if name=='ambiguous_dispatch':raise OSError('synthetic uncertain submission')
            return 0
        def fresh():
            nonlocal fresh_count
            fresh_count+=1;events.append('freshness')
            if name=='expired_after_capture' and fresh_count==2:raise m.Hold('admission_expired')
        error=None;code=None
        try:code=m.one_tap(EXPECTED,m.rgb_crop(REFERENCE),observe,capture,dispatch,fresh,lambda n,v:saved.setdefault(n,v))
        except Exception as e:error=type(e).__name__+': '+str(e)
        count=sum(e.startswith('tap:') for e in events)
        RECORDS.append(dict(name=name,events=events,receipts=saved,error=error,command_exit=code,tap_count=count))
        self.assertEqual(count,expected)
        if expected==0:self.assertIsNotNone(error)
        elif name!='ambiguous_dispatch':
            self.assertIsNone(error);self.assertEqual(code,0)
            self.assertEqual(events[-3:],['capture:before','freshness','tap:'+str(m.TAP_ARGV)])
        if name=='pixel_changed_far_from_gear':self.assertIn('qa_crop_pixel_changed',error)
        if name=='expired_after_capture':self.assertIn('capture:before',events)
        if name=='ambiguous_dispatch':self.assertIn('OSError',error)
    return test
for case in CASES:setattr(GuardTests,'test_'+case[0],case_test(case))

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args();os.umask(0o077);args.output.mkdir(mode=0o700)
    with (args.output/'synthetic-dumps.json').open('x') as f:json.dump(BASE,f,indent=2);f.write('\n')
    with (args.output/'synthetic-reference.png').open('xb') as f:f.write(REFERENCE)
    with (args.output/'synthetic-pixel-change.png').open('xb') as f:f.write(png((1,1615)))
    log=io.StringIO();result=unittest.TextTestRunner(stream=log,verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(GuardTests))
    with (args.output/'unittest.log').open('x') as f:f.write(log.getvalue())
    report=dict(result='PASS' if result.wasSuccessful() else 'FAIL',tests=result.testsRun,failures=len(result.failures),errors=len(result.errors),
                driver_sha256=hashlib.sha256(DRIVER.read_bytes()).hexdigest(),harness_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                synthetic_only=True,phone_reference_read=False,scenarios=RECORDS)
    with (args.output/'report.json').open('x') as f:json.dump(report,f,indent=2);f.write('\n')
    print(json.dumps({k:v for k,v in report.items() if k!='scenarios'}))
    return 0 if result.wasSuccessful() else 1

if __name__=='__main__':raise SystemExit(main())
