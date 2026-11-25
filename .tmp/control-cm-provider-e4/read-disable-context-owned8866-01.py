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
rt.out=B/'cm-qa903-disable-context-01';rt.out.mkdir(mode=0o700);rt.sample=0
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

r={"read_only":True}
for label,p in [("pre",B/"cm-qa903-settings-after-allow-scroll-01/raw-1.json"),("post_scroll",B/"cm-qa903-settings-after-allow-scroll-01/raw-2.json"),("reconcile",B/"cm-qa903-enabled-scroll-reconcile-01/raw-0.json")]:
 raw=json.loads(p.read_text()); r[label]={"focus":c.focus(raw["displays"]),"front":front(raw)}
try:
 snap=rt.snapshot(m.APP); c.save(rt.out,"snapshot.json",snap);rt.collect();raw=json.loads((rt.out/"raw-0.json").read_text());r["fresh_focus"]=c.focus(raw["displays"])
 cur=g.observe(core,raw,snap,binding,launch,dispatch);c.save(rt.out,"current-owned.json",cur);r["current"]=cur
 xml=rt.out/"hierarchy-private.xml";u=subprocess.run(["/system/bin/uiautomator","dump",str(xml)],capture_output=True);c.save(rt.out,"hierarchy-terminal.json",dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),exists=xml.exists()))
 screen=rt.out/"screen-private.png";rt.original.command("/system/bin/screencap","-p",str(screen));r["screenshot"]={"path":str(screen),"sha256":hashlib.sha256(screen.read_bytes()).hexdigest(),"bytes":screen.stat().st_size}
except Exception as e:r["hold"]=str(e)
c.save(rt.out,"result.json",r)
# Public metadata only: retain full input rows privately, expose differing names/flags and focus.
for label in ("pre","post_scroll","reconcile"):
 r[label]["front"]=[x.split(", touchableRegion=",1)[0] for x in r[label]["front"]]
print(json.dumps(r,sort_keys=True))
