"""Local archive consistency only. Does not execute extraction, recording, reports or device tools."""
from pathlib import Path
import ast,hashlib,json,re
P=Path(__file__).resolve().parent;C=P/'receipts/cpu-profile';W=P/'receipts/workload'
checks=[]
def check(name,ok):
    checks.append({'name':name,'pass':bool(ok)})
    if not ok:raise AssertionError(name)
def read(p):return json.loads(p.read_text())
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
index=read(P/'receipt-sources.json');follow=read(P/'followup-source.json');inventories=read(P/'source-inventories.json')
check('initial_small_receipts34_51146bytes',len(index)==34 and sum(r['bytes'] for r in index)==51146)
for r in index:
    f=P/'receipts'/r['lane']/r['path'];check('receipt_hash:'+r['lane']+'/'+r['path'],f.stat().st_size==r['bytes'] and sha(f)==r['sha256'])
f=P/follow['archive_path'];check('followup_exact87bytes',f.stat().st_size==follow['bytes']==87 and sha(f)==follow['sha256']=='6524d55c58b82e6b7ddb792c789fb73f14c2f89ef3f8e61b3b8eb81d9386cc7b')
check('initial_inventory_unchanged_scope',[v['file_count'] for v in inventories]==[16,34] and all('policy-after-workload.json'!=r['path'] for v in inventories for r in v['files']) and follow['original_inventory_unchanged'] is True)
for f in P.rglob('*.json'):
    if f.name in ('manifest.json','archive-validation.json'):continue
    read(f);check('json_parse:'+str(f.relative_to(P)),True)
pub=read(P/'public-receipt.json');j=read(P/'junit-extract.json');o=read(P/'observations.json');root=read(W/'root-reconciliation.json');term=read(W/'terminal.json')
check('raw_hash_and_size',j['source']['sha256']==pub['source_stdout']['sha256']==root['stdout_sha256']==term['stdout_sha256']=='36cb123e7f04ed23c7af2470c9e4efc571c76cd53f0a71246e1ab912082e535f' and j['source']['bytes']==4230371)
check('no_large_payloads_copied',not any(f.name in ('perf.data','instrument.stdout') for f in P.rglob('*')) and pub['canonical_perf_data']['copied_to_cloud'] is False and j['source']['full_raw_copied'] is False)
check('root15of15',len(root['checks'])==15 and all(v is True for v in root['checks'].values()))
check('known_diagnostic_workload_terminal',term['exit_code']==0 and term['errors']==[] and term['outcome']=='known_shell_exit' and term['diagnostic_only'] is True and term['runtime_acceptance']=='not_assessed_diagnostic_only')
expected=['fixedModesRejectFiltersAndKeepSnapshotAccounting','retainedPhysicalAppWorkloadV3']
check('exact_two_junit_pairs',[(b['status_code'],b['fields']['test']) for b in j['named_status_blocks']]==[(1,expected[0]),(0,expected[0]),(1,expected[1]),(0,expected[1])])
check('whole_class_only',all(b['fields']['class']=='dev.aicore.app.phone.qa.ControlPhysicalPerfTest' and b['fields']['numtests']=='2' for b in j['named_status_blocks']))
check('junit154739_two_terminal_minus1',[(b['kind'],b['value']) for b in j['summary']]==[('seconds',154.739),('tests',2)] and [b['value'] for b in j['terminal_codes']]==[-1] and root['junit_seconds']==['154.739'])
final={k:v['value'] for k,v in j['final_results'].items()}
check('task37096_cleanup',final['physical_owned_task_id']=='37096' and all(final[k]=='true' for k in ['physical_cleanup_complete','physical_ime_selection_unchanged','physical_launch_contract_complete']))
check('uncapped_full_workload_separate15s_profile',pub['profile_plan']['full_workload_preserved'] is True and pub['profile_plan']['profile_seconds']==15 and pub['profile_plan']['test_runtime_cap'] is None)
rec=read(C/'record.terminal.json');unk=read(C/'record.unknown.json');err=(C/'record.stderr').read_text()
check('record_known_exit0_nonempty_stderr_preserved',rec['exit_code']==0 and rec['stderr_bytes']==(C/'record.stderr').stat().st_size==414 and rec['stdout_bytes']==(C/'record.stdout').stat().st_size==0 and rec['retry_allowed'] is False)
check('duration14983',re.findall(r'Recorded for ([0-9.]+) seconds',err)==['14.983'])
check('samples3317_lost347kernel',re.findall(r'Samples recorded: ([\d,]+)\. Samples lost: (\d+) \(kernelspace: (\d+), userspace: (\d+)\)',err)==[('3,317','347','347','0')] and root['profile_samples']==3317 and root['profile_lost_samples']==347)
check('all_three_parse_errors_preserved',err.count('Error parsing trace property: Not a number: false')==3 and o['capture']['trace_property_parse_errors']==3)
pre=read(C/'preflight-failure-01.json');identity=read(C/'identity-preflight-reconcile.json');cmd=identity['cmdline']['stdout']
check('original_failure_not_dispatched',pre['outcome']=='not_dispatched' and pre['reason']=='cmdline_has_standard_trailing_nul_padding')
check('exact_name_plus_nul_padding',cmd.split('\0')[0]=='app.smallthingz.control.uiqa.cloud' and len(cmd.split('\0'))>1 and all(x=='' for x in cmd.split('\0')[1:]))
check('record_no_retry_after_predispatch_correction',unk['retry_allowed'] is False and unk['target']==read(C/'target-before.json') and unk['test_runtime_cap'] is None)
before=read(C/'target-before.json');after=read(C/'target-after.json')
check('same_phone_target_birth_before_after',before==after and before['pid']==27678 and before['uid']==11519 and before['start_ticks']==91636221)
a=read(C/'policy-before.json');b=read(C/'policy-after.json');fresh=read(C/'policy-pre-restore.json');rest=read(C/'policy-restored.json');post=read(C/'policy-after-workload.json')
check('original_policy_after_is_different',a!=b and a['max_sample_rate']=='100000' and b['max_sample_rate']=='5000' and o['policy']['after_equals_before'] is False)
check('fresh_changed_policy_matches_before_restore',fresh==b and o['policy']['fresh_pre_restore_equals_changed_after'] is True)
check('restored_and_later_read_match_original',rest==post==a and o['policy']['restored_equals_before'] is True)
check('other_policy_fields_unchanged',all(x['cpu_time_max_percent']=='25' and x['mlock_kb']=='516' for x in [a,b,fresh,rest,post]))
restore=read(C/'policy-restore.unknown.json');end=read(C/'policy-restore.terminal.json')
check('root_restore_terminal_and_no_retry',restore['expected_before']==fresh and restore['expected_after']==a and restore['retry_allowed'] is False and end==dict(exit_code=0,stderr='',stdout=''))
transfer=read(C/'transfer.json');artifact=read(C/'artifact.json')
check('canonical_perf_identity',transfer['bytes']==1621703 and transfer['sha256']==pub['canonical_perf_data']['sha256']=='2e044cdf1f4f25dfb30e77f99ae318f736411be48b09040f97288a314b5d299c' and artifact['sha256sum'].startswith(transfer['sha256']+'  '))
for name in ['thread-totals','self-symbols','main-children']:
    result=read(C/(name+'.result.json'));out=C/(name+'.stdout');error=C/(name+'.stderr')
    check('retained_report:'+name,result['exit_code']==0 and result['stdout_bytes']==out.stat().st_size and result['stdout_sha256']==sha(out) and result['stderr_bytes']==error.stat().st_size==0)
check('no_performance_causal_or_campaign_acceptance',pub['performance_acceptance'] is False and pub['causal_performance_verdict'] is False and pub['campaign_slot'] is False and root['performance_acceptance'] is False and root['production_ready'] is False)
ast.parse((P/'extract_host_metadata.py').read_text());check('extraction_source_syntax_only',True)
for rel in re.findall(r'\]\(([^)]+)\)',(P/'README.md').read_text()):
    if rel=='archive-validation.json':continue
    check('readme_link:'+rel,(P/rel).exists())
print(json.dumps({'schema':'control-usb-active-profile-cpu-archive-validation-v1','status':'PASS','checks_passed':len(checks),'checks_failed':0,'checks':checks,'scope':'Retained bytes/results consistency only; no recording/report/test/build/device rerun','original_policy_mismatch_preserved':True,'followup_original_inventory_unchanged':True,'large_raw_copied':False,'performance_acceptance':False},indent=2))
