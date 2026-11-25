"""Host-only binding validation: no helper imports, devices, subprocesses or sockets."""
import argparse,ast,copy,datetime,hashlib,json,os,re,socket,stat,subprocess,sys,time,types
from pathlib import Path
os.umask(0o077);sys.dont_write_bytecode=True
P=Path(__file__).resolve().parent
BIND=json.loads((P/'source-binding-checks.json').read_text())
OLD=Path('/mnt/downloads/control-usb-hidden-controller-update-fit-prep-20261125-01')
OUT=P/'host-controls';OUT.mkdir(mode=0o700)
blocked=[]
def forbidden(*a,**k):
 blocked.append('device_or_subprocess_attempt');raise AssertionError('host_only_network_and_process_forbidden')
socket.socket=forbidden;socket.create_connection=forbidden;socket.socketpair=forbidden;subprocess.Popen=forbidden;os.system=forbidden
checks=[]
def check(ok,name):
 if not ok:raise AssertionError(name)
 checks.append(name)
def sha(p):
 with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def stable(p,expected=None):
 p=Path(p);a=p.stat();h=sha(p);b=p.stat();check((a.st_ino,a.st_size,a.st_mtime_ns,a.st_ctime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns,b.st_ctime_ns),'stable:'+p.name)
 if expected:check(h==expected,'hash:'+p.name)
 return {'path':str(p),'bytes':a.st_size,'sha256':h}
def literal(source,name):
 t=ast.parse(source)
 hits=[n.value for n in t.body if isinstance(n,ast.Assign) and any(isinstance(k,ast.Name) and k.id==name for k in n.targets)]
 check(len(hits)==1,'one_constant:'+name);return ast.literal_eval(hits[0])
class Normalize(ast.NodeTransformer):
 def visit_Constant(self,n):return ast.copy_location(ast.Constant(value='<literal:'+type(n.value).__name__+'>'),n)
files=[]
for row in BIND['programs']:
 p=Path(row['path']);check(p.parent==P or p.parent==P/'fit','new_RD_source_location');a=Path(row['prior_path']).read_text();b=p.read_text();files.append(stable(p,row['sha256']));stable(Path(row['prior_path']),row['prior_sha256'])
 ta,tb=ast.parse(a),ast.parse(b);func=lambda t:[ast.dump(n,include_attributes=False) for n in t.body if isinstance(n,(ast.FunctionDef,ast.AsyncFunctionDef,ast.ClassDef))]
 check(func(ta)==func(tb),'all_function_class_AST_exact:'+p.name)
 check(ast.dump(Normalize().visit(ta),include_attributes=False)==ast.dump(Normalize().visit(tb),include_attributes=False),'whole_module_only_literals:'+p.name)
 compile(b,str(p),'exec') # syntax only, never execute root entrypoints
source=(P/'app_update.py').read_text();w=types.ModuleType('host_binding_only');w.__file__=str(P/'app_update.py');exec(compile(source,w.__file__,'exec'),w.__dict__)
w.module=forbidden # prepare must not import any device-capable dependency
profile=w.prepare(P/'app-profile.json');check(not blocked,'prepare_no_import_socket_subprocess');check(profile['candidate']['apk_sha256']==BIND['candidate']['sha256'],'candidate_exact')
handoffs={}
for name,expected in [('producer-completed-handoff.json','feec95a7798df9b21b41cb607db32777a6fec2a292077f3fe703d5c37fcb891c'),('predecessor-completed-handoff.json','444fa7017d5d465b47cf098dc3498bd309cb911e3ddda6fe5192d157dd373f49')]:
 files.append(stable(P/name,expected));handoffs[name]=json.loads((P/name).read_text())
new,old=handoffs['producer-completed-handoff.json'],handoffs['predecessor-completed-handoff.json']
check(new['parent_commit']==old['source_commit'] and new['source_commit']==w.SOURCE and new['library_commit']==w.LIBRARY,'exact_source_parent_library')
check(w.OLD==old['signed_apk']['sha256'] and w.OLD_BYTES==old['signed_apk']['bytes']==34552153 and w.UID==11519,'actual_predecessor_size_UID')
check(w.OBSERVER==BIND['observer_sha256'] and w.OBSERVER_BYTES==836385 and w.OBSERVER_UID==11522,'observer_unchanged')
for h in [new,old]:
 files.append(stable(h['signed_apk']['path'],h['signed_apk']['sha256']));check(files[-1]['bytes']==h['signed_apk']['bytes'],'actual_APK_size')
 for name in ['app-audit.json','signing-receipt.json','signer-verification.txt','manifest.txt']:
  r=h['signing'][name];files.append(stable(r['path'],r['sha256']))
 a=json.loads(Path(h['signing']['app-audit.json']['path']).read_text());s=json.loads(Path(h['signing']['signing-receipt.json']['path']).read_text())
 check(a['result']=='pass' and a['apks'][0]['sha256']==h['signed_apk']['sha256'] and s['signed_sha256']==h['signed_apk']['sha256'] and s['certificate_sha256']==w.CERT,'actual_audit_signing_same52e')
 check(s['source_revision']==h['source_commit'] and s['library_revision']==h['library_commit'],'audit_source_binding')
for desc in profile['modules'].values():files.append(stable(desc['path'],desc['sha256']))
driver=(P/'fit/driver.py').read_text();helper=(P/'fit/settings-close.py').read_text()
check(literal(driver,'APP')==literal(helper,'APP')==profile['candidate']['apk_sha256'],'all_current_APP_pins')
check(literal(helper,'DRIVER')==sha(P/'fit/driver.py')==BIND['fit_driver_sha256'],'helper_DRIVER_pin')
check(literal(driver,'SOURCE')==w.SOURCE and literal(driver,'LIBRARY')==w.LIBRARY,'fit_source_library_pins')
check(literal(driver,'OBSERVER')==literal(helper,'OBSERVER')==w.OBSERVER,'fit_observer_pins')
for n in ['root-srgb-channel-normal-fit-01.py','root-srgb-channel-continue-01.py','root-srgb-channel-settings-lower-01.py']:
 t=(P/n).read_text();check(BIND['fit_driver_sha256'] in t and BIND['settings_helper_sha256'] in t,'root_helper_hashes:'+n);check('/mnt/downloads/control-usb-hidden-controller-update-fit-prep' not in t and 'hidden-controller-observer06-' not in t,'unique_paths:'+n)
check(BIND['app_update_sha256'] in (P/'root-app-phase-01.py').read_text(),'phase_wrapper_pin')
# Focused profile rejection controls; candidate artifacts and real source never change.
negative=[];original_sha=w.PROFILE_SHA256
for label,mutate in [
 ('wrong_source',lambda p:p.update(source_commit=old['source_commit'])),
 ('wrong_library',lambda p:p.update(library_commit=old['library_commit'])),
 ('wrong_predecessor',lambda p:p.update(predecessor_sha256='0'*64)),
 ('wrong_observer',lambda p:p.update(observer_sha256='0'*64)),
 ('wrong_geometry',lambda p:p['geometry'].update(density_dpi=464)),
 ('wrong_candidate',lambda p:p['candidate'].update(apk_sha256='0'*64)),
 ('wrong_size',lambda p:p['candidate'].update(apk_bytes=p['candidate']['apk_bytes']+1)),
 ('wrong_engine_pin',lambda p:p['modules']['engine'].update(sha256='0'*64))]:
 candidate=copy.deepcopy(profile);mutate(candidate);raw=(json.dumps(candidate,sort_keys=True)+'\n').encode();f=OUT/(label+'.json');f.write_bytes(raw);w.PROFILE_SHA256=hashlib.sha256(raw).hexdigest()
 try:w.prepare(f)
 except ValueError as error:negative.append({'control':label,'rejected':True,'reason':str(error)})
 else:raise AssertionError('negative_accepted:'+label)
w.PROFILE_SHA256=original_sha;check(w.prepare(P/'app-profile.json')==profile,'actual_prepare_restored_after_controls');check(not blocked,'zero_network_process_or_helper_import_attempts')
for r in files:check(sha(r['path'])==r['sha256'],'unchanged_after:'+Path(r['path']).name)
result={'schema':'control-usb-srgb-update-fit-host-prepare-v1','status':'PASS','checks':len(checks),'check_names':checks,'negative_controls':negative,'actual_prepare':True,'sockets_disabled':True,'subprocesses_disabled':True,'device_helper_imports':False,'root_entrypoints_executed':False,'network_attempts':blocked,'new_APK':new['signed_apk'],'old_APK':old['signed_apk'],'source_commit':w.SOURCE,'library_commit':w.LIBRARY,'source_BIND':BIND,'inputs':files,'phone_actions':False,'fit_claimed':False,'runtime_admission':False,'finished':datetime.datetime.now(datetime.timezone.utc).isoformat()}
with (OUT/'result.json').open('x') as f:json.dump(result,f,indent=2,sort_keys=True);f.write('\n')
print(json.dumps({'status':result['status'],'checks':len(checks),'negative_controls':len(negative),'result':str(OUT/'result.json'),'sha256':sha(OUT/'result.json'),'device_actions':False}))
