from pathlib import Path
import json,hashlib,subprocess,csv,io,time,difflib
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
N=B/'b4-planck-normal-navigation-diagnostic-01';T=B/'b4-planck-normal-trace-01'
O=N/'planck-raw-analysis-01';O.mkdir()
def desc(p):return {'path':str(p),'bytes':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()}
def save(n,x):(O/n).write_text(json.dumps(x,indent=2)+'\n')
trace=T/'export/trace.pftrace';processor=B.parent/'perfetto-v49/trace_processor_shell'
assert desc(trace)['sha256']=='1ad105ec94d7bb85277158f69e4614c3ee030344fa08b91248a0f66d0afc87cc'
assert desc(processor)['sha256']=='6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b'
before=json.loads((T/'process-before/processes.json').read_text());after=json.loads((T/'process-after/processes.json').read_text());assert before==after
assert before['processes']['app']['pid']==29617 and before['processes']['app']['uid']==11519 and before['processes']['app']['start_ticks']==93743229
inputs=[]
for name in ['1-settings','1-back','2-settings','2-back']:
 p=N/name
 row={'name':name,'uptime_before':(p/'uptime-before.stdout').read_text(),'uptime_after':(p/'uptime-after.stdout').read_text(),'terminal':json.loads((p/'input.terminal.json').read_text()),'unknown':json.loads((p/'input.unknown.json').read_text())}
 assert row['terminal']['exit_code']==0 and row['terminal']['drained'] is True
 inputs.append(row)
save('inputs.json',inputs)
cfg=T/'enable-stage/config.pbtxt';old=B/'b13-normal-trace-01/enable-stage/config.pbtxt'
norm=lambda s:[l.strip() for l in s.splitlines() if l.strip() and not l.lstrip().startswith('#') and not l.startswith('unique_session_name:')]
assert norm(cfg.read_text())==norm(old.read_text())
(O/'config.diff').write_text(''.join(difflib.unified_diff(old.read_text().splitlines(True),cfg.read_text().splitlines(True),fromfile=str(old),tofile=str(cfg))))
save('input-binding.json',{'trace':desc(trace),'processor':desc(processor),'before':desc(T/'process-before/processes.json'),'after':desc(T/'process-after/processes.json'),'processes':before,'config':desc(cfg),'old_config':desc(old),'semantic_config_equal':True,'method':desc(N/'method.json'),'visual':desc(T/'root-visual-review.json')})
sql="SELECT hex(section) section,hex(payload) payload FROM (SELECT 'schema_process' section,json_group_array(json_object('name',name,'type',type)) payload FROM pragma_table_info('process') UNION ALL SELECT 'schema_thread' section,json_group_array(json_object('name',name,'type',type)) payload FROM pragma_table_info('thread') UNION ALL SELECT 'schema_sched' section,json_group_array(json_object('name',name,'type',type)) payload FROM pragma_table_info('sched') UNION ALL SELECT 'schema_thread_state' section,json_group_array(json_object('name',name,'type',type)) payload FROM pragma_table_info('thread_state') UNION ALL SELECT 'schema_slice' section,json_group_array(json_object('name',name,'type',type)) payload FROM pragma_table_info('slice') UNION ALL SELECT 'schema___intrinsic_track' section,json_group_array(json_object('name',name,'type',type)) payload FROM pragma_table_info('__intrinsic_track') UNION ALL SELECT 'schema_clock_snapshot' section,json_group_array(json_object('name',name,'type',type)) payload FROM pragma_table_info('clock_snapshot') UNION ALL SELECT 'metadata',json_group_array(json_object('name',name,'int',int_value,'str',str_value)) FROM metadata UNION ALL SELECT 'bounds',json_object('start',start_ts,'end',end_ts) FROM trace_bounds UNION ALL SELECT 'process',json_group_array(json_object('upid',upid,'pid',pid,'uid',uid,'name',name,'start',start_ts,'end',end_ts,'machine',machine_id)) FROM process WHERE pid IN (29617,1068) UNION ALL SELECT 'stats_nonzero',json_group_array(json_object('name',name,'idx',idx,'severity',severity,'source',source,'value',value)) FROM stats WHERE value != 0 UNION ALL SELECT 'tracks_app',json_group_array(json_object('id',tr.id,'type',tr.type,'name',tr.name,'upid',tr.upid,'utid',tr.utid)) FROM __intrinsic_track tr LEFT JOIN thread th ON th.utid=tr.utid WHERE tr.upid IN(SELECT upid FROM process WHERE pid=29617) OR th.upid IN(SELECT upid FROM process WHERE pid=29617))"
(O/'01-overview.sql').write_text(sql)
argv=[str(processor),'-Q',sql,str(trace)]
save('01-overview.dispatch.json',{'argv':argv,'status':'unknown'})
start=time.monotonic()
with (O/'01-overview.csv').open('wb') as out,(O/'01-overview.stderr').open('wb') as err:r=subprocess.run(argv,stdout=out,stderr=err)
save('01-overview.terminal.json',{'exit_code':r.returncode,'elapsed_seconds':time.monotonic()-start,'stdout':desc(O/'01-overview.csv'),'stderr':desc(O/'01-overview.stderr')})
assert r.returncode==0
data={bytes.fromhex(r['section']).decode():json.loads(bytes.fromhex(r['payload'])) for r in csv.DictReader((O/'01-overview.csv').open())}
save('01-overview.json',data)
print(json.dumps({'output':str(O),'process':data['process'],'metadata':data['metadata'],'bounds':data['bounds'],'stats':data['stats_nonzero'],'stderr':(O/'01-overview.stderr').read_text(),'inputs':inputs}))
