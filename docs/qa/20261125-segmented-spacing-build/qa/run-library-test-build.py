"""Build and audit the isolated library fixture. Never installs or executes Android tests."""
import datetime,hashlib,json,os,re,shutil,subprocess,sys,traceback
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/segmented-spacing-qa-rd')
Q=R/'.tmp/qa-build-segmented-spacing-20261125'
T=R/'.tmp/library-androidtest-segmented-spacing-20261125'
F=json.loads((Q/'source-freeze.json').read_text());APP=F['source_commit'];LIB=F['library_commit']
L=R/'.tmp/gradle-home/caches/rc-kotlin-ui'/LIB;LB=R/'build/native-ui'/LIB
PKG='app.smallthingz.control.nativeui.tests';RUNNER='androidx.test.runner.AndroidJUnitRunner'
CLASS='smallthingz.ui.components.NativeSegmentedSpacingIntegrationTest'
METHODS=['providerKeepsTextInsetsWhenCompactReflowedAndRebound','themeAlsoKeepsContentReadableAcrossCompactWidths']
os.umask(0o077)
T.mkdir();[(T/n).mkdir() for n in ['logs','scratch','artifacts','classes']]
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def sha(p):
 with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def rec(p):
 p=Path(p);a=p.stat();h=sha(p);b=p.stat();assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
 return {'path':str(p),'bytes':a.st_size,'sha256':h}
def save(n,d):
 with (T/n).open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n');f.flush();os.fsync(f.fileno())
 (T/n).chmod(0o400)
def status(d):
 p=T/'current-status.next';p.write_text(json.dumps(d,indent=2)+'\n');os.replace(p,T/'current-status.json')
def copy(p,n):
 a=rec(p);dst=T/n
 with Path(p).open('rb') as src,dst.open('xb') as out:shutil.copyfileobj(src,out)
 assert rec(p)==a and sha(dst)==a['sha256'];dst.chmod(0o400)
 return {'original':a,'retained':rec(dst)}
env=os.environ.copy();env.pop('CARGO_TARGET_DIR',None)
env.update(JAVA_HOME='/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2',ANDROID_HOME='/home/a/.android/sdk',ANDROID_SDK_ROOT='/home/a/.android/sdk',ANDROID_NDK_HOME='/home/a/.android/sdk/ndk/29.0.14206865',GRADLE_USER_HOME=str(R/'.tmp/gradle-home'),CARGO_NET_OFFLINE='true',PYTHONDONTWRITEBYTECODE='1',TMPDIR=str(T/'scratch'),TMP=str(T/'scratch'),TEMP=str(T/'scratch'),JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(T/'scratch'))
env['PATH']=env['JAVA_HOME']+'/bin:'+env['PATH'];SDK=Path(env['ANDROID_HOME'])/'build-tools/37.0.0'
def run(label,argv):
 c={'argv':argv,'cwd':str(R),'started':now(),'source_commit':APP,'library_commit':LIB,'log':str(T/'logs'/(label+'.log'))};save(label+'-command.json',c)
 with Path(c['log']).open('xb') as f:p=subprocess.run(argv,cwd=R,env=env,stdout=f,stderr=subprocess.STDOUT)
 c.update(exit_code=p.returncode,finished=now(),log_sha256=sha(c['log']));save(label+'-result.json',c);assert p.returncode==0,label+' failed: '+str(p.returncode)
 return c
terminal={'state':'PREFLIGHT','R':str(R),'T':str(T),'source_commit':APP,'library_commit':LIB,'device_actions':False,'android_test_execution':False,'started':now()}
try:
 status(terminal)
 q=json.loads((Q/'terminal.json').read_text());assert q['exit_code']==0 and q['source_unchanged']
 initial=json.loads((Q/'source-hashes.json').read_text());pin=json.loads((R/'third_party/native-ui/source.json').read_text())
 assert subprocess.check_output(['git','rev-parse','HEAD'],cwd=R,text=True).strip()==APP
 assert all(sha(R/p)==h for p,h in initial.items()) and all(sha(L/p)==h for p,h in pin['files'].items())
 save('source-before.json',initial);save('library-before.json',pin['files'])
 protected={str(p):sha(p) for p in [R/'app/build/outputs/apk/uiQa/app-uiQa-unsigned.apk',R/'app/build/outputs/mapping/uiQa/mapping.txt',R/'app/build/outputs/mapping/uiQa/configuration.txt',Q/'packet-transfer.tar.gz']}
 save('protected-qa.json',protected)
 copy(Q/'library-test.init.gradle','library-test.init.gradle')
 prov=json.loads((Q/'provenance-start.json').read_text());bundles=prov['runtime_bundles']
 argv=['./gradlew','--offline','--no-daemon','-Dandroid.builder.sdkDownload=false','-Pkotlin.compiler.execution.strategy=in-process','-PrcOpenAiRuntimeBundle='+bundles['openai']['directory'],'-PrcCloudflareRuntimeBundle='+bundles['cloudflare']['directory'],'-I',str(T/'library-test.init.gradle'),'-Dcontrol.fixture.receipt='+str(T/'effective-config.json'),':native-ui:assembleDebugAndroidTest']
 terminal.update(state='LIBRARY_ANDROIDTEST_BUILD_RUNNING');status(terminal);print('START_LIBRARY_ANDROIDTEST',flush=True)
 build=run('library-test-build',argv)
 cfg=json.loads((T/'effective-config.json').read_text());assert cfg['testApplicationId']==PKG and cfg['namespace']=='smallthingz.ui' and cfg['runner']==RUNNER
 md=LB/'outputs/apk/androidTest/debug/output-metadata.json';meta=json.loads(md.read_text());assert meta['applicationId']==PKG and len(meta['elements'])==1
 apk=md.parent/meta['elements'][0]['outputFile'];assert apk.is_file();held=copy(apk,'artifacts/control-nativeui-tests.apk')
 run('manifest-badging',[str(SDK/'aapt2'),'dump','badging',str(apk)])
 run('manifest-xml',[str(SDK/'aapt2'),'dump','xmltree',str(apk),'--file','AndroidManifest.xml'])
 bad=(T/'logs/manifest-badging.log').read_text();assert re.search(r"package: name='([^']+)'",bad)[1]==PKG
 xml=(T/'logs/manifest-xml.log').read_text().splitlines();blocks=[]
 for i,line in enumerate(xml):
  if line.lstrip().startswith('E: instrumentation'):
   indent=len(line)-len(line.lstrip());block=[]
   for nxt in xml[i+1:]:
    if nxt.strip() and len(nxt)-len(nxt.lstrip())<=indent:break
    block.append(nxt)
   blocks.append('\n'.join(block))
 assert len(blocks)==1
 def attr(n):
  m=re.search(r'A: android:'+n+r'(?:\([^)]*\))?="([^"]+)"',blocks[0]);assert m,n;return m[1]
 assert attr('name')==RUNNER and attr('targetPackage')==PKG
 run('public-signer',[str(SDK/'apksigner'),'verify','--verbose','--print-certs',str(apk)])
 signer=(T/'logs/public-signer.log').read_text();certs=re.findall(r'Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})',signer);assert len(certs)==1
 classfiles=[p for p in (LB/'intermediates').rglob('NativeSegmentedSpacingIntegrationTest*.class') if 'debugAndroidTest' in str(p)]
 assert classfiles
 rows=[]
 for n,p in enumerate(sorted(classfiles)):rows.append(copy(p,'classes/'+str(n)+'-'+p.name))
 main=[p for p in classfiles if p.name=='NativeSegmentedSpacingIntegrationTest.class'];assert len(main)==1
 run('test-class-javap',[str(Path(env['JAVA_HOME'])/'bin/javap'),'-p',str(main[0])])
 declarations=(T/'logs/test-class-javap.log').read_text()
 assert all('void '+m+'();' in declarations for m in METHODS)
 assert all(sha(R/p)==h for p,h in initial.items()) and all(sha(L/p)==h for p,h in pin['files'].items())
 assert all(sha(p)==h for p,h in protected.items())
 save('source-after.json',initial)
 receipt={'schema':1,'R':str(R),'T':str(T),'source_commit':APP,'library_commit':LIB,'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),'build':build,'actual_package':PKG,'actual_target_package':attr('targetPackage'),'actual_runner':attr('name'),'certificate_sha256':certs[0],'apk':held,'manifest_badging':rec(T/'logs/manifest-badging.log'),'manifest_xml':rec(T/'logs/manifest-xml.log'),'public_signer':rec(T/'logs/public-signer.log'),'test_source':rec(L/'src/androidTest/java/smallthingz/ui/components/NativeSegmentedSpacingIntegrationTest.kt'),'class_files':rows,'filter_class':CLASS,'expected_methods':METHODS,'source_unchanged':True,'qa_unchanged':True,'android_test_execution':False,'device_actions':False,'production_namespace_unchanged':True,'init':rec(T/'library-test.init.gradle'),'effective_config':rec(T/'effective-config.json')}
 save('library-test-apk-receipt.json',receipt);terminal.update(state='LIBRARY_TEST_APK_AUDITED_NOT_RUN',exit_code=0,receipt=rec(T/'library-test-apk-receipt.json'),apk=held['retained'],package=PKG,target_package=PKG,runner=RUNNER)
except BaseException as exc:
 terminal.update(state='FAILED_PRESERVED',exit_code=1,error=repr(exc))
 with (T/'failure.log').open('x') as f:traceback.print_exc(file=f)
finally:
 terminal['finished']=now();save('terminal.json',terminal);status(terminal);print(json.dumps(terminal),flush=True)
sys.exit(terminal['exit_code'])
