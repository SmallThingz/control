"""Read only explicit owned public result files; no UI text or credentials export."""
import base64,gzip,hashlib,json,xml.etree.ElementTree as E
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
names={
'cm-qa3c16-inactive-update-01':['result.json','install-terminal.json','comparison.json'],
'cm-qa3c16-normal-open-01':['result.json'],
'cm-qa3c16-owned8886-resize-01':['result.json'],
'cm-qa3c16-settings-open-02':['result.json'],
'cm-qa3c16-theme-dark-draft-01':['result.json'],
'cm-qa3c16-theme-auto-restore-01':['result.json'],
'cm-qa3c16-settings-scroll-01':['result.json'],
'cm-qa3c16-provider-cloudflare-draft-01':['result.json','tap-terminal.json'],
'cm-qa3c16-dismiss-owned-editor-01':['result.json'],
'cm-qa3c16-dismiss-owned-editor-02':['result.json','input-terminal.json'],
'cm-qa3c16-close8886-after-settings-02':['result.json','closure-terminal.json','public-private-comparison.json'],
'cm-qa3c16-close8886-reconcile-01':['result.json']}
out={}
for directory,files in names.items():
 for name in files:
  p=B/directory/name;b=p.read_bytes();out[directory+'/'+name]=dict(sha256=hashlib.sha256(b).hexdigest(),bytes=len(b),text=b.decode())
project={}
for directory,name in [('cm-qa3c16-settings-scroll-01','hierarchy-private.xml'),('cm-qa3c16-provider-cloudflare-draft-01','pre-input-hierarchy-private.xml'),('cm-qa3c16-provider-tap-reconcile-01','hierarchy-private.xml')]:
 p=B/directory/name;b=p.read_bytes();rows=[]
 for n in E.fromstring(b).iter('node'):
  if n.get('class')=='android.widget.RadioButton' and n.get('text') in ('ChatGPT','Cloudflare','Auto','Light','Dark'):
   rows.append({k:n.get(k) for k in ('class','text','bounds','checked','enabled','focused')})
  elif n.get('class')=='android.widget.EditText':
   rows.append(dict(kind='editor',bounds=n.get('bounds'),focused=n.get('focused'),password=n.get('password'),text_equals_hint=n.get('text')==n.get('hint'),known_hint=n.get('hint') if n.get('hint') in ('Tunnel ID','Runtime key','Cloudflare connector token','Client token') else 'other'))
 project[directory+'/'+name]=dict(sha256=hashlib.sha256(b).hexdigest(),bytes=len(b),nodes=rows)
out['retained-ui-structural-projection']=project
blob=json.dumps(out,sort_keys=True).encode();print(json.dumps(dict(sha256=hashlib.sha256(blob).hexdigest(),bytes=len(blob),gzip_base64=base64.b64encode(gzip.compress(blob,mtime=0)).decode())))
