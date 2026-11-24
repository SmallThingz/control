"""Read existing host receipts; stream-select JUnit metadata, never decode metric exports."""
from pathlib import Path
import base64,hashlib,json,re
P=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-diagnostic-01')
RAW_SHA='814280c82b54a79aebfced6c6e907913ac82d9e01ef0c97c6e05dd6a0ff9a503'
inspect=P/'export-inspection-01'
receipt_specs=[
 ('terminal.json',P/'terminal.json','3e11c6ca52e03ff3d6c655bb200b860a7d5e88855c170c49f2b1301a83f1a088'),
 ('root-reconciliation.json',P/'root-reconciliation.json','f509a3f2e2721cf990b47fa670a45dc12c85251e7afdcbb72aa1d2e43489c118'),
 ('retrieval.json',inspect/'control-perf-export-ztlabr98/retrieval.json','2d56dc8eca04e0d5b117a75f43b53f813188497d3561fa06306aeeb4686506c6'),
 ('diagnostic-report.json',inspect/'diagnostic-report.json','22a6ee4600b25a08a963840ea354f3e4d526d81477ce790c9be4a7f7792d7951')]
receipts=[]
for name,pin,expected in receipt_specs:
    b=pin.read_bytes();assert hashlib.sha256(b).hexdigest()==expected
    receipts.append(dict(name=name,rd_path=str(pin),bytes=len(b),sha256=expected,base64=base64.b64encode(b).decode()))
strict_path=inspect/'strict-attempt.json'
b=strict_path.read_bytes();assert hashlib.sha256(b).hexdigest()=='53eef60794ec0b9b017d1f3e74310857f8e08e50bc2c78e3651ec4b6319f9b74'
old=json.loads(b)
strict=dict(rd_path=str(strict_path),bytes=len(b),sha256=hashlib.sha256(b).hexdigest(),issues=old['issues'],failures=old['failures'],canonical_preserved_on_rd=True,full_file_copied=False)
boolean_keys={'physical_cleanup_complete','physical_ime_selection_unchanged','physical_launch_contract_complete','perf_workload_complete','perf_functional_work_complete','perf_recorder_closed','perf_tasks_closed','physical_performance_acceptance'}
integer_keys={'current','numtests','qa_target_uid','physical_owned_activities','physical_owned_task_id','physical_rejected_creations'}
keep_status={'class','test','current','numtests','qa_phase','perf_workload_version','perf_mode','perf_idle_status','perf_intended_geometry','perf_failures_json'}|boolean_keys
keep_result={'admitted_existing_ime','controlqa_geometry','operator_library_revision','operator_source_revision','physical_window_contract','physical_launch_scope','qa_artifact_verifier','qa_contract','qa_mode','qa_selection','qa_target_package','qa_test_package','verified_app_sha256','verified_test_sha256','verified_certificate_sha256'}|boolean_keys|integer_keys
def typed(k,v):
    if k in boolean_keys:
        assert v in ('true','false');return v=='true'
    if k in integer_keys:
        assert re.fullmatch(r'\d+',v);return int(v)
    if k=='perf_failures_json':return json.loads(v)
    return v
f=P/'instrument.stdout';before=f.stat();h=hashlib.sha256();size=0;blocks=[];current={};first=None;final={};codes=[];summary=[];line_count=0
with f.open('rb') as stream:
    for number,raw in enumerate(stream,1):
        h.update(raw);size+=len(raw);line_count=number
        line=raw.decode('utf-8').rstrip('\r\n')
        if line.startswith('INSTRUMENTATION_STATUS: '):
            k,sep,v=line[len('INSTRUMENTATION_STATUS: '):].partition('=')
            if sep and k in keep_status:
                current[k]=typed(k,v)
                if first is None:first=number
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            code=int(line.split(': ',1)[1])
            if 'test' in current or current.get('qa_phase')=='perf_capture_finished':
                blocks.append(dict(first_line=first,status_code_line=number,status_code=code,fields=current))
            current={};first=None
        elif line.startswith('INSTRUMENTATION_RESULT: '):
            k,sep,v=line[len('INSTRUMENTATION_RESULT: '):].partition('=')
            if sep and k in keep_result:
                assert k not in final;final[k]=dict(line=number,value=typed(k,v))
        elif re.fullmatch(r'Time: \d+(?:\.\d+)?',line):
            summary.append(dict(line=number,kind='junit_seconds',value=float(line.split(': ')[1]),raw_line=line))
        elif re.fullmatch(r'OK \(\d+ tests?\)',line):
            summary.append(dict(line=number,kind='junit_ok_count',value=int(re.search(r'\d+',line)[0]),raw_line=line))
        elif line.startswith('INSTRUMENTATION_CODE: '):
            codes.append(dict(line=number,value=int(line.split(': ',1)[1]),raw_line=line))
after=f.stat()
assert (before.st_size,before.st_mtime_ns,before.st_ctime_ns)==(after.st_size,after.st_mtime_ns,after.st_ctime_ns)
assert size==4228059 and h.hexdigest()==RAW_SHA
named=[x for x in blocks if 'test' in x['fields']]
names=['fixedModesRejectFiltersAndKeepSnapshotAccounting','retainedPhysicalAppWorkloadV3']
assert [(x['status_code'],x['fields']['test']) for x in named]==[(1,names[0]),(0,names[0]),(1,names[1]),(0,names[1])]
assert all(x['fields']['class']=='dev.aicore.app.phone.qa.ControlPhysicalPerfTest' for x in named)
assert [x['value'] for x in codes]==[-1]
assert [x['value'] for x in summary if x['kind']=='junit_seconds']==[153.668]
assert [x['value'] for x in summary if x['kind']=='junit_ok_count']==[2]
capture=[x for x in blocks if x['fields'].get('qa_phase')=='perf_capture_finished'];assert len(capture)==1
extract=dict(schema='control-usb-active-diagnostic-typed-junit-v1',source=dict(rd_path=str(f),bytes=size,sha256=h.hexdigest(),line_count=line_count,full_raw_copied=False),named_status_blocks=named,capture_finished=capture[0],final_result_fields=final,junit_summary=summary,instrumentation_terminal=codes,metric_chunks_decoded=False,limits='Typed selection from original stdout, not a reconstructed full transcript or metric acceptance')
profile=json.loads((P/'profile.json').read_text());ad=json.loads((P/'admission.json').read_text())
public=dict(schema='control-usb-active-diagnostic-public-receipt-v1',source_attempt=str(P),profile=profile,profile_source_sha256=hashlib.sha256((P/'profile.json').read_bytes()).hexdigest(),driver_sha256=ad['driver_sha256'],device=ad['device'],fit_reference_sha256=ad['fit_sha256'],selected_ime=ad['selected_ime'],raw_stdout=extract['source'],stderr=dict(rd_path=str(P/'instrument.stderr'),bytes=(P/'instrument.stderr').stat().st_size,sha256=hashlib.sha256((P/'instrument.stderr').read_bytes()).hexdigest()),root_reported_cycles=dict(navigation=100,edit=100,theme=100,total=300,basis='Root completion/decode handoff; metric payloads not decoded by this archivist'),strict_attempt_reference=strict,existing_decode_directory=str(inspect/'control-perf-export-ztlabr98'),archive_action='Host reads and typed JUnit selection only; reused existing decode and reports',performance_acceptance=False,campaign_slot=False,production_ready=False,device_actions=False)
print(json.dumps(dict(exact_receipts=receipts,junit_extract=extract,public_receipt=public),separators=(',',':')))
