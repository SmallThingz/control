from pathlib import Path
import gzip,hashlib,json
from verify_capture import HERE,RAW,AUDIT,pin,read,write
WORK=Path('/workspace/control/.worktree/physical-ime-attempt2-evidence')
DEST=WORK/'docs/qa/20261124-control-app/common-v8-usb-adffb568-proof'
def main():
 result=read(AUDIT/'proof-result.json');assert result['status']=='ACCEPTED_OFFLINE_TWO_APP_OBSERVER_IDENTITY' and read(HERE/'seal-stage-exit.json')['exit_code']==0
 DEST.mkdir();files={}
 def retain(p,rel):
  p=Path(p);b=p.read_bytes();compress=len(b)>50000 and p.suffix in ('.json','.txt','.jsonl')
  if compress:rel+='.gz'
  stored=gzip.compress(b,mtime=0) if compress else b;d=DEST/rel;d.parent.mkdir(parents=True,exist_ok=True);d.open('xb').write(stored);files[rel]=dict(original=pin(p),stored=pin(d),encoding='gzip' if compress else 'identity')
 for p in sorted(HERE.iterdir()):
  if p.is_file() and p.suffix in ('.py','.json','.log'):retain(p,'proof/'+p.name)
 for d in ('final-semantic','typed/final-semantic','generated','transfer'):
  for p in sorted((HERE/d).rglob('*')):
   if p.is_file():retain(p,'proof/'+str(p.relative_to(HERE)))
 for n in ('typed/typed_review.py','typed/TypedRetrace.java','typed/omission_structure.py','typed/retained-reader.json','typed/writer-control/validation.json'):retain(HERE/n,'proof/'+n)
 for p in sorted(RAW.rglob('*')):
  if not p.is_file() or p.name=='compiled-models.tar.gz' or str(p.relative_to(RAW)).startswith('mapping/uiQa/'):continue
  retain(p,'producer/'+str(p.relative_to(RAW)))
 for n in ('signed-observer-audit.json','manifest.txt','signer-verification.txt','payload-pairing.json','signing-exit.json','zipalign-verification-result.json','r8-map-pairing.json'):retain(AUDIT/n,'audit/'+n)
 for n,ref in result['canonical'].items():
  pin(ref['path'],ref['sha256']);retain(ref['path'],'canonical/'+n)
 for n in ('frozen-adff-host-review.json','typed-reader-adapter-review.json'):retain(Path('/workspace/control/.tmp/control-observer-batch-query-equivalence')/n,'reviews/'+n)
 retain(AUDIT/'proof-result.json','result.json')
 write(DEST/'manifest.json',dict(schema=1,files=files,result=pin(DEST/'result.json'),local_only_raw_packet=result['raw_packet'],manifest_excludes_itself_and_readme=True))
 for rel,row in files.items():
  b=(DEST/rel).read_bytes();assert hashlib.sha256(b).hexdigest()==row['stored']['sha256'];unpacked=gzip.decompress(b) if row['encoding']=='gzip' else b;assert hashlib.sha256(unpacked).hexdigest()==row['original']['sha256']
 print(json.dumps(dict(directory=str(DEST),files=len(files)+1,bytes=sum(p.stat().st_size for p in DEST.rglob('*') if p.is_file()),manifest=pin(DEST/'manifest.json'))))
if __name__=='__main__':main()
