"""Read-only reconciliation after the single normal task8892 closure; no replay."""
import hashlib,json,os,re,subprocess,types
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
def load(name,sha):
    p=B/'code'/name; data=p.read_bytes()
    assert hashlib.sha256(data).hexdigest()==sha
    m=types.ModuleType(name);m.__file__=str(p);exec(compile(data,str(p),'exec'),m.__dict__)
    return m
m=load('update-qa-outline-once-19512bdc.py','19512bdc5f180519ebc1be9d1591cf460d7aa92b42b6fa04775ee194204cf76d')
os.umask(0o077);rt=m.Runtime();c=rt.c
rt.out=B/'cm-qaoutline-close8892-reconcile-01';rt.out.mkdir(mode=0o700);rt.sample=0

r={'read_only':True,'closure_replayed':False}
old=B/'cm-qaoutline-close8892-after-settings-01';before=json.loads((old/'before.json').read_text());caller=json.loads((old/'incoming-caller.json').read_text())
try:
 terminal=json.loads((old/'closure-terminal.json').read_text());c.need(terminal['exit_code']==0 and not terminal['stderr'],'original_close_terminal_unknown')
 snap=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',snap);val=rt.collect();m.inactive(snap,val)
 comp=rt.compare(before,snap);c.save(rt.out,'comparison.json',comp);c.need(comp['checks_passed'],'comparison_failed');c.need(val['focus']==caller,'caller_changed')
 r.update(status='closure_reconciled_inactive',qa_activities_absent=True,qa_windows_absent=True,comparison=comp,caller_preserved=True,current_focus=val['focus'])
except Exception as e:r.update(status='held',reason=str(e))
c.save(rt.out,'result.json',r);print(json.dumps(r));raise SystemExit(0 if r['status']=='closure_reconciled_inactive' else 1)
