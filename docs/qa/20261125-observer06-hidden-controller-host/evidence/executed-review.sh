python3 -B - <<'PY'
from pathlib import Path
import subprocess,json,hashlib
d=Path('/mnt/downloads/dev/ai/control/.tmp/observer06-hidden-controller-host-review-20261125-01')
r=d/'review-01'
commands=[
('link',['/usr/bin/python3','-B',str(r/'qa_shared_abi.py'),'check','--app-apk','/mnt/downloads/dev/ai/control/.worktree/hidden-controller-qa-rd/.tmp/qa-build-hidden-controller-20261125/artifacts/control-uiqa-signed.apk','--test-apk','/mnt/downloads/dev/ai/control/.worktree/usb-composite-observer-rd/.tmp/usb-composite-observer-20261124/artifacts/control-usb-observer-signed.apk','--android-jar','/home/a/.android/sdk/platforms/android-37.0/android.jar','--output',str(d/'spacing-link.json')]),
('identity',['/usr/bin/python3','-B',str(r/'review-spacing.py')]),
('reconcile',['/usr/bin/python3','-B',str(r/'reconcile-flags.py')])]
with (d/'commands.json').open('x') as f:json.dump(commands,f,indent=2);f.write('\n')
for name,argv in commands:
 base=d if name=='link' else r
 with (base/(name+'.stdout')).open('xb') as o,(base/(name+'.stderr')).open('xb') as e:
  c=subprocess.run(argv,stdout=o,stderr=e,cwd=r)
 (base/(name+'.exit')).write_text(str(c.returncode)+'\n')
 print(name,c.returncode,(base/(name+'.stdout')).read_text(),flush=True)
 if name=='link': assert c.returncode==0
 if name=='identity':
  assert c.returncode in (0,1) and (r/'identity.json').exists() and (r/'inputs.json').exists()
 if name=='reconcile': assert c.returncode==0
for n in ('identity.json','compatibility.json'):
 p=r/n;print(n,p.stat().st_size,hashlib.sha256(p.read_bytes()).hexdigest(),flush=True)
PY
