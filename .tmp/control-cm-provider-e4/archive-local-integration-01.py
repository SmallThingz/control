"""Extract only public child results/terminal metadata from retained private receipts."""
import hashlib,json
from pathlib import Path
P=Path('.tmp/.cm-averroes-private');D=Path('docs/qa/20261124-control-app/bd555-cm-local-integration-01');D.mkdir(exist_ok=True)
def sha(b):return hashlib.sha256(b).hexdigest()
def val(r):
 if r.get('structuredContent'):return r['structuredContent']
 for c in r.get('content',[]):
  if c.get('type')=='text':
   try:return json.loads(c['text'])
   except ValueError:pass
 return r
records=[]
def take(label,r,origin):
 x=val(r);p=x.get('process_result')
 if not p:return
 s=p.get('text','');a=None
 if s:
  try:a=json.loads(s)
  except ValueError:pass
 record={'label':label,'retained_private_file':origin,'exit_code':p.get('exit_code'),'running':p.get('running'),'output_closed':p.get('output_closed'),'cursor':p.get('cursor'),'next_cursor':p.get('next_cursor'),'lost_before':p.get('lost_before'),'text_bytes':len(s.encode()),'text_sha256':sha(s.encode())}
 # Lists here are raw accessibility rows; do not publish their UI content.
 if isinstance(a,dict):record['child_result']=a
 records.append(record)
for name in ['normal-ui-back-theme-undo-actual-results.json','integration-through-deny-actual-results.json','integration-after-long-deny-actual-results.json','plain-provider-allow-actual-results.json','disable-cleanup-final-actual-results.json']:
 for k,v in json.loads((P/name).read_text()).items():take(k,v,str(P/name))
for name in ['back-draft01-read01.json','settings-after-allow-scroll01-read01.json','saved-enabled-scroll03-read01.json']:
 x=json.loads((P/name).read_text());take(name,x.get('result',x),str(P/name))
for label,r in json.loads((P/'disable-cleanup-actual-results.json').read_text()):take(label,r,str(P/'disable-cleanup-actual-results.json'))
(D/'terminal-results.json').write_text(json.dumps({'schema':'control-cm-public-terminal-results-v1','records':records,'raw_secrets_ui_png_xml_or_receipt_proofs_included':False},ensure_ascii=False,indent=2)+'\n')
names=['back-draft-warning-owned8866-01.py','scroll-settings-owned8866-04.py','select-theme-dark-owned8866-01.py','restore-theme-auto-owned8866-01.py','undo-own-provider-draft-owned8866-01.py','scroll-settings-owned8866-05.py','scroll-settings-owned8866-06.py','toggle-integration-long-owned8866-01.py','toggle-integration-long-owned8866-02.py','apply-integration-long-deny-owned8866-01.py','deny-fixture-consent-owned8866-01.py','apply-integration-long-allow-owned8866-01.py','undo-denied-long-draft-owned8866-01.py','toggle-integration-plain-owned8866-01.py','apply-integration-plain-allow-owned8866-01.py','allow-plain-fixture-consent-owned8866-01.py','open-settings-after-allow-owned8866-01.py','scroll-settings-after-allow-owned8866-01.py','read-disable-context-owned8866-01.py','read-disable-context-owned8866-02.py','scroll-saved-enabled-owned8866-02.py','scroll-saved-enabled-owned8866-03.py','disable-integration-plain-owned8866-01.py','apply-disable-integration-plain-owned8866-01.py','open-settings-after-disable-owned8866-01.py','verify-disabled-integrations-owned8866-01.py','mask-surface-focused-result.json']
files=[]
for name in names:
 p=Path('.tmp/control-cm-provider-e4')/name;b=p.read_bytes();files.append({'path':str(p),'sha256':sha(b),'bytes':len(b)})
# Preserve the back helper's actual submitted bytes separately from its source-file bytes.
x=json.loads((P/'back-draft01-request.json').read_text());argv=x.get('argv',x.get('args',{}).get('argv',[]));code=argv[-1] if argv else None
execution={'back_draft_actual_code_sha256':sha(code.encode()) if code else None,'actual_code_bytes':len(code.encode()) if code else None,'note':'Original submitted back helper may include an extra trailing newline; private exact request remains authoritative.'}
(D/'source-bindings.json').write_text(json.dumps({'schema':'control-cm-local-integration-source-bindings-v1','files':files,'execution_notes':execution},indent=2)+'\n')
(Path('.tmp/control-cm-provider-e4/local-integration-archive-paths.json')).write_text(json.dumps([str(D/p) for p in ['README.md','outcome.json','terminal-results.json','source-bindings.json','stale-footer-undo-observation.json','manifest.json']]+[f['path'] for f in files]+['.tmp/control-cm-provider-e4/archive-local-integration-01.py'],indent=2)+'\n')
print(json.dumps({'terminal_records':len(records),'source_files':len(files),'bytes':sum(f['bytes'] for f in files)}))
