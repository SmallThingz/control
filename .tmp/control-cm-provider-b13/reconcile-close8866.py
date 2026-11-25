"""One normal scroll toward Integrations, with read-only fixture identity check."""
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
rt.out=B/'cm-qa903-close8866-reconcile-01';rt.out.mkdir(mode=0o700);rt.sample=0
origin=B/'cm-qa903-normal-open-03';ref=B/'cm-qa903-owned8866-resize-02'
launch=json.loads((origin/'launch-terminal.json').read_text());dispatch=json.loads((origin/'dispatch-admission.json').read_text())
binding=json.loads((ref/'binding.json').read_text());core=(B/'code/launch_owned_cm_wide_91adffd3.py').read_bytes()
expected=json.loads((ref/'current-owned.json').read_text());reference=json.loads((B/'cm-qa903-settings-after-allow-01/raw-3.json').read_text())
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

r={'read_only':True,'closure_replayed':False}
old=B/'cm-qa903-close8866-before-b13-02';before=json.loads((old/'before.json').read_text());caller=json.loads((old/'incoming-caller.json').read_text())
try:
 snap=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',snap);val=rt.collect();m.inactive(snap,val)
 comp=rt.compare(before,snap);c.save(rt.out,'comparison.json',comp);c.need(comp['checks_passed'],'comparison_failed');c.need(val['focus']==caller,'caller_changed')
 r.update(status='closure_reconciled_inactive',qa_activities_absent=True,qa_windows_absent=True,comparison=comp,caller_preserved=True,current_focus=val['focus'])
except Exception as e:r.update(status='held',reason=str(e))
c.save(rt.out,'result.json',r);print(json.dumps(r));raise SystemExit(0 if r['status']=='closure_reconciled_inactive' else 1)
