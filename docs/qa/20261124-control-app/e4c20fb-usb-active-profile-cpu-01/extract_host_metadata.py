"""Archive host metadata and selected small files only; no recorder/analyzer/device action."""
from pathlib import Path
import base64,gzip,hashlib,json,re,stat
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
A=B/'active-profile-cpu-01'; C=B/'cpu-profile-capture-01'
rows=[]
for lane,p,names in [('workload',A,['terminal.json','root-reconciliation.json','profile.json']),('cpu-profile',C,sorted(f.name for f in C.iterdir() if f.is_file() and f.name not in ('perf.data','host-report-help.stdout','host-report-help.stderr')))]:
    for name in names:
        f=p/name;assert not f.is_symlink();before=f.stat();b=f.read_bytes();after=f.stat()
        assert (before.st_size,before.st_mtime_ns,before.st_ctime_ns)==(after.st_size,after.st_mtime_ns,after.st_ctime_ns)
        rows.append(dict(lane=lane,path=name,rd_path=str(f),bytes=len(b),sha256=hashlib.sha256(b).hexdigest(),mode=oct(stat.S_IMODE(before.st_mode)),base64=base64.b64encode(b).decode()))
raw=A/'instrument.stdout';h=hashlib.sha256();size=0;current={};blocks=[];final={};codes=[];summary=[];start_line=None
keys={'class','test','numtests','current','qa_phase','perf_workload_complete','perf_functional_work_complete','perf_recorder_closed','perf_tasks_closed','perf_failures_json','perf_idle_status','perf_mode','physical_performance_acceptance'}
finalkeys={'physical_cleanup_complete','physical_ime_selection_unchanged','physical_launch_contract_complete','physical_owned_activities','physical_owned_task_id','physical_rejected_creations','qa_target_uid','qa_target_package','qa_test_package','qa_selection','qa_contract','qa_mode','verified_app_sha256','verified_test_sha256','verified_certificate_sha256','operator_source_revision','operator_library_revision','controlqa_geometry','physical_window_contract','admitted_existing_ime'}
before=raw.stat()
with raw.open('rb') as stream:
    for n,b in enumerate(stream,1):
        h.update(b);size+=len(b);s=b.decode('utf-8').rstrip('\r\n')
        if s.startswith('INSTRUMENTATION_STATUS: '):
            k,sep,v=s[24:].partition('=')
            if sep and k in keys:
                current[k]=v
                if start_line is None:start_line=n
        elif s.startswith('INSTRUMENTATION_STATUS_CODE: '):
            code=int(s.split(': ',1)[1])
            if 'test' in current or current.get('qa_phase')=='perf_capture_finished':blocks.append(dict(first_line=start_line,terminal_line=n,status_code=code,fields=current))
            current={};start_line=None
        elif s.startswith('INSTRUMENTATION_RESULT: '):
            k,sep,v=s[24:].partition('=')
            if sep and k in finalkeys:
                assert k not in final;final[k]=dict(line=n,value=v)
        elif re.fullmatch(r'Time: \d+(?:\.\d+)?',s):summary.append(dict(line=n,kind='seconds',value=float(s.split(': ')[1]),raw=s))
        elif re.fullmatch(r'OK \(\d+ tests?\)',s):summary.append(dict(line=n,kind='tests',value=int(re.search(r'\d+',s)[0]),raw=s))
        elif s.startswith('INSTRUMENTATION_CODE: '):codes.append(dict(line=n,value=int(s.split(': ',1)[1])))
after=raw.stat();assert (before.st_size,before.st_mtime_ns,before.st_ctime_ns)==(after.st_size,after.st_mtime_ns,after.st_ctime_ns)
assert h.hexdigest()=='36cb123e7f04ed23c7af2470c9e4efc571c76cd53f0a71246e1ab912082e535f' and size==4230371
named=[x for x in blocks if 'test' in x['fields']]
expected=['fixedModesRejectFiltersAndKeepSnapshotAccounting','retainedPhysicalAppWorkloadV3']
assert [(x['status_code'],x['fields']['test']) for x in named]==[(1,expected[0]),(0,expected[0]),(1,expected[1]),(0,expected[1])]
assert [x['value'] for x in codes]==[-1] and [(x['kind'],x['value']) for x in summary]==[('seconds',154.739),('tests',2)]
extract=dict(source=dict(rd_path=str(raw),bytes=size,sha256=h.hexdigest(),line_count=n,full_raw_copied=False),named_status_blocks=named,capture_finished=[x for x in blocks if x['fields'].get('qa_phase')=='perf_capture_finished'],final_results=final,summary=summary,terminal_codes=codes,metric_chunks_decoded=False)
ad=json.loads((A/'admission.json').read_text());profile=json.loads((A/'profile.json').read_text())
public=dict(schema='control-usb-active-profile-cpu-public-v1',attempt=str(A),profile_capture=str(C),source_stdout=extract['source'],driver_sha256=ad['driver_sha256'],profile=profile,device=ad['device'],profile_plan=ad['diagnostic_profile_plan'],canonical_perf_data=dict(rd_path=str(C/'perf.data'),bytes=1621703,sha256='2e044cdf1f4f25dfb30e77f99ae318f736411be48b09040f97288a314b5d299c',copied_to_cloud=False),performance_acceptance=False,causal_performance_verdict=False,campaign_slot=False,device_actions=False)
print(base64.b64encode(gzip.compress(json.dumps(dict(files=rows,junit_extract=extract,public_receipt=public),separators=(',',':')).encode(),mtime=0)).decode())
