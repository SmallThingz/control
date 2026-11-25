from pathlib import Path
import json,hashlib,gzip,base64
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
paths=['cm-qaoutline-inactive-update-01/result.json', 'cm-qaoutline-inactive-update-01/install-terminal.json', 'cm-qaoutline-inactive-update-01/comparison.json', 'cm-qaoutline-normal-open-01/result.json', 'cm-qaoutline-normal-open-01/comparison.json', 'cm-qaoutline-normal-open-01/launch-terminal.json', 'cm-qaoutline-normal-open-01/owned-identity.json', 'cm-qaoutline-owned8892-resize-01/result.json', 'cm-qaoutline-owned8892-resize-01/resize-terminal.json', 'cm-qaoutline-owned8892-resize-01/comparison.json', 'cm-qaoutline-owned8892-resize-01/current-owned.json', 'cm-qaoutline-settings-open-01/result.json', 'cm-qaoutline-settings-open-01/tap-terminal.json', 'cm-qaoutline-settings-open-01/point-review.json', 'cm-qaoutline-close8892-after-settings-01/result.json', 'cm-qaoutline-close8892-after-settings-01/closure-terminal.json', 'cm-qaoutline-close8892-after-settings-01/incoming-caller.json', 'cm-qaoutline-close8892-after-settings-01/public-private-comparison.json', 'cm-qaoutline-close8892-reconcile-01/result.json', 'cm-qaoutline-close8892-reconcile-01/comparison.json']
records=[]
for rel in paths:
 p=B/rel;data=p.read_bytes();records.append(dict(path=rel,sha256=hashlib.sha256(data).hexdigest(),bytes=len(data),data=base64.b64encode(data).decode()))
raw=json.dumps(dict(schema=1,records=records),sort_keys=True).encode();z=gzip.compress(raw,mtime=0)
print(json.dumps(dict(schema=1,encoding="gzip+base64",sha256=hashlib.sha256(z).hexdigest(),bytes=len(z),data=base64.b64encode(z).decode())),flush=True)
