import datetime,hashlib,json,os,re,subprocess,sys,traceback,zipfile
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/final-lifecycle-qa-rd')
E=R/'.tmp/release-build-final-lifecycle-20261125'
APP='bd555487b3c746c65006b606fe1dab2ac7197977'
LIB='a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'
CERT='7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea'
L=Path('/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd/.tmp/gradle-home/caches/rc-kotlin-ui')/LIB
SDK=Path('/home/a/.android/sdk')
env=os.environ.copy();env.update(JAVA_HOME='/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2',ANDROID_HOME=str(SDK),ANDROID_SDK_ROOT=str(SDK),XDG_DATA_HOME='/home/a/.local/share',TMPDIR=str(E/'scratch'),TMP=str(E/'scratch'),TEMP=str(E/'scratch'),JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(E/'scratch'),PYTHONDONTWRITEBYTECODE='1')
env['PATH']=env['JAVA_HOME']+'/bin:'+env['PATH']
os.umask(0o077)
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def sha(p):
 h=hashlib.sha256()
 with Path(p).open('rb') as f:
  for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
 return h.hexdigest()
def measured(p):
 p=Path(p);a=p.stat();key=(a.st_dev,a.st_ino,a.st_size,a.st_mtime_ns,a.st_ctime_ns);h=sha(p);b=p.stat()
 assert key==(b.st_dev,b.st_ino,b.st_size,b.st_mtime_ns,b.st_ctime_ns)
 return {'path':str(p),'bytes':b.st_size,'sha256':h,'unchanged_during_read':True}
def save(name,v):
 p=E/name
 with p.open('x') as f:json.dump(v,f,indent=2,sort_keys=True);f.write('\n');f.flush();os.fsync(f.fileno())
 p.chmod(0o400)
def verify_sources():
 assert subprocess.check_output(['git','--no-optional-locks','rev-parse','HEAD'],cwd=R,text=True).strip()==APP
 initial=json.loads((E/'source-before.json').read_text())
 assert initial==json.loads((E/'source-after.json').read_text())
 assert all(sha(R/p)==v for p,v in initial.items())
 pin=json.loads((R/'third_party/native-ui/source.json').read_text());assert pin['base_commit']==LIB and all(sha(L/p)==v for p,v in pin['files'].items())
 assert all(sha(Path(p))==v for p,v in json.loads((E/'protected-inputs.json').read_text()).items())
def run(name,argv):
 rec={'name':name,'argv':argv,'R':str(R),'source_commit':APP,'library_commit':LIB,'started':now(),'log':str(E/'logs'/(name+'.log'))}
 save(name+'-dispatch.json',rec);print('START '+name,flush=True)
 with Path(rec['log']).open('xb') as log:
  p=subprocess.run(argv,cwd=R,env=env,stdout=log,stderr=subprocess.STDOUT);log.flush();os.fsync(log.fileno())
 rec.update(finished=now(),exit_code=p.returncode,log_sha256=sha(Path(rec['log'])));save(name+'-result.json',rec);print('END '+name+' exit='+str(p.returncode),flush=True)
 if p.returncode:raise RuntimeError(name+'_failed:'+str(p.returncode))
 return rec
terminal={'R':str(R),'source_commit':APP,'library_commit':LIB,'certificate_sha256':CERT,'started':now(),'state':'PREFLIGHT','deployed':False,'published':False,'results':[]}
try:
 b=json.loads((E/'terminal.json').read_text());assert b['exit_code']==0 and b['state']=='RELEASE_BUILD_COMPLETE_SIGNING_PENDING'
 verify_sources();assert not any((E/'artifacts').iterdir())
 unsigned=measured(R/'app/build/outputs/apk/release/app-release-unsigned.apk');assert unsigned['sha256']==b['unsigned_apk']['sha256'] and unsigned['bytes']==b['unsigned_apk']['bytes']
 save('signing-inputs.json',{'unsigned':unsigned,'mapping':measured(R/'app/build/outputs/mapping/release/mapping.txt'),'source_commit':APP,'library_commit':LIB,'expected_certificate':CERT,'private_material_handling':'existing scripts/sign-preview.py expected-certificate flow only; no private material output or transfer'})
 terminal['results'].append(run('sign-release',['python3','-B','scripts/sign-preview.py','--sdk',str(SDK),'--output-dir',str(E/'artifacts'),'--expected-certificate',CERT]))
 apk=E/'artifacts/control-arm64-v8a.apk';mapping=E/'artifacts/control-arm64-v8a-mapping.txt.gz';audit=E/'artifacts/control-arm64-v8a-current-audit.json'
 assert sha(mapping)==sha(E/'packet/mapping.txt.gz'),'signed artifact mapping differs from completed build capture'
 terminal['results'].append(run('current-production-audit',['python3','-B','scripts/release-audit.py',str(apk),'--sdk',str(SDK),'--production','--expected-certificate',CERT,'--package','app.smallthingz.control','--version','0.1.0','--minimum-version-code','36','--current-control','--expected-abi',apk.name+'=arm64-v8a','--mapping',str(mapping),'--output',str(audit)]))
 report=json.loads(audit.read_text());assert report['result']=='pass' and report['mode']=='production';row=report['apks'][0]
 assert row['version_code']==36 and row['certificate_sha256']==CERT and row['shell_profileable'] is False
 terminal['results'].append(run('public-signer',[str(SDK/'build-tools/37.0.0/apksigner'),'verify','--verbose','--print-certs',str(apk)]))
 terminal['results'].append(run('public-manifest',[str(SDK/'build-tools/37.0.0/aapt2'),'dump','badging',str(apk)]))
 terminal['results'].append(run('zipalign',[str(SDK/'build-tools/37.0.0/zipalign'),'-c','-P','16','4',str(apk)]))
 with zipfile.ZipFile(unsigned['path']) as u,zipfile.ZipFile(apk) as s:
  original={i.filename:{'bytes':i.file_size,'sha256':hashlib.sha256(u.read(i)).hexdigest()} for i in u.infolist() if not i.is_dir()}
  final={i.filename:{'bytes':i.file_size,'sha256':hashlib.sha256(s.read(i)).hexdigest()} for i in s.infolist() if not i.is_dir()}
  assert all(final.get(n)==v for n,v in original.items());added=sorted(set(final)-set(original));assert added==['META-INF/MANIFEST.MF','META-INF/RC-PREVI.RSA','META-INF/RC-PREVI.SF']
  markers=[{'dex':n,'marker':x.decode()} for n in final if re.fullmatch(r'classes(?:[0-9]+)?\.dex',n) for x in re.findall(rb'~~R8\{[^\x00]*?\}',s.read(n))]
 mapping_text=(R/'app/build/outputs/mapping/release/mapping.txt').read_text()
 mapid=re.search(r'^# pg_map_id: (.+)$',mapping_text,re.M).group(1);assert any(mapid in x['marker'] for x in markers)
 save('signed-payload-pairing.json',{'unsigned':unsigned,'signed':measured(apk),'original_payload_entries':original,'added_signature_entries':added,'all_original_payload_entries_unchanged':True,'r8_markers':markers,'mapping_id':mapid,'mapping_sha256':sha(R/'app/build/outputs/mapping/release/mapping.txt'),'map_id_present_in_signed_dex':True})
 verify_sources();assert measured(Path(unsigned['path']))==unsigned
 artifacts={p.name:measured(p) for p in (E/'artifacts').iterdir() if p.is_file()}
 receipt={'R':str(R),'source_commit':APP,'library_commit':LIB,'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),'source_before_sha256':sha(E/'source-before.json'),'source_after_sha256':sha(E/'source-after.json'),'build_provenance':measured(E/'provenance.json'),'runtime_gate':measured(E/'root-runtime-gate.json'),'unsigned_apk':unsigned,'artifacts':artifacts,'payload_pairing':measured(E/'signed-payload-pairing.json'),'signer_certificate_sha256':CERT,'source_and_protected_qa_unchanged':True,'completed':now(),'no_private_signing_material_exported':True,'deployed':False,'published':False,'production_acceptance':False}
 save('signed-release-source-receipt.json',receipt)
 terminal.update(state='SIGNED_AND_AUDITED_UNPUBLISHED',exit_code=0,signed_apk=measured(apk),source_unchanged=True)
except BaseException as error:
 terminal.update(state='FAILED_PRESERVED',exit_code=1,error_type=type(error).__name__,error=str(error))
 with (E/'signing-driver-error.log').open('x') as f:traceback.print_exc(file=f)
finally:
 terminal['finished']=now();save('signing-terminal.json',terminal);print(json.dumps(terminal,sort_keys=True),flush=True)
sys.exit(terminal['exit_code'])
