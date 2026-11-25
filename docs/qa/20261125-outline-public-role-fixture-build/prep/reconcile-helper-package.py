"""Audit and package retained successful javac/D8 output; no compiler or helper execution."""
import datetime,hashlib,json,pathlib,re,zipfile
S=pathlib.Path(__file__).resolve().parent; B=json.loads((S/'binding-audit-reconciliation.json').read_text()); R=pathlib.Path(B['R']);T=pathlib.Path(B['T']);H=T/'helper';LIB=B['library_commit']
def rec(p):
    p=pathlib.Path(p);a=p.stat()
    with p.open('rb') as f:h=hashlib.file_digest(f,'sha256').hexdigest()
    b=p.stat();assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
    return dict(path=str(p),bytes=a.st_size,sha256=h)
def save(n,x):
    with (H/n).open('x') as f:json.dump(x,f,indent=2,sort_keys=True);f.write('\n')
assert LIB=='c3382c5cb49400093544aa3df84760286e4cb8d6'
old=json.loads((H/'terminal.json').read_text());assert old['state']=='FAILED_PRESERVED' and old['exit_code']==1 and 'NativeOutlineFloatingContract$1' in old['error']
fixture=json.loads((T/'library-test-apk-receipt.json').read_text());assert fixture['library_commit']==LIB and fixture['actual_runner']=='smallthingz.ui.components.NativeOutlineFloatingRunner'
src=S/'producer/NativeOutlineFloatingLaunch.java';assert rec(src)['sha256']=='3d73203b76d1f7586b6215fac8147f2993e4fd5ef36190c5b04d7d637f0b9d89'
contract=R/'.tmp/gradle-home/caches/rc-kotlin-ui'/LIB/'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingContract.java';assert rec(contract)['sha256']=='4fa49d1238c91f043e4f93f3e50d6c81b596431ea513899cbeb9881a30d558b6'
commands={name:json.loads((H/(name+'-result.json')).read_text()) for name in ['javac','d8','dexdump']}
for name,c in commands.items():assert c['exit_code']==0 and rec(c['log']['path'])==c['log']
classes=sorted((H/'classes').rglob('*.class'));expected={'NativeOutlineFloatingLaunch.class','smallthingz/ui/components/NativeOutlineFloatingContract.class','smallthingz/ui/components/NativeOutlineFloatingContract$Binding.class'}
assert {p.relative_to(H/'classes').as_posix() for p in classes}==expected
assert commands['d8']['argv'][-3:]==[str(p) for p in classes]
rows=[]
for name in ['NativeOutlineFloatingContract.class','NativeOutlineFloatingContract$Binding.class']:
    matches=[p for p in (R/'build/native-ui'/LIB/'intermediates').rglob(name) if 'debugAndroidTest' in str(p)];assert len(matches)==1
    dst=H/'classes/smallthingz/ui/components'/name;assert rec(matches[0])['sha256']==rec(dst)['sha256'];rows.append(dict(original=rec(matches[0]),retained=rec(dst)))
dex=H/'dex/classes.dex';assert rec(dex)['sha256']=='bcd0107b2f801c60775d5a9992e48316b3a629d2adc81ce02e1eaf148879ca87'
raw=(H/'logs/dexdump.log').read_bytes();descriptors=sorted(set(v.decode('utf-8') for v in re.findall(rb"Class descriptor\s*:\s*'([^']+)'",raw)))
required={'LNativeOutlineFloatingLaunch;','Lsmallthingz/ui/components/NativeOutlineFloatingContract;','Lsmallthingz/ui/components/NativeOutlineFloatingContract$Binding;'}
generated={'Lsmallthingz/ui/components/NativeOutlineFloatingContract$0;':'Ljava/util/function/Function;','Lsmallthingz/ui/components/NativeOutlineFloatingContract$1;':'Ljava/util/function/IntFunction;'}
assert set(descriptors)==required|set(generated)
proof=[]
for desc,interface in generated.items():
    blocks=[b for b in re.split(rb'(?=Class #[0-9]+\s+-)',raw) if ("Class descriptor  : '"+desc+"'").encode() in b];assert len(blocks)==1
    block=blocks[0];assert b'0x1011 (PUBLIC FINAL SYNTHETIC)' in block and b'(D8$$SyntheticClass)' in block and interface.encode() in block and b"'apply'" in block
    proof.append(dict(descriptor=desc,interface=interface,public_final_synthetic=True,source_file='D8$$SyntheticClass',block_sha256=hashlib.sha256(block).hexdigest()))
jar=H/'native-outline-floating-launch.jar'
with zipfile.ZipFile(jar,'x',compression=zipfile.ZIP_DEFLATED) as z:z.write(dex,'classes.dex')
with zipfile.ZipFile(jar) as z:assert z.namelist()==['classes.dex'] and hashlib.sha256(z.read('classes.dex')).hexdigest()==rec(dex)['sha256']
sdk=pathlib.Path('/home/a/.android/sdk');j=pathlib.Path('/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin')
receipt=dict(schema=1,source_commit=LIB,source_tree='0a938e80dd12a8221b70a7ca0c27e87aa66065fc',main_class='NativeOutlineFloatingLaunch',helper_source=rec(src),contract_source=rec(contract),fixture_receipt=rec(T/'library-test-apk-receipt.json'),fixture_apk=fixture['apk']['retained'],contract_classes_equal_to_fixture=True,contract_classes=rows,classes=[rec(p) for p in classes],dex=rec(dex),dex_descriptors=descriptors,jar=rec(jar),android_jar=rec(sdk/'platforms/android-37.0/android.jar'),javac=rec(j/'javac'),d8=rec(sdk/'build-tools/37.0.0/d8'),helper_execution=False,device_execution=False,android_test_execution=False,runner_or_androidx_classes_in_helper=False,compiler_rerun=False,retained_commands={n:rec(H/(n+'-result.json')) for n in commands},generated_lambda_audit=proof,prior_failed_terminal=rec(H/'terminal.json'),reconciliation_script=rec(pathlib.Path(__file__)))
save('helper-package-receipt.json',receipt)
terminal=dict(state='HELPER_PACKAGED_AUDITED_NOT_RUN',exit_code=0,source_commit=LIB,finished=datetime.datetime.now(datetime.timezone.utc).isoformat(),jar=rec(jar),receipt=rec(H/'helper-package-receipt.json'),prior_failed_terminal=rec(H/'terminal.json'),compiler_rerun=False,helper_execution=False,device_execution=False)
save('audit-reconciliation-terminal.json',terminal);print(json.dumps(terminal,indent=2))
