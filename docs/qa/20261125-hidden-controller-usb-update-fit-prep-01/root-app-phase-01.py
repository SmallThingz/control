import hashlib,json,os,sys,time,types
from pathlib import Path
os.umask(0o077)
BASE=Path('/mnt/downloads/control-usb-hidden-controller-update-fit-prep-20261125-01')
W=BASE/'app_update.py'
SHA = '6864c9b6b679ddfa6bdac7b5745660694ea00a7a5a243844f21511ed84172244'
b=W.read_bytes(); assert hashlib.sha256(b).hexdigest()==SHA
w=types.ModuleType('root_f1_phase'); w.__file__=str(W)
exec(compile(b,str(W),'exec'),w.__dict__)
operation=sys.argv[1]; assert operation in ('observe','check','stage','install')
pfile=BASE/'app-profile.json'; p=w.prepare(pfile)
mods={k:w.module(Path(v['path']),w.MODULES[k]) for k,v in p['modules'].items()}
e,l,m=mods['engine'],mods['lifecycle'],mods['reader']
l.APP=w.OLD
s=l.observe(e,m,dict(serial='MZONCYTO5DW8Y9S8',usb='3-2',transport_id=1))
assert s['public']['device']['boot_id']=='0fb741cc-14ad-4b55-983b-835b55278692'
assert s['observer']['uid']==11522 and s['observer']['apk']['sha256']==w.OBSERVER
assert s['public']['production']['uid']==11316
assert s['public']['production']['apk']['sha256']=='2576b069e52866556480bfe0989f3457a2c2bcffed2934a4da12ed888b54edce'
root=BASE/'root-hidden-controller-app-operation-01'; root.mkdir(mode=0o700,exist_ok=True)
def save(name,value):
 raw=(json.dumps(value,sort_keys=True,indent=2)+'\n').encode()
 fd=os.open(root/name,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
 os.write(fd,raw);os.fsync(fd);os.close(fd)
save(operation+'-preflight.json',s)
if operation=='observe':
 print(json.dumps(dict(focus=s['focus'],target=s['target'],observer=s['observer'])),flush=True); raise SystemExit(0)
reference=json.loads((root/'observe-preflight.json').read_bytes())
for key in ('focus','ime','external_activity_sha256','target','observer'):
 assert s[key]==reference[key], 'root_reference_changed:'+key
assert all(e.unchanged(reference['public'],s['public']).values()), 'root_public_reference_changed'
assert all(s['public']['qa'][k]==reference['public']['qa'][k] for k in ('global_registry','0_installed','0_including_retained')), 'root_qa_inventory_changed'
now=time.time_ns(); state=BASE/'hidden-controller-app-update-01'
ad=dict(schema='control-usb-spacing-app-admission-v1',allowed=True,operation=operation,state_dir=str(state),profile_sha256=w.PROFILE_SHA256,wrapper_sha256=SHA,issued_host_wall_ns=now,not_after_host_wall_ns=now+90_000_000_000,device=s['public']['device'],focus=s['focus'],selected_ime=s['ime'],external_activity_sha256=s['external_activity_sha256'],checks=dict(exact_signed_candidate_audit_reviewed=True,inactive_usb_app_and_observer=True,no_conflicting_input_recording_or_instrumentation=True,production_and_external_state_reviewed=True))
save(operation+'-admission.json',ad)
raise SystemExit(w.main([operation,'--profile',str(pfile),'--admission',str(root/(operation+'-admission.json')),'--state-dir',str(state)]))
