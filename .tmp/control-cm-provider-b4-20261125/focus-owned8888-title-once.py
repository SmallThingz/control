"""One normal visible QA title tap after peer actual input handback."""
import hashlib,json,os,re,subprocess,types
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
def load(name,sha):
 p=B/'code'/name;b=p.read_bytes();assert hashlib.sha256(b).hexdigest()==sha
 m=types.ModuleType(name);m.__file__=str(p);exec(compile(b,str(p),'exec'),m.__dict__);return m
m=load('update-qab4-once-34140202.py','34140202b0d2af0252acd44cc021d409c1982cda3a4b7ccc184b3f819180da8a')
g=load('continuation_guard_30c01d8b.py','30c01d8b74d66ec2d95101465505072c477fae040128e3199866683eff798ff4')
os.umask(0o077);rt=m.Runtime();c=rt.c;rt.out=B/'cm-qab4-focus-owned8888-title-01';rt.out.mkdir(mode=0o700);rt.sample=0
reference=json.loads((B/'cm-qab4-undo2-readonly-reconcile-01/raw-0.json').read_text());refview=c.projection(reference)
origin=B/'cm-qab4-normal-open-01';launch=json.loads((origin/'launch-terminal.json').read_text());dispatch=json.loads((origin/'dispatch-admission.json').read_text())
binding=json.loads((B/'cm-qab4-owned8888-resize-01/binding.json').read_text());core=(B/'code/launch_owned_cm_wide_91adffd3.py').read_bytes()
def front(raw):
 rows=re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
 ids=[i for i,row in enumerate(rows) if row.split(', id=',1)[0]=='a166890 '+c.COMPONENT]
 c.need(len(ids)==1,'exact_main_window_unknown');return rows[:ids[0]+1]
def sample(snapshot):
 view=rt.collect();raw=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text())
 c.need(view['focus']==refview['focus'] and view['input']==refview['input'],'current_background_input_changed')
 c.need(view['focus']['rotation']==0 and g.display0_transform(raw['input'])==[1.,0.,0.,0.,1.,0.,0.,0.,1.],'display_transform_changed')
 c.need(front(raw)==front(reference),'current_front_changed')
 a=view['activities'].get('164281521');t=view['tasks'].get('8888')
 c.need(a and t and t['token']=='85a8d04' and t['display']==0 and t['mode']=='freeform' and t['affinity']==['10716:'+c.QA],'owned_task_changed')
 c.need(a['task']=='8888' and a['component']==c.COMPONENT and a['root'] and a['root_caller'] and a['flags'] and a['bounds']==[64,350,1624,1570],'owned_activity_changed')
 row=front(raw)[-1]
 c.need('NOT_VISIBLE' not in row and 'NOT_FOCUSABLE' not in row and 'ownerUid=10716,' in row and 'ownerPid=28021,' in row and 'frame=[64,350][1156,1204]' in row,'current_owned_window_changed')
 c.need(snapshot['qa']['uid']==10716 and any(p['pid']==28021 and not p.get('exited_during_sample') for p in snapshot['qa']['processes']),'owned_process_changed')
 return view,raw
result=dict(status='held',tap_attempted=False,action='Focus existing visible QA blank Settings title; no semantic control',original_direct07_passed=False)
try:
 snap=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',snap);first,raw=sample(snap);second,raw2=sample(snap)
 c.need(first['focus']==second['focus'] and first['input']==second['input'],'fresh_input_changed')
 c.need(rt.identity()==dict(device='amethyst',boot_id=m.BOOT),'device_changed')
 argv=['/system/bin/input','-d','0','tap','610','484'];c.save(rt.out,'point-review.json',dict(point=[610,484],window='a166890',input_sha256=hashlib.sha256(raw2['input'].encode()).hexdigest(),image_sha256='1c455fff7376e86b2070bffbbcc973a5fe56b145771bdbb247554af04fd2bf3d',basis='Viewed unobscured blank Settings title of exact owned QA, outside both header controls and caption dots; peer1658 input stopped'))
 c.save(rt.out,'tap-unknown.json',dict(argv=argv));result['tap_attempted']=True
 r=subprocess.run(argv,capture_output=True);c.save(rt.out,'tap-terminal.json',dict(argv=argv,exit_code=r.returncode,stdout=r.stdout.decode(),stderr=r.stderr.decode()));c.need(r.returncode==0 and not r.stderr,'tap_terminal_unknown')
 rt.collect();raw3=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text());owned=g.observe(core,raw3,snap,binding,launch,dispatch);c.save(rt.out,'current-owned.json',owned)
 xml=rt.out/'hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(xml)],capture_output=True);c.save(rt.out,'hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=xml.exists()));c.need(u.returncode==0 and xml.exists(),'hierarchy_unavailable')
 rt.collect();raw4=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text());c.save(rt.out,'settled-owned.json',g.observe(core,raw4,snap,binding,launch,dispatch))
 screen=rt.out/'screen-private.png';rt.original.command('/system/bin/screencap','-p',str(screen))
 result.update(status='owned_focus_restored',hierarchy_sha256=hashlib.sha256(xml.read_bytes()).hexdigest(),screenshot=dict(path=str(screen),sha256=hashlib.sha256(screen.read_bytes()).hexdigest(),bytes=screen.stat().st_size))
except Exception as e:result.update(reason=str(e) if isinstance(e,(c.Hold,m.Hold,ValueError)) else type(e).__name__)
finally:c.save(rt.out,'result.json',result);print(json.dumps(result),flush=True)
raise SystemExit(0 if result['status']=='owned_focus_restored' else 1)
