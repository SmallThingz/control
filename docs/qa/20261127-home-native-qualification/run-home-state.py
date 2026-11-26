from pathlib import Path
import sys,json,hashlib,os,subprocess,shutil,time
H=Path(__file__).parent;Q=Path('/workspace/.tmp/control-icon-texture-update-20261127/render-qualification')
label=sys.argv[1];assert label.startswith('state-run-') and len(label)<30 and '/' not in label
D=H/label;D.mkdir();(D/'classes').mkdir();(D/'images').mkdir()
src=H/'HomeStateRenderTest.java';shutil.copyfile(src,D/src.name)
for b in json.loads((Q/'harness-classpath-bindings.json').read_text()):
 p=Path(b['path']);assert p.stat().st_size==b['bytes'] and hashlib.file_digest(p.open('rb'),'sha256').hexdigest()==b['sha256']
apk=Path('/dev/shm/control-icon-release-73f19-20261127/control-arm64-v8a.apk');assert hashlib.file_digest(apk.open('rb'),'sha256').hexdigest()=='1ebe16ee1eb935122b8e37055998ab3d0aafb0c53fb0cb49e85596b8464feb50'
tmp=Path('/dev/shm/control-icon-render-runtime-20261127/tmp');mem=int(Path('/sys/fs/cgroup/memory.current').read_text());mx=int(Path('/sys/fs/cgroup/memory.max').read_text())
ad={'shm_free':shutil.disk_usage(tmp).free,'overlay_free':shutil.disk_usage(H).free,'memory_current':mem,'memory_max':mx};(D/'admission.json').write_text(json.dumps(ad,indent=2))
assert ad['shm_free']>80*1024**2 and ad['overlay_free']>50*1024**2 and mx-mem>1200*1024**2
cp=str(D/'classes')+':'+(Q/'classpath.txt').read_text();env=dict(os.environ);env.pop('JAVA_TOOL_OPTIONS',None);env['TMPDIR']=str(tmp)
commands=[('compile',['/workspace/android-toolchain/jdk/bin/javac','--release','17','-cp',cp,'-d',str(D/'classes'),str(D/src.name)]),('render',['/workspace/android-toolchain/jdk/bin/java','-Xmx768m','-ea','-Djava.awt.headless=true','-Djava.io.tmpdir='+str(tmp),'-Drobolectric.offline=true','-Drobolectric.dependency.dir=/dev/shm/control-icon-render-runtime-20261127','-Drobolectric.enabledSdks=36','-Dcontrol.home.outputDir='+str(D/'images'),'-Dcontrol.home.resourceApk='+str(apk),'-cp',cp,'org.junit.runner.JUnitCore','HomeStateRenderTest'])]
for phase,argv in commands:
 (D/(phase+'-command.json')).write_text(json.dumps(argv,indent=2));start=time.time()
 with (D/(phase+'-stdout.txt')).open('w') as out,(D/(phase+'-stderr.txt')).open('w') as err:result=subprocess.run(argv,env=env,stdout=out,stderr=err)
 (D/(phase+'-terminal.json')).write_text(json.dumps({'exit_code':result.returncode,'started':start,'finished':time.time(),'source_sha256':hashlib.file_digest((D/src.name).open('rb'),'sha256').hexdigest(),'app':'73f19a26a73021fbe82a989a889b555634d741b6','library':'cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3','device':False},indent=2));print(phase,result.returncode,flush=True)
 if result.returncode:sys.exit(result.returncode)
