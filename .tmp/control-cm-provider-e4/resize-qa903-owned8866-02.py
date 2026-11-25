"""One ordinary task resize, preserving the existing owned task; no relaunch."""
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
rt.out=B/'cm-qa903-owned8866-resize-02';rt.out.mkdir(mode=0o700);rt.sample=0
origin=B/'cm-qa903-normal-open-03'
launch=json.loads((origin/'launch-terminal.json').read_text())
dispatch=json.loads((origin/'dispatch-admission.json').read_text())
binding=dict(schema=g.SCHEMA,core_sha256=g.CORE_SHA,boot_id=m.BOOT,qa_sha256=m.APP,qa_uid=10716,
    task=8866,task_token='e7d5420',activity='65308754',launch_terminal_sha256=g.digest(launch),dispatch_sha256=g.digest(dispatch))
core=(B/'code/launch_owned_cm_wide_91adffd3.py').read_bytes()
argv=['/system/bin/am','task','resize','8866','64','350','1624','1570']
result=dict(status='held',resize_attempted=False,relaunch_attempted=False,input_tap_performed=False,
    visual_fit_accepted=False,original_direct07_passed=False)
def collect(snapshot):
    v=rt.collect();raw=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text())
    current=g.observe(core,raw,snapshot,binding,launch,dispatch)
    c.need(current['focus']['rotation']==0 and current['display0_transform']==[1.,0.,0.,0.,1.,0.,0.,0.,1.], 'current_orientation_changed')
    rows=re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
    wanted=current['focus']['window']+' '+c.COMPONENT
    ids=[i for i,r in enumerate(rows) if r.split(', id=',1)[0]==wanted]
    c.need(len(ids)==1,'current_window_ambiguous')
    return current,rows[:ids[0]+1]
try:
    before=rt.snapshot(m.APP);c.save(rt.out,'before.json',before)
    first,front=collect(before)
    c.need(first['logical_bounds']==[290,130,1510,2082] and first['input']['frame']==[290,130,1144,1496], 'user_geometry_changed')
    second,front2=collect(before)
    c.need(all(first[k]==second[k] for k in ('focus','input','logical_bounds')) and front==front2,'fresh_window_or_input_changed')
    c.need(rt.identity()==dict(device='amethyst',boot_id=m.BOOT),'device_changed')
    c.save(rt.out,'binding.json',binding);c.save(rt.out,'dispatch-admission.json',second)
    c.save(rt.out,'resize-unknown.json',dict(argv=argv,one_attempt=True));result['resize_attempted']=True
    env=dict(os.environ);env.pop('LD_LIBRARY_PATH',None);env.pop('LD_PRELOAD',None)
    r=subprocess.run(argv,capture_output=True,env=env)
    terminal=dict(argv=argv,exit_code=r.returncode,stdout=r.stdout.decode('utf-8','strict'),stderr=r.stderr.decode('utf-8','strict'))
    c.save(rt.out,'resize-terminal.json',terminal)
    c.need(r.returncode==0 and not r.stderr,'resize_terminal_unknown_or_failed')
    after=rt.snapshot(m.APP);c.save(rt.out,'after.json',after)
    current,_=collect(after);c.save(rt.out,'current-owned.json',current)
    comparison=rt.compare(before,after);c.save(rt.out,'comparison.json',comparison)
    result.update(status='same_task_resize_observed_fit_pending',terminal=terminal,owned=current,comparison=comparison)
    c.need(comparison['checks_passed'],'preservation_comparison_failed')
    screen=rt.out/'screen-private.png'
    rt.original.command('/system/bin/screencap','-p',str(screen))
    data=screen.read_bytes();result['screenshot']=dict(path=str(screen),bytes=len(data),sha256=hashlib.sha256(data).hexdigest())
except Exception as e:
    result.update(status='held_after_resize' if result['resize_attempted'] else 'held_before_resize',reason=str(e) if isinstance(e,(c.Hold,m.Hold,ValueError)) else type(e).__name__)
finally:
    c.save(rt.out,'result.json',result);print(json.dumps(result,sort_keys=True),flush=True)
raise SystemExit(0 if result['status']=='same_task_resize_observed_fit_pending' else 1)
