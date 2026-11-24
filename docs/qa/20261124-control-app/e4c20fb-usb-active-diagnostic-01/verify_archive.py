"""Local archive consistency only; no host/device command or metric analyzer invocation."""
import ast,hashlib,json,re
from pathlib import Path
P=Path(__file__).resolve().parent
checks=[]
def check(name,ok):
    checks.append({'name':name,'pass':bool(ok)})
    if not ok:raise AssertionError(name)
def read(n):return json.loads((P/n).read_text())
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
sources=read('receipt-sources.json')
check('exact_four_small_receipts_19792bytes',len(sources)==4 and sum(x['bytes'] for x in sources)==19792)
for r in sources:
    f=P/'receipts'/r['name'];check('exact_receipt:'+r['name'],f.stat().st_size==r['bytes'] and sha(f)==r['sha256'])
for f in P.rglob('*.json'):
    if f.name in ('archive-validation.json','manifest.json'):continue
    json.loads(f.read_text());check('json_parse:'+str(f.relative_to(P)),True)
j=read('junit-extract.json');pub=read('public-receipt.json');terminal=read('receipts/terminal.json');root=read('receipts/root-reconciliation.json');retrieval=read('receipts/retrieval.json');report=read('receipts/diagnostic-report.json');inv=read('source-inventory.json')
raw='814280c82b54a79aebfced6c6e907913ac82d9e01ef0c97c6e05dd6a0ff9a503'
check('raw_canonical_size_hash',j['source']['bytes']==4228059 and j['source']['sha256']==pub['raw_stdout']['sha256']==terminal['stdout_sha256']==root['stdout_sha256']==raw)
check('no_full_raw_or_exports_copied',not any(p.name in ('instrument.stdout','records.jsonl','workload.json','summary.json','home.png','settings.png','strict-attempt.json') for p in P.rglob('*') if p.is_file()) and j['source']['full_raw_copied'] is False and j['metric_chunks_decoded'] is False)
check('original_top_level_inventory',inv['file_count']==16 and next(r for r in inv['files'] if r['path']=='instrument.stdout')['sha256']==raw)
check('empty_stderr_binding',pub['stderr']['bytes']==0 and pub['stderr']['sha256']==terminal['stderr_sha256']=='e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855')
check('known_diagnostic_terminal',terminal['outcome']=='known_shell_exit' and terminal['exit_code']==0 and terminal['errors']==[] and terminal['launch_consumed'] is True and terminal['diagnostic_only'] is True and terminal['runtime_acceptance']=='not_assessed_diagnostic_only')
check('root_19of19',len(root['checks'])==19 and all(v is True for v in root['checks'].values()))
expected=['fixedModesRejectFiltersAndKeepSnapshotAccounting','retainedPhysicalAppWorkloadV3']
check('two_exact_junit_start_pass_pairs',[(b['status_code'],b['fields']['test']) for b in j['named_status_blocks']]==[(1,expected[0]),(0,expected[0]),(1,expected[1]),(0,expected[1])])
check('whole_perf_class',all(b['fields']['class']=='dev.aicore.app.phone.qa.ControlPhysicalPerfTest' and b['fields']['numtests']==2 for b in j['named_status_blocks']))
check('junit_summary_153668_2',[(r['kind'],r['value']) for r in j['junit_summary']]==[('junit_seconds',153.668),('junit_ok_count',2)] and root['junit_tests']==2 and root['junit_seconds']==153.668)
check('instrumentation_terminal_minus1',[r['value'] for r in j['instrumentation_terminal']]==[-1])
f={k:v['value'] for k,v in j['final_result_fields'].items()};c=j['capture_finished']['fields']
check('task37084_cleanup',f['physical_owned_task_id']==root['owned_task']==37084 and f['physical_owned_activities']==1 and f['physical_rejected_creations']==0 and all(f[k] is True for k in ['physical_cleanup_complete','physical_ime_selection_unchanged','physical_launch_contract_complete']))
check('complete_active_capture_no_idle',c['perf_mode']=='perf-active' and c['perf_idle_status']=='not_scheduled' and c['perf_failures_json']==[] and all(c[k] is True for k in ['perf_workload_complete','perf_functional_work_complete','perf_recorder_closed','perf_tasks_closed']) and c['physical_performance_acceptance'] is False)
check('bound_app_observer_geometry',f['verified_app_sha256']==pub['profile']['app_sha256']=='f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e' and f['verified_test_sha256']==pub['profile']['observer_sha256']=='a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6' and f['controlqa_geometry']=='1000x1600@0' and f['physical_window_contract']=='external-floating-fresh-v4')
check('driver_binding',pub['driver_sha256']=='d52cda78d8513d259644dc0441ba268a9bfef6053bb2d84163a96b5e5027ea6f')
check('existing_retrieval_five_exports',retrieval['transport_complete'] is True and len(retrieval['files'])==5 and retrieval['absent']==[])
check('legacy_strict_issue_preserved',report['original_strict_attempt']['issues']==pub['strict_attempt_reference']['issues']==['unsupported floating window contract'] and report['original_strict_attempt']['qualification']=='insufficient' and report['original_strict_attempt']['sha256']==pub['strict_attempt_reference']['sha256']=='53eef60794ec0b9b017d1f3e74310857f8e08e50bc2c78e3651ec4b6319f9b74')
check('legacy_full_file_remains_rd',pub['strict_attempt_reference']['bytes']==283533 and pub['strict_attempt_reference']['full_file_copied'] is False)
check('existing_report_eight_clean_blocks',len(report['blocks'])==8 and all(x['issues']==[] and x['exception'] is None and x['stats']['unsupported_frames']==0 for x in report['blocks'].values()))
check('existing_report_9_accounting_checks',len(report['raw_accounting_checks'])==9 and all(report['raw_accounting_checks'].values()))
check('existing_report_environment_components',all(x['completed_without_exception'] is True for x in report['existing_component_checks'].values()))
check('existing_report_fixed100each',all(report['blocks'][k]['stats']['fixed_work']['exact_completed_work'] is True and report['blocks'][k]['stats']['fixed_work']['completed_cycles']==100 for k in ['navigation-100','settings-edit-100','theme-draft-100']))
check('existing_report_301snapshots',report['summary']['counts']['snapshots_written']==report['workload']['expected_snapshots_on_completion']==301)
check('existing_report_frame_identity',report['frame_identity']['callbacks']==2488 and all(report['frame_identity'][k]==0 for k in ['repeated_nonnegative_ids','duplicate_callbacks_beyond_first','unknown_ids','dropped_sum','unattributed_callbacks']))
check('no_campaign_or_performance_acceptance',root['campaign_slot'] is False and root['performance_acceptance'] is False and root['production_ready'] is False and report['performance_acceptance'] is False and report['production_acceptance'] is False and report['paired_metric_eligibility']=='not_assessed_no_campaign_or_baseline' and pub['campaign_slot'] is False)
ast.parse((P/'extract_host_metadata.py').read_text());check('extraction_source_syntax_only',True)
for rel in re.findall(r'\]\(([^)]+)\)',(P/'README.md').read_text()):
    if rel=='archive-validation.json':continue
    check('readme_link:'+rel,(P/rel).exists())
print(json.dumps({'schema':'control-usb-active-diagnostic-archive-validation-v1','status':'PASS','checks_passed':len(checks),'checks_failed':0,'checks':checks,'scope':'Existing receipt/typed-extract consistency only; no metrics decode/analyzer/runtime rerun','raw_stdout_copied':False,'device_actions':False,'performance_acceptance':False,'campaign_slot':False},indent=2))
