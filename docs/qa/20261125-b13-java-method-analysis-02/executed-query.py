from pathlib import Path
import hashlib,json,csv,subprocess,time,os
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
T=B/'b13-java-sampling-02/export-01/trace.stdout'
P=B.parent/'perfetto-v49/trace_processor_shell'
M=Path('/mnt/downloads/dev/ai/control/.worktree/settings-status-qa-rd/app/build/outputs/mapping/uiQa/mapping.txt')
def desc(p):
 with p.open('rb') as f:sha=hashlib.file_digest(f,'sha256').hexdigest()
 return {'path':str(p),'bytes':p.stat().st_size,'sha256':sha}
inputs={k:desc(p) for k,p in [('trace',T),('processor',P),('mapping',M)]}
assert inputs['trace']['sha256']=='abf6105757d2236f6411e49ff43e069200bb0fa5a79e0a193ad5c8ada40f2386'
assert inputs['processor']['sha256']=='6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b'
assert inputs['mapping']['sha256']=='0a087099b9c58c6109a6721193a2e6603d72dd43d6ae9c795c5b1997f5190f0d'
O=B/'b13-java-sampling-02/planck-method-analysis-01';O.mkdir(mode=0o700)
query="""SELECT hex(json_object(
 'slices',(SELECT json_group_array(json_object('id',id,'ts',ts,'dur',dur,'depth',depth,'parent_id',parent_id,'track_id',track_id,'name',name)) FROM slice),
 'tracks',(SELECT json_group_array(json_object('id',id,'utid',utid,'upid',upid,'type',type,'name',name)) FROM __intrinsic_track),
 'threads',(SELECT json_group_array(json_object('utid',utid,'tid',tid,'name',name,'upid',upid,'is_main_thread',is_main_thread)) FROM thread),
 'processes',(SELECT json_group_array(json_object('upid',upid,'pid',pid,'name',name)) FROM process),
 'stats_nonzero',(SELECT json_group_array(json_object('name',name,'idx',idx,'severity',severity,'source',source,'value',value)) FROM stats WHERE value!=0)
)) AS payload"""
(O/'query.sql').write_text(query+'\n')
argv=[str(P),'-Q',query,str(T)]
(O/'dispatch.json').write_text(json.dumps({'argv':argv,'outcome':'unknown','inputs':inputs,'clock_join':False,'validation_replayed':False},indent=2)+'\n')
t=time.monotonic()
with (O/'query.stdout').open('xb') as out,(O/'query.stderr').open('xb') as err:r=subprocess.run(argv,stdout=out,stderr=err)
record={'exit_code':r.returncode,'seconds':time.monotonic()-t,'stdout':desc(O/'query.stdout'),'stderr':desc(O/'query.stderr'),'trace_unchanged':desc(T)==inputs['trace']}
(O/'terminal.json').write_text(json.dumps(record,indent=2)+'\n')
print(json.dumps(record))
if r.returncode:print((O/'query.stderr').read_text());raise SystemExit(r.returncode)
csv.field_size_limit(20_000_000)
with (O/'query.stdout').open() as f:rows=list(csv.DictReader(f))
assert len(rows)==1
raw=bytes.fromhex(rows[0]['payload']);data=json.loads(raw);(O/'rows.json').write_bytes(raw+b'\n')
print(json.dumps({'rows_file':desc(O/'rows.json'),'slice_count':len(data['slices']),'tracks':data['tracks'],'threads':data['threads'],'processes':data['processes'],'stats':data['stats_nonzero'],'first_names':data['slices'][:16]},indent=2))
