"""Open 3c16 normal Settings after actual Home wide-fit observation."""
import hashlib,json,os,re,subprocess,types
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
def load(name,sha):
    p=B/'code'/name; data=p.read_bytes()
    assert hashlib.sha256(data).hexdigest()==sha
    m=types.ModuleType(name);m.__file__=str(p);exec(compile(data,str(p),'exec'),m.__dict__)
    return m
m=load('update-qa3c16-once-519747b8.py','519747b80e094e48d1f8a2408a4643e04c0f0881f25b618489499dc9fd9494bd')
g=load('continuation_guard_30c01d8b.py','30c01d8b74d66ec2d95101465505072c477fae040128e3199866683eff798ff4')
os.umask(0o077);rt=m.Runtime();c=rt.c
rt.out=B/'cm-qa3c16-settings-open-02';rt.out.mkdir(mode=0o700);rt.sample=0
origin=B/'cm-qa3c16-normal-open-01';ref=B/'cm-qa3c16-owned8886-resize-01'
launch=json.loads((origin/'launch-terminal.json').read_text());dispatch=json.loads((origin/'dispatch-admission.json').read_text())
binding=json.loads((ref/'binding.json').read_text());core=(B/'code/launch_owned_cm_wide_91adffd3.py').read_bytes()
expected=json.loads((ref/'current-owned.json').read_text());reference=json.loads((B/'cm-qa3c16-owned8886-resize-01/raw-2.json').read_text())
def front(raw):
 rows=re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
 ids=[i for i,r in enumerate(rows) if r.split(', id=',1)[0]=='cff429c '+c.COMPONENT]
 c.need(len(ids)==1,'main_window_ambiguous');return rows[:ids[0]+1]
def observe(snapshot):
 rt.collect();raw=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text())
 current=g.observe(core,raw,snapshot,binding,launch,dispatch)
 c.need(all(current[k]==expected[k] for k in ('focus','input','logical_bounds','display0_transform')),'current_owned_geometry_changed')
 c.need(front(raw)==front(reference),'current_front_changed')
 return current
result=dict(status='held',tap_attempted=False,action='Open normal Settings to inspect 3c16 Settings before Provider/Theme padding regression',original_direct07_passed=False)
try:
 snapshot=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',snapshot)
 first=observe(snapshot)
 fresh_xml=rt.out/'pre-input-hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(fresh_xml)],capture_output=True);c.save(rt.out,'pre-hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=fresh_xml.exists()))
 c.need(u.returncode==0 and fresh_xml.exists(),'current_hierarchy_unavailable')
 import xml.etree.ElementTree as ET
 nodes=list(ET.fromstring(fresh_xml.read_bytes()).iter('node'))
 c.need(sum(n.get('content-desc')=='Settings' and n.get('enabled')=='true' for n in nodes)==1,'normal_home_settings_not_unique')
 c.need(any(n.get('content-desc')=='Start' and n.get('enabled')=='true' for n in nodes),'home_start_not_observed')
 second=observe(snapshot)
 c.need(first['focus']==second['focus'] and first['input']==second['input'],'fresh_input_changed')
 review=dict(input_sha256=second['input_sha256'],window='cff429c',point=[1080,484],unobscured=True,visual_evidence_sha256='700d4c292058e2460a9eccc034ea58395ddd4a66bdac4349ac1d083dce50d7d5',basis='Operator viewed 3c16 Home PNG: Home Settings gear at1080,484 fully visible in settled physical PNG; logical XML bounds are clipped and NOT used as coordinates; fresh exact hierarchy and current front/frame/focus unchanged')
 plan=g.input_point(second,1080,484,review);c.save(rt.out,'dispatch-admission.json',second);c.save(rt.out,'point-review.json',review);c.save(rt.out,'tap-unknown.json',plan)
 result['tap_attempted']=True
 r=subprocess.run(plan['argv'],capture_output=True);terminal=dict(argv=plan['argv'],exit_code=r.returncode,stdout=r.stdout.decode(),stderr=r.stderr.decode());c.save(rt.out,'tap-terminal.json',terminal)
 c.need(r.returncode==0 and not r.stderr,'tap_terminal_unknown')
 current=observe(snapshot);c.save(rt.out,'post-input-owned.json',current)
 xml=rt.out/'hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(xml)],capture_output=True);c.save(rt.out,'hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=xml.exists()))
 current=observe(snapshot);c.save(rt.out,'settled-owned.json',current)
 screen=rt.out/'screen-private.png';rt.original.command('/system/bin/screencap','-p',str(screen));data=screen.read_bytes()
 result.update(status='normal_settings_open_terminal_observed',terminal=terminal,screenshot=dict(path=str(screen),sha256=hashlib.sha256(data).hexdigest(),bytes=len(data)),hierarchy=dict(path=str(xml),exists=xml.exists(),sha256=hashlib.sha256(xml.read_bytes()).hexdigest() if xml.exists() else None),visual_settings_acceptance=False)
except Exception as e:
 result.update(status='held_after_tap' if result['tap_attempted'] else 'held_before_tap',reason=str(e) if isinstance(e,(c.Hold,m.Hold,ValueError)) else type(e).__name__)
finally:
 c.save(rt.out,'result.json',result);print(json.dumps(result,sort_keys=True),flush=True)
raise SystemExit(0 if result['status']=='normal_settings_open_terminal_observed' else 1)
