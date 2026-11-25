from pathlib import Path
import json,hashlib,subprocess,csv,time,sys
from decimal import Decimal
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
R=B/'native-cpu-753-normal-trace-v5-01';O=R/'planck-native-analysis-01';N=B/'native-cpu-753-normal-navigation-v5-01'
def desc(p):return {'path':str(p),'bytes':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()}
def save(n,x):
 with (O/n).open('x') as f:f.write(json.dumps(x,indent=2)+'\n')
V=json.loads((O/'rows.json').read_text())
ap=[p for p in V['process'] if p['pid']==12032];sf=[p for p in V['process'] if p['pid']==1068]
assert len(ap)==len(sf)==1
assert (ap[0]['uid'],ap[0]['start_ts'],ap[0]['cmdline'])==(11519,940746850000000,'app.smallthingz.control.uiqa.cloud')
assert (sf[0]['uid'],sf[0]['start_ts'])==(1000,21280000000)
assert [m['int_value'] for m in V['metadata'] if m['name']=='trace_time_clock_id']==[6]
assert (R/'process-before/processes.json').read_bytes()==(R/'process-after/processes.json').read_bytes()
I=[]
for name in ['1-settings','1-back','2-settings','2-back']:
 I.append({'name':name,'uptime_before':(N/name/'uptime-before.stdout').read_text(),'uptime_after':(N/name/'uptime-after.stdout').read_text()})
save('inputs.json',I)
save('identity-selection.json',{'app':ap[0],'surfaceflinger':sf[0],'process_before':desc(R/'process-before/processes.json'),'process_after':desc(R/'process-after/processes.json'),'clock':6})
sql="SELECT hex(section) section,hex(payload) payload FROM (SELECT 'threads' section,json_group_array(json_object('utid',utid,'tid',tid,'name',name,'main',is_main_thread,'start',start_ts,'end',end_ts)) payload FROM thread WHERE upid=60 UNION ALL SELECT 'slices',json_group_array(json_object('id',s.id,'ts',s.ts,'dur',s.dur,'name',s.name,'depth',s.depth,'parent',s.parent_id,'track',s.track_id,'type',tr.type,'utid',tr.utid,'upid',tr.upid,'arg_set_id',s.arg_set_id)) FROM slice s JOIN __intrinsic_track tr ON tr.id=s.track_id LEFT JOIN thread th ON th.utid=tr.utid WHERE tr.upid=60 OR th.upid=60 OR (tr.upid=101 AND tr.type IN ('android_actual_frame_timeline','android_expected_frame_timeline')) UNION ALL SELECT 'args',json_group_array(json_object('set',a.arg_set_id,'key',a.key,'int',a.int_value,'str',a.string_value,'real',a.real_value,'type',a.value_type)) FROM args a WHERE a.arg_set_id IN (SELECT s.arg_set_id FROM slice s JOIN __intrinsic_track tr ON tr.id=s.track_id WHERE tr.upid IN (60,101) AND tr.type IN ('android_actual_frame_timeline','android_expected_frame_timeline')) UNION ALL SELECT 'states',json_group_array(json_object('id',st.id,'ts',st.ts,'dur',st.dur,'utid',st.utid,'state',st.state,'cpu',st.cpu,'io_wait',st.io_wait,'blocked_function',st.blocked_function,'waker_utid',st.waker_utid)) FROM thread_state st JOIN thread th ON th.utid=st.utid WHERE th.upid=60 AND (th.is_main_thread=1 OR th.name='RenderThread') UNION ALL SELECT 'clock',json_group_array(json_object('ts',ts,'clock',clock_id,'name',clock_name,'value',clock_value,'snapshot',snapshot_id,'machine',machine_id)) FROM clock_snapshot WHERE clock_id IN (1,3,6) UNION ALL SELECT 'loss',json_group_array(json_object('name',name,'idx',idx,'severity',severity,'source',source,'value',value)) FROM stats WHERE severity IN ('data_loss','error') OR name LIKE '%overrun%' OR name LIKE '%dropped%' OR name LIKE '%discard%' OR name LIKE '%lost%')"
sql=sql.replace('upid=60','upid='+str(ap[0]['upid'])).replace('upid=101','upid='+str(sf[0]['upid'])).replace('IN (60,101)','IN ('+str(ap[0]['upid'])+','+str(sf[0]['upid'])+')')
(O/'02-rows.sql').write_text(sql)
argv=[str(B.parent/'perfetto-v49/trace_processor_shell'),'-Q',sql,str(R/'export/trace.pftrace')]
before={'trace':desc(R/'export/trace.pftrace'),'processor':desc(Path(argv[0]))}
assert before['trace']['sha256']=='2cf7ae6c604327f35c687b0a098b16a02d8c3d41e1c35e5b38a29403362c5d68'
assert before['processor']['sha256']=='6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b'
save('02-rows.dispatch.json',{'argv':argv,'status':'unknown','before':before,'method':'Exact prior ordinary SQL; fresh observed process UPIDs only'})
start=time.monotonic()
with (O/'02-rows.csv').open('xb') as out,(O/'02-rows.stderr').open('xb') as err:r=subprocess.run(argv,stdout=out,stderr=err)
after={'trace':desc(R/'export/trace.pftrace'),'processor':desc(Path(argv[0]))}
save('02-rows.terminal.json',{'exit_code':r.returncode,'elapsed_seconds':time.monotonic()-start,'stdout':desc(O/'02-rows.csv'),'stderr':desc(O/'02-rows.stderr'),'before':before,'after':after,'inputs_unchanged':before==after})
assert r.returncode==0 and before==after
csv.field_size_limit(sys.maxsize)
data={bytes.fromhex(r['section']).decode():json.loads(bytes.fromhex(r['payload'])) for r in csv.DictReader((O/'02-rows.csv').open())}
save('02-rows.json',data)
main=[t for t in data['threads'] if t['main']==1];rt=[t for t in data['threads'] if t['name']=='RenderThread']
assert len(main)==len(rt)==1
print(json.dumps({'rows':{k:len(v) for k,v in data.items()},'main':main,'rt':rt,'clock':data['clock'],'nonzero_loss':[x for x in data['loss'] if x['value']]}))
for i in I:
 lo=int(Decimal(i['uptime_before'].split()[0])*10**9);hi=int(Decimal(i['uptime_after'].split()[0])*10**9)+10**7
 rows=[s for s in data['slices'] if s['utid']==main[0]['utid'] and lo<=s['ts']<hi+500000000 and (s['name'].startswith(('deliverInputEvent','Choreographer#doFrame','ViewRootImpl')) or s['depth']==0)]
 print(json.dumps({'name':i['name'],'bounds':[lo,hi],'candidate_rows':rows}))
