#!/usr/bin/env python3
import datetime,hashlib,json,os,subprocess,zipfile
from pathlib import Path
os.umask(0o077)
base=Path('/mnt/downloads/dev/ai/control/.tmp/control-usb-floating-launch')
source=base/'ControlFloatingLaunch.java'
expected='c6ed2277e20aca6118a68e4be7b09e9f6b44311e10d456ad174fa4357d2ffb70'
def sha(p):
    h=hashlib.sha256()
    with p.open('rb') as f:
        for b in iter(lambda:f.read(65536),b''): h.update(b)
    return h.hexdigest()
assert sha(source)==expected
out=base/'build-c6ed-v1'
out.mkdir(mode=0o700)
for name in ('source','classes','dex','logs'): (out/name).mkdir(mode=0o700)
frozen=out/'source/ControlFloatingLaunch.java';frozen.write_bytes(source.read_bytes())
assert sha(frozen)==expected
jdk=Path('/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2')
sdk=Path('/home/a/.android/sdk')
android=sdk/'platforms/android-37.0/android.jar'
d8=sdk/'build-tools/37.0.0/lib/d8.jar'
jar=out/'control-floating-launch-usb.jar'
def now(): return datetime.datetime.now(datetime.timezone.utc).isoformat()
receipt=dict(schema='control-usb-shell-floating-helper-build-v1',started_utc=now(),source_sha256=expected,source_bytes=frozen.stat().st_size,source=str(frozen),steps=[],tools={},device_actions=False,tests_executed=False,app_or_observer_build=False)
for name,p in [('javac',jdk/'bin/javac'),('java',jdk/'bin/java'),('jar',jdk/'bin/jar'),('android_jar',android),('d8_jar',d8)]:
    receipt['tools'][name]=dict(path=str(p),bytes=p.stat().st_size,sha256=sha(p))
def save(): (out/'build-result.json').write_text(json.dumps(receipt,indent=2)+'\n')
def run(name,argv):
    start=now()
    with (out/'logs'/f'{name}.stdout').open('xb') as stdout,(out/'logs'/f'{name}.stderr').open('xb') as stderr:
        r=subprocess.run([str(a) for a in argv],cwd=out,stdout=stdout,stderr=stderr)
    row=dict(name=name,argv=[str(a) for a in argv],started_utc=start,finished_utc=now(),exit_code=r.returncode)
    for key in ('stdout','stderr'):
        p=out/'logs'/f'{name}.{key}';row[key]=dict(path=str(p),bytes=p.stat().st_size,sha256=sha(p))
    receipt['steps'].append(row);save()
    print(name+' exit '+str(r.returncode),flush=True)
    if r.returncode: raise RuntimeError(name+'_failed')
save()
try:
    run('javac-version',[jdk/'bin/javac','-version'])
    run('d8-version',[jdk/'bin/java','-cp',d8,'com.android.tools.r8.D8','--version'])
    run('javac',[jdk/'bin/javac','--release','17','-classpath',android,'-d',out/'classes',frozen])
    run('d8',[jdk/'bin/java','-cp',d8,'com.android.tools.r8.D8','--min-api','36','--lib',android,'--output',out/'dex',out/'classes/ControlFloatingLaunch.class'])
    run('jar',[jdk/'bin/jar','--create','--file',jar,'-C',out/'dex','classes.dex'])
    run('javap',[jdk/'bin/javap','-c','-p',out/'classes/ControlFloatingLaunch.class'])
    with zipfile.ZipFile(jar) as z:
        names=z.namelist();assert set(names)=={'META-INF/','META-INF/MANIFEST.MF','classes.dex'}
        dex=z.read('classes.dex');assert dex[:4]==b'dex\n' and b'LControlFloatingLaunch;' in dex
    assert sha(source)==sha(frozen)==expected
    receipt.update(status='built_not_device_probed',exit_code=0,jar=dict(path=str(jar),bytes=jar.stat().st_size,sha256=sha(jar),entries=names),dex=dict(bytes=len(dex),sha256=hashlib.sha256(dex).hexdigest()),class_name='ControlFloatingLaunch',shell_uid=2000,launch_rect=[40,300,1040,1900],source_unchanged=True)
except Exception as e:
    receipt.update(status='build_failed',exit_code=1,error_type=type(e).__name__,error=str(e));raise
finally:
    receipt['finished_utc']=now();save()
print(json.dumps(receipt['jar'],sort_keys=True),flush=True)
