from pathlib import Path
import hashlib,json,os,shutil,subprocess,sys,time
E=Path(__file__).parent;label=sys.argv[1];tests=sys.argv[2:];assert label in ('icon-run-01','home-run-01') and tests
D=E/label;D.mkdir();images=D/'images';images.mkdir();tmp=Path('/dev/shm/control-icon-render-runtime-20261127/tmp');tmp.mkdir(exist_ok=True)
cache=tmp/'robolectric-nativeruntime-assets'
groups={g:list(cache.glob(g+'-*/.complete')) for g in ('fonts','icu','hyphen-data')}
admission={'cache_markers':{g:[str(p) for p in v] for g,v in groups.items()},'ram_free':shutil.disk_usage(tmp).free,'disk_free':shutil.disk_usage(E).free,'reason':'Reuse completed native-loader shared asset groups from icon-run-01; only per-process native library extraction and temp files remain. Reserve 80 MiB RAM-backed storage and 50 MiB overlay.'}
(D/'resource-admission.json').write_text(json.dumps(admission,indent=2)+'\n')
if not all(len(v)==1 for v in groups.values()) or admission['ram_free']<80*1024*1024 or admission['disk_free']<50*1024*1024:
 (D/'terminal.json').write_text(json.dumps({'status':'blocked_resource_admission','admission':admission}))
 raise SystemExit(2)
assert shutil.disk_usage(E).free>50*1024*1024
apk=Path('/dev/shm/control-icon-release-73f19-20261127/control-arm64-v8a.apk');assert hashlib.file_digest(apk.open('rb'),'sha256').hexdigest()=='1ebe16ee1eb935122b8e37055998ab3d0aafb0c53fb0cb49e85596b8464feb50'
cmd=['/workspace/android-toolchain/jdk/bin/java','-Xmx768m','-ea','-Djava.awt.headless=true','-Djava.io.tmpdir='+str(tmp),'-Drobolectric.offline=true','-Drobolectric.dependency.dir=/dev/shm/control-icon-render-runtime-20261127','-Drobolectric.enabledSdks=36','-Dcontrol.render.output='+str(images),'-Dcontrol.home.outputDir='+str(images),'-Dcontrol.home.resourceApk='+str(apk),'-cp',(E/'classpath.txt').read_text(),'org.junit.runner.JUnitCore',*tests]
(D/'command.json').write_text(json.dumps(cmd,indent=2)+'\n')
started=time.time();env=dict(os.environ);env.pop('JAVA_TOOL_OPTIONS',None);env['TMPDIR']=str(tmp)
with (D/'stdout.txt').open('w') as out,(D/'stderr.txt').open('w') as err:r=subprocess.run(cmd,env=env,stdout=out,stderr=err)
result={'exit_code':r.returncode,'started':started,'finished':time.time(),'test_classes':tests,'app_source':'73f19a26a73021fbe82a989a889b555634d741b6','library':'cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3','resource_apk_sha256':'1ebe16ee1eb935122b8e37055998ab3d0aafb0c53fb0cb49e85596b8464feb50','device_execution':False,'release_build_or_sign':False,'captures':[{'path':str(p),'bytes':p.stat().st_size,'sha256':hashlib.file_digest(p.open('rb'),'sha256').hexdigest()} for p in sorted(images.glob('*'))]}
(D/'terminal.json').write_text(json.dumps(result,indent=2)+'\n');print('RENDER TERMINAL',r.returncode,'CAPTURES',len(result['captures']));raise SystemExit(r.returncode)
