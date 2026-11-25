"""Complete retained successful fixture build metadata; no Gradle/signing/device call."""
import datetime,hashlib,json,os,re,shutil,subprocess,sys,traceback
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd');Q=R/'.tmp/qa-build-srgb-channel-20261125';T=R/'.tmp/library-androidtest-srgb-channel-20261125'
F=json.loads((Q/'source-freeze.json').read_text());APP=F['source_commit'];LIB=F['library_commit'];L=R/'.tmp/gradle-home/caches/rc-kotlin-ui'/LIB;LB=R/'build/native-ui'/LIB
PKG='app.smallthingz.control.nativeui.tests';RUNNER='androidx.test.runner.AndroidJUnitRunner';CLASS='smallthingz.ui.controls.SrgbLuminanceAndroidTest';METHODS=['everyRuntimeTableEntryMatchesTheOriginalChannelBits','fullArgbLuminanceMatchesOriginalBitsAcrossRepresentativeColors','alphaIsIgnoredForEveryPrefixAcrossRepresentativeRgb']
os.umask(0o077)
def sha(p):
 with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def rec(p):
 p=Path(p);a=p.stat();h=sha(p);b=p.stat();assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns);return {'path':str(p),'bytes':a.st_size,'sha256':h}
def save(n,d):
 with (T/n).open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n')
 (T/n).chmod(0o400)
def copy(p,n):
 a=rec(p);dst=T/n
 with Path(p).open('rb') as src,dst.open('xb') as out:shutil.copyfileobj(src,out)
 assert rec(p)==a and sha(dst)==a['sha256'];dst.chmod(0o400);return {'original':a,'retained':rec(dst)}
old=rec(T/'terminal.json');failure=rec(T/'failure.log');build=json.loads((T/'library-test-build-result.json').read_text());assert build['exit_code']==0
assert json.loads((T/'public-signer-result.json').read_text())['exit_code']==0
signer=(T/'logs/public-signer.log').read_text();assert 'Number of signers: 1' in signer and 'Verified using v2 scheme (APK Signature Scheme v2): true' in signer
certs=re.findall(r'^V2 Signer: certificate SHA-256 digest: ([0-9a-f]{64})$',signer,re.M);assert certs==['8f5ae8eba6876572b86c6838f395e74402e1b79d1ff2fbef4cc279fa28455825']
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
 m=re.search(r'A: (?:android:|http://schemas.android.com/apk/res/android:)'+n+r'(?:\([^)]*\))?="([^"]+)"',blocks[0]);assert m,n;return m[1]
assert attr('name')==RUNNER and attr('targetPackage')==PKG
assert re.search(r"package: name='([^']+)'",(T/'logs/manifest-badging.log').read_text())[1]==PKG
md=LB/'outputs/apk/androidTest/debug/output-metadata.json';meta=json.loads(md.read_text());assert meta['applicationId']==PKG and len(meta['elements'])==1
apk=md.parent/meta['elements'][0]['outputFile'];held={'original':rec(apk),'retained':rec(T/'artifacts/control-nativeui-tests.apk')};assert held['original']['sha256']==held['retained']['sha256']
initial=json.loads((T/'source-before.json').read_text());pin=json.loads((R/'third_party/native-ui/source.json').read_text());protected=json.loads((T/'protected-qa.json').read_text())
classfiles=[p for p in (LB/'intermediates').rglob('SrgbLuminanceAndroidTest*.class') if 'debugAndroidTest' in str(p)];assert classfiles
rows=[copy(p,'classes/'+str(n)+'-'+p.name) for n,p in enumerate(sorted(classfiles))];main=[p for p in classfiles if p.name=='SrgbLuminanceAndroidTest.class'];assert len(main)==1
argv=['/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin/javap','-p',str(main[0])];save('test-class-javap-command.json',{'argv':argv,'source_commit':APP,'library_commit':LIB})
with (T/'logs/test-class-javap.log').open('xb') as f:p=subprocess.run(argv,stdout=f,stderr=subprocess.STDOUT)
save('test-class-javap-result.json',{'exit_code':p.returncode,'log':rec(T/'logs/test-class-javap.log')});assert p.returncode==0
assert all('void '+m+'();' in (T/'logs/test-class-javap.log').read_text() for m in METHODS)
assert all(sha(R/p)==h for p,h in initial.items()) and all(sha(L/p)==h for p,h in pin['files'].items()) and all(sha(p)==h for p,h in protected.items())
save('source-after.json',initial)
receipt={'schema':1,'R':str(R),'T':str(T),'source_commit':APP,'library_commit':LIB,'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),'build':build,'actual_package':PKG,'actual_target_package':attr('targetPackage'),'actual_runner':attr('name'),'certificate_sha256':certs[0],'apk':held,'manifest_badging':rec(T/'logs/manifest-badging.log'),'manifest_xml':rec(T/'logs/manifest-xml.log'),'public_signer':rec(T/'logs/public-signer.log'),'test_source':rec(L/'src/androidTest/java/smallthingz/ui/controls/SrgbLuminanceAndroidTest.kt'),'class_files':rows,'filter_class':CLASS,'expected_methods':METHODS,'source_unchanged':True,'qa_unchanged':True,'android_test_execution':False,'device_actions':False,'production_namespace_unchanged':True,'test_only_attribute_present':any('testOnly' in line for line in xml),'debuggable_attribute_lines':[line.strip() for line in xml if 'debuggable' in line],'init':rec(T/'library-test.init.gradle'),'effective_config':rec(T/'effective-config.json'),'original_wrapper_terminal':old,'original_failure':failure,'metadata_reconciliation_only':True,'rebuild':False,'signer_check_rerun':False}
save('library-test-apk-receipt.json',receipt);assert rec(T/'terminal.json')==old and rec(T/'failure.log')==failure
result={'state':'LIBRARY_TEST_APK_AUDITED_NOT_RUN','exit_code':0,'R':str(R),'T':str(T),'source_commit':APP,'library_commit':LIB,'apk':held['retained'],'receipt':rec(T/'library-test-apk-receipt.json'),'original_terminal':old,'original_failure':failure,'metadata_reconciliation_only':True,'finished':datetime.datetime.now(datetime.timezone.utc).isoformat()}
save('audit-reconciled-terminal.json',result);tmp=T/'current-status.next';tmp.write_text(json.dumps(result,indent=2)+'\n');os.replace(tmp,T/'current-status.json');print(json.dumps(result))
