"""One normal Back warning on the owned Settings task; no discard or relaunch."""
import hashlib,json,os,re,subprocess,types
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
def load(name,sha):
    p=B/'code'/name; data=p.read_bytes()
    assert hashlib.sha256(data).hexdigest()==sha
    m=types.ModuleType(name);m.__file__=str(p);exec(compile(data,str(p),'exec'),m.__dict__)
    return m
m=load('update-qa903-once-67d4fe00.py','67d4fe00c4ca981794ce0918d982d8bcfde88e0026a8c8c8c781da520e08dd42')
g=load('continuation_guard_30c01d8b.py','30c01d8b74d66ec2d95101465505072c477fae040128e3199866683eff798ff4')
os.umask(0o077);rt=m.Runtime();c=rt.c
rt.out=B/'cm-qa903-back-draft-warning-01';rt.out.mkdir(mode=0o700);rt.sample=0
origin=B/'cm-qa903-normal-open-03';ref=B/'cm-qa903-owned8866-resize-02'
launch=json.loads((origin/'launch-terminal.json').read_text());dispatch=json.loads((origin/'dispatch-admission.json').read_text())
binding=json.loads((ref/'binding.json').read_text());core=(B/'code/launch_owned_cm_wide_91adffd3.py').read_bytes()
expected=json.loads((ref/'current-owned.json').read_text());reference=json.loads((B/'cm-qa903-settings-scroll-03/raw-3.json').read_text())
def front(raw):
 rows=re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
 ids=[i for i,r in enumerate(rows) if r.split(', id=',1)[0]=='1774870 '+c.COMPONENT]
 c.need(len(ids)==1,'main_window_ambiguous');return rows[:ids[0]+1]
def observe(snapshot):
 rt.collect();raw=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text())
 current=g.observe(core,raw,snapshot,binding,launch,dispatch)
 c.need(all(current[k]==expected[k] for k in ('focus','input','logical_bounds','display0_transform')),'current_owned_geometry_changed')
 c.need(front(raw)==front(reference),'current_front_changed')
 return current
result=dict(status='held',key_attempted=False,action='One normal Back with pending draft; no second Back',original_direct07_passed=False)
try:
 snapshot=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',snapshot)
 first=observe(snapshot)
 fresh_xml=rt.out/'pre-input-hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(fresh_xml)],capture_output=True);c.save(rt.out,'pre-hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=fresh_xml.exists()))
 c.need(u.returncode==0 and fresh_xml.exists() and hashlib.sha256(fresh_xml.read_bytes()).hexdigest()=='0e817993292925c2186d94a864e913b4c3dfd318a66885a9114e38d2a2d3061e','current_settings_hierarchy_changed')
 second=observe(snapshot)
 c.need(first['focus']==second['focus'] and first['input']==second['input'],'fresh_input_changed')
 plan=dict(argv=['/system/bin/input','-d','0','keyevent','4'],action='one Back only');c.save(rt.out,'dispatch-admission.json',second);c.save(rt.out,'key-unknown.json',plan)
 result['key_attempted']=True
 r=subprocess.run(plan['argv'],capture_output=True);terminal=dict(argv=plan['argv'],exit_code=r.returncode,stdout=r.stdout.decode(),stderr=r.stderr.decode());c.save(rt.out,'key-terminal.json',terminal)
 c.need(r.returncode==0 and not r.stderr,'key_terminal_unknown')
 immediate=rt.out/'immediate-screen-private.png';rt.original.command('/system/bin/screencap','-p',str(immediate));immediate_data=immediate.read_bytes()
 current=observe(snapshot);c.save(rt.out,'post-input-owned.json',current)
 xml=rt.out/'hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(xml)],capture_output=True);c.save(rt.out,'hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=xml.exists()))
 current=observe(snapshot);c.save(rt.out,'settled-owned.json',current)
 import xml.etree.ElementTree as ET
 before_nodes=list(ET.fromstring(fresh_xml.read_bytes()).iter('node'));after_nodes=list(ET.fromstring(xml.read_bytes()).iter('node'))
 def form(nodes):
  return dict(cloudflare=[n.get('selected') for n in nodes if n.get('text')=='Cloudflare' and n.get('class')=='android.widget.RadioButton'],editors=[{k:n.get(k) for k in ('text','content-desc','resource-id','password','enabled')} for n in nodes if n.get('class')=='android.widget.EditText'])
 before_form,after_form=form(before_nodes),form(after_nodes)
 c.need(before_form==after_form and after_form['cloudflare']==['true'],'current_form_changed')
 warning='Unsaved changes. Press Back again to discard them and leave.'
 warning_observed=any(warning in n.get(k,'') for n in after_nodes for k in ('text','content-desc'))
 c.save(rt.out,'form-preservation.json',dict(equal=True,cloudflare_selected=True,form_before_sha256=g.digest(before_form),form_after_sha256=g.digest(after_form),warning_text_observed=warning_observed))
 screen=rt.out/'screen-private.png';rt.original.command('/system/bin/screencap','-p',str(screen));data=screen.read_bytes()
 result.update(status='normal_back_warning_terminal_observed',terminal=terminal,screenshot=dict(path=str(screen),sha256=hashlib.sha256(data).hexdigest(),bytes=len(data)),hierarchy=dict(path=str(xml),exists=xml.exists(),sha256=hashlib.sha256(xml.read_bytes()).hexdigest() if xml.exists() else None),visual_settings_acceptance=False,form_preserved=True,warning_text_observed=warning_observed,immediate_screenshot=dict(path=str(immediate),sha256=hashlib.sha256(immediate_data).hexdigest(),bytes=len(immediate_data)))
except Exception as e:
 result.update(status='held_after_key' if result['key_attempted'] else 'held_before_key',reason=str(e) if isinstance(e,(c.Hold,m.Hold,ValueError)) else type(e).__name__)
finally:
 c.save(rt.out,'result.json',result);print(json.dumps(result,sort_keys=True),flush=True)
raise SystemExit(0 if result['status']=='normal_back_warning_terminal_observed' else 1)
