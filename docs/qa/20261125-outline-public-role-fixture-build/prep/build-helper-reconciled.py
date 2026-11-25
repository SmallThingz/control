"""Package the reviewed helper against the fixture's actual Contract classes; never execute it."""
import datetime, hashlib, json, os, pathlib, re, shutil, subprocess, sys, traceback, zipfile
P=pathlib.Path(__file__).resolve().parent
B=json.loads(pathlib.Path(sys.argv[1]).read_text()); R=pathlib.Path(B['R']); T=pathlib.Path(B['T']); H=T/'helper'
LIB='c3382c5cb49400093544aa3df84760286e4cb8d6'
assert B['library_commit']==LIB
J=pathlib.Path('/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin')
SDK=pathlib.Path('/home/a/.android/sdk'); A=SDK/'platforms/android-37.0/android.jar'; BT=SDK/'build-tools/37.0.0'
os.umask(0o077); H.mkdir(); [(H/n).mkdir() for n in ['logs','classes','dex']]
def now(): return datetime.datetime.now(datetime.timezone.utc).isoformat()
def sha(p):
    with pathlib.Path(p).open('rb') as f: return hashlib.file_digest(f,'sha256').hexdigest()
def rec(p):
    p=pathlib.Path(p); a=p.stat(); h=sha(p); b=p.stat(); assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
    return dict(path=str(p),bytes=a.st_size,sha256=h)
def save(name,obj):
    with (H/name).open('x') as f: json.dump(obj,f,indent=2,sort_keys=True); f.write('\n')
def run(name,argv):
    receipt=dict(argv=[str(a) for a in argv],started=now(),cwd=str(R),device_execution=False)
    save(name+'-command.json',receipt)
    with (H/'logs'/(name+'.log')).open('xb') as f: result=subprocess.run(receipt['argv'],cwd=R,stdout=f,stderr=subprocess.STDOUT)
    receipt.update(exit_code=result.returncode,finished=now(),log=rec(H/'logs'/(name+'.log')));save(name+'-result.json',receipt)
    assert result.returncode==0,name
    return receipt
terminal=dict(state='BUILDING_HELPER',started=now(),device_execution=False,helper_execution=False,source_commit=LIB)
try:
    fixture=json.loads((T/'library-test-apk-receipt.json').read_text())
    assert fixture['library_commit']==LIB and fixture['actual_runner']=='smallthingz.ui.components.NativeOutlineFloatingRunner'
    src=P/'producer/NativeOutlineFloatingLaunch.java';assert sha(src)=='3d73203b76d1f7586b6215fac8147f2993e4fd5ef36190c5b04d7d637f0b9d89'
    contract=R/'.tmp/gradle-home/caches/rc-kotlin-ui'/LIB/'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingContract.java'
    assert sha(contract)=='4fa49d1238c91f043e4f93f3e50d6c81b596431ea513899cbeb9881a30d558b6'
    lb=R/'build/native-ui'/LIB/'intermediates'
    rows=[]; roots=[]
    for name in ['NativeOutlineFloatingContract.class','NativeOutlineFloatingContract$Binding.class']:
        matches=[p for p in lb.rglob(name) if 'debugAndroidTest' in str(p)];assert len(matches)==1,(name,matches)
        original=matches[0]; root=original.parents[3]; assert original.relative_to(root).as_posix()=='smallthingz/ui/components/'+name
        dst=H/'classes/smallthingz/ui/components'/name;dst.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(original,dst)
        assert sha(original)==sha(dst);rows.append(dict(original=rec(original),retained=rec(dst)));roots.append(root)
    assert roots[0]==roots[1]
    run('javac',[J/'javac','-encoding','UTF-8','-source','17','-target','17','-classpath',str(A)+os.pathsep+str(H/'classes'),'-d',H/'classes',src])
    classes=sorted((H/'classes').rglob('*.class'))
    expected={'NativeOutlineFloatingLaunch.class','smallthingz/ui/components/NativeOutlineFloatingContract.class','smallthingz/ui/components/NativeOutlineFloatingContract$Binding.class'}
    assert {p.relative_to(H/'classes').as_posix() for p in classes}==expected
    run('d8',[BT/'d8','--release','--min-api','28','--lib',A,'--output',H/'dex',*classes])
    dex=H/'dex/classes.dex';assert sorted(p.name for p in (H/'dex').iterdir())==['classes.dex']
    run('dexdump',[BT/'dexdump','-f',dex])
    dump=(H/'logs/dexdump.log').read_bytes(); descriptors=sorted(set(v.decode('utf-8') for v in re.findall(rb"Class descriptor\s*:\s*'([^']+)'",dump)))
    required={'LNativeOutlineFloatingLaunch;','Lsmallthingz/ui/components/NativeOutlineFloatingContract;','Lsmallthingz/ui/components/NativeOutlineFloatingContract$Binding;'}
    assert required<=set(descriptors),descriptors
    for desc in set(descriptors)-required: assert desc.startswith('Lsmallthingz/ui/components/NativeOutlineFloatingContract$$ExternalSyntheticLambda'),desc
    jar=H/'native-outline-floating-launch.jar'
    with zipfile.ZipFile(jar,'x',compression=zipfile.ZIP_DEFLATED) as z:z.write(dex,'classes.dex')
    with zipfile.ZipFile(jar) as z:assert z.namelist()==['classes.dex'] and hashlib.sha256(z.read('classes.dex')).hexdigest()==sha(dex)
    receipt=dict(schema=1,source_commit=LIB,source_tree='0a938e80dd12a8221b70a7ca0c27e87aa66065fc',main_class='NativeOutlineFloatingLaunch',helper_source=rec(src),contract_source=rec(contract),fixture_receipt=rec(T/'library-test-apk-receipt.json'),fixture_apk=fixture['apk']['retained'],contract_classes_equal_to_fixture=True,contract_classes=rows,classes=[rec(p) for p in classes],dex=rec(dex),dex_descriptors=descriptors,jar=rec(jar),android_jar=rec(A),javac=rec(J/'javac'),d8=rec(BT/'d8'),helper_execution=False,device_execution=False,android_test_execution=False,runner_or_androidx_classes_in_helper=False)
    save('helper-package-receipt.json',receipt);terminal.update(state='HELPER_PACKAGED_AUDITED_NOT_RUN',exit_code=0,jar=rec(jar),receipt=rec(H/'helper-package-receipt.json'))
except BaseException as e:
    terminal.update(state='FAILED_PRESERVED',exit_code=1,error=repr(e))
    with (H/'failure.log').open('x') as f:traceback.print_exc(file=f)
finally:
    terminal['finished']=now();save('terminal.json',terminal); print(json.dumps(terminal),flush=True)
sys.exit(terminal['exit_code'])
