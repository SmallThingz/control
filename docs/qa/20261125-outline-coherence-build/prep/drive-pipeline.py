import datetime,json,os,subprocess,sys,traceback
from pathlib import Path
S=Path('/mnt/downloads/dev/ai/control/.tmp/outline-coherence-build-prep-20261125')
R=Path('/mnt/downloads/dev/ai/control/.worktree/outline-coherence-qa-rd');Q=R/'.tmp/qa-build-outline-coherence-20261125';RE=R/'.tmp/release-build-outline-coherence-20261125'
os.umask(0o077)
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def save(name,d):
 with (S/name).open('x') as f:json.dump(d,f,indent=2);f.write('\n')
terminal={'source_commit':'c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f','library_commit':'40b5aaf710af213eee30a5b2da619ee18d1e5da7','started':now(),'phases':[],'device_actions':False,'fixture_built':False,'deployed':False}
try:
 for label,script,log in [('qa',Q/'run-build.py',Q/'driver.log'),('capture',Q/'capture-build.py',Q/'capture-build.py.log'),('packet',Q/'pack-transfer.py',Q/'pack-transfer.py.log'),('release',RE/'run-release.py',RE/'release-driver.log'),('release-sign-audit',RE/'sign-release.py',RE/'release-sign-audit-driver.log')]:
  print('START',label,now(),flush=True);row={'phase':label,'started':now(),'script':str(script),'log':str(log)}
  with log.open('xb') as f:p=subprocess.run(['python3','-B',str(script)],cwd=R,stdout=f,stderr=subprocess.STDOUT)
  row.update(exit_code=p.returncode,finished=now());terminal['phases'].append(row);save(label+'-phase-result.json',row);print('END',label,p.returncode,flush=True)
  if p.returncode:raise RuntimeError(label+' failed; original output preserved')
 terminal.update(exit_code=0,state='QA_CAPTURE_RELEASE_SIGN_AUDIT_COMPLETE_QA_SIGNING_SEPARATE')
except BaseException as e:
 terminal.update(exit_code=1,state='FAILED_PRESERVED',error=str(e))
 with (S/'pipeline-error.log').open('x') as f:traceback.print_exc(file=f)
finally:
 terminal['finished']=now();save('pipeline-terminal.json',terminal);print(json.dumps(terminal),flush=True)
sys.exit(terminal['exit_code'])
