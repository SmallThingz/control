from pathlib import Path
import importlib.util, hashlib, json, os, re, types

BASE=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
os.umask(0o077)
def module(name,path,sha):
    raw=path.read_bytes()
    assert hashlib.sha256(raw).hexdigest()==sha
    result=types.ModuleType(name); result.__file__=str(path)
    exec(compile(raw,str(path),'exec'),result.__dict__)
    return result
m=module('launch',BASE/'launch-floating-usb-6ef7fbb5.py','6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71')
e=module('engine',BASE/'usb-stage-install-f6f85f45.py','f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6')
a=m.Adb();a.admit();reader=m.Reader(a);b=e.Adb()
raw=m.collect(reader); focus=m.focus(m.display_zero(raw['displays']))
assert focus==dict(window='17ce62a',activity='182488293',component=m.COMPONENT,task=37023,user=0)
records=m.activity_records(raw['activities'])
owned=('182488293',0,m.COMPONENT,37023)
assert [x for x in records if x[3]==37023 or x[2].split('/')[0]==m.QA]==[owned]
block=m.activity_block(raw['activities'],'182488293')
for token in ('mBounds=Rect(40, 300 - 1040, 1900)','421dpi','mWindowingMode=freeform','rootOfTask=true','launchedFromUid=2000 launchedFromPackage=com.android.shell','mVisibleRequested=true'):
    assert token in block, token
heads=[line.strip() for line in raw['activities'].splitlines() if re.match(r'\s*\* Task\{[^\n}]*#37023\b',line)]
assert heads and all('A=11519:'+m.QA in h and 'U=0' in h and 'sz=1' in h and 'mode=freeform' in h and 'visible=true' in h for h in heads)
m.quiet(raw['audio'],raw['ime']);m.keyguard(raw['policy']);assert not m.instrumentation(raw['processes'])['active_section_present']
before=e.public_sample(b); target=e.package_identity(b,e.QA)
assert target['uid']==11519 and target['apk']['sha256']==m.APP
e.PRODUCTION=e.QA
services,collection=e.filtered_dump(b,['/system/bin/dumpsys','activity','services',e.QA],'services')
assert e.service_sample(services)==[]
e.PRODUCTION='app.smallthingz.control'
state=BASE/'owned-task37023-close-01';state.mkdir(mode=0o700)
e.save(state,'before-public.json',before);e.save(state,'before-projection.json',m.qa_projection(raw))
e.save(state,'before-target.json',target)
e.save(state,'unknown.json',dict(command='/system/bin/am stack remove 37023',outcome='unknown',retry_allowed=False,focus=focus,service_collection=collection))
v=a.shell('/system/bin/am stack remove 37023')
e.save(state,'terminal.json',dict(exit_code=v['exit_code'],stdout=v['stdout'].decode(),stderr=v['stderr'].decode()))
assert v['exit_code']==0 and not v['stderr']
after=m.collect(reader);post=e.public_sample(b);newtarget=e.package_identity(b,e.QA)
projection=m.qa_projection(after)
e.save(state,'after-projection.json',projection);e.save(state,'after-public.json',post);e.save(state,'after-target.json',newtarget)
assert not any(projection[k] for k in ('qa_reference_lines','qa_activity_details','qa_task_headers','qa_windows','qa_input'))
assert not m.instrumentation(after['processes'])['active_section_present']
assert not any(x[3]==37023 or x[2].split('/')[0]==m.QA for x in m.activity_records(after['activities']))
assert all(e.unchanged(before,post).values()) and target==newtarget
external_before=sorted(x for x in records if x!=owned)
external_after=sorted(m.activity_records(after['activities']))
assert external_before==external_after
m.quiet(after['audio'],after['ime']);m.keyguard(after['policy'])
ime=[x.strip() for x in after['ime'].splitlines() if re.search(r'\bm(?:CurMethodId|SelectedMethodId|InputShown)=',x)]
receipt=dict(schema='control-root-owned-task-closure-v1',status='exact_owned_task_closed',task=37023,device=post['device'],target=newtarget,production_public_samples_equal=True,external_activity_records_equal=True,external_activity_record_count=len(external_after),primary_focus=m.focus(m.display_zero(after['displays'])),ime=ime,remaining_qa_tasks_windows=False,qa_service_was_inactive=True,unknown_receipt_preserved=True)
e.save(state,'closed.json',receipt)
print(json.dumps(receipt))
