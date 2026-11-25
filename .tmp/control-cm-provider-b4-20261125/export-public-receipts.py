"""Explicit small public receipt allowlist. No raw UI, private data or credentials."""
from pathlib import Path
import json,hashlib,gzip,base64
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
names={
'cm-qab4-prior-admission-01':['result.json'],
'cm-qab4-inactive-update-01':['result.json','install-terminal.json','comparison.json'],
'cm-qab4-normal-open-01':['result.json','comparison.json'],
'cm-qab4-owned8888-resize-01':['result.json','resize-terminal.json','comparison.json'],
'cm-qab4-settings-open-02':['result.json'],
'cm-qab4-settings-scroll-01':['result.json'],
'cm-qab4-provider-cloudflare-draft-01':['result.json','semantic-target.json','tap-terminal.json'],
'cm-qab4-own-provider-draft-undo-02':['result.json'],
'cm-qab4-focus-owned8888-title-01':['result.json','tap-terminal.json'],
'cm-qab4-own-provider-draft-undo-03':['result.json','tap-terminal.json'],
'cm-qab4-close8888-after-settings-01':['result.json','closure-terminal.json','public-private-comparison.json'],
'cm-qab4-close8888-reconcile-01':['result.json','comparison.json']}
files=[]
for directory,leaves in names.items():
 for leaf in leaves:
  p=B/directory/leaf;b=p.read_bytes();json.loads(b)
  files.append(dict(path=directory+'/'+leaf,bytes=len(b),sha256=hashlib.sha256(b).hexdigest(),text=b.decode()))
payload=json.dumps({'files':files},sort_keys=True,separators=(',',':')).encode()
print(json.dumps(dict(schema=1,files=len(files),bytes=len(payload),sha256=hashlib.sha256(payload).hexdigest(),gzip_base64=base64.b64encode(gzip.compress(payload,mtime=0)).decode())))
