"""Read-only archive consistency checks; never imports or executes a device driver."""
import hashlib,json,re
from pathlib import Path
P=Path(__file__).resolve().parent
R=P/'receipts'
checks=[]
def check(name,condition):
    checks.append({'name':name,'pass':bool(condition)})
    if not condition:raise AssertionError(name)
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def read(n):return json.loads((R/n).read_text())
inv=json.loads((P/'source-inventory.json').read_text())
check('exact16_source_files_55115bytes',inv['file_count']==16 and inv['total_bytes']==55115)
check('no_missing_or_extra_raw_receipts',set(x.name for x in R.iterdir())=={x['path'] for x in inv['files']})
for x in inv['files']:
    f=R/x['path'];check('raw_hash_size:'+x['path'],digest(f)==x['sha256'] and f.stat().st_size==x['bytes'])
for f in sorted(P.rglob('*.json')):
    if f.name in ('manifest.json','archive-validation.json'):continue
    json.loads(f.read_text());check('json_parse:'+str(f.relative_to(P)),True)
term=read('terminal.json');recon=read('root-reconciliation.json');ad=read('admission.json');profile=read('profile.json');invocation=read('invocation.json')
stdout=(R/'instrument.stdout').read_text();stderr=(R/'instrument.stderr').read_bytes()
check('complete_host_terminal',term['outcome']=='known_shell_exit' and term['exit_code']==0 and term['errors']==[] and term['launch_consumed'] is True)
check('raw_stream_terminal_and_reconciliation_bindings',term['stdout_sha256']==recon['stdout_sha256']==digest(R/'instrument.stdout') and term['stderr_sha256']==digest(R/'instrument.stderr') and stderr==b'')
check('original_pending_terminal_preserved',term['runtime_acceptance']=='pending_complete_root_review')
check('later_root_bounded_pass_16of16',recon['status']=='bounded_physical_ime_pass' and len(recon['checks'])==16 and all(v is True for v in recon['checks'].values()))
blocks=[];current={}
for line in stdout.splitlines():
    if line.startswith('INSTRUMENTATION_STATUS: '):
        key,sep,value=line[len('INSTRUMENTATION_STATUS: '):].partition('=')
        if sep:current[key]=value
    elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
        blocks.append((int(line.split(': ',1)[1]),current));current={}
named=[(code,b.get('class'),b.get('test')) for code,b in blocks if 'class' in b or 'test' in b]
cls='dev.aicore.app.phone.qa.ControlPhysicalImeSmokeTest';method='actualEmptySettingsEditorBindsExistingImeOnPhysicalDisplay'
check('one_exact_named_junit_start_and_pass',named==[(1,cls,method),(0,cls,method)])
check('junit_summary_and_terminal',stdout.count('OK (1 test)')==1 and stdout.count('Time: 1.167')==1 and re.findall(r'^INSTRUMENTATION_CODE: (-?\d+)\s*$',stdout,re.M)==['-1'])
check('root_junit_duration_count',recon['junit_tests']==1 and recon['junit_seconds']==1.167)
phases={b['qa_phase']:b for _,b in blocks if 'qa_phase' in b}
visible=phases['physical_actual_editor_ime_bound_visible'];protocol=phases['physical_app_input_connection_protocol_verified']
check('actual_existing_ime_bound_visible',all(visible[k]=='true' for k in ['physical_editor_empty','physical_editor_focused','physical_ime_accepting_text','physical_ime_served_editor','physical_ime_visible','physical_window_focused']) and visible['physical_ime_inset_bottom']=='305' and visible['physical_evidence_scope']=='actual_app_binding_visibility_only')
check('synthetic_input_connection_scope',protocol['physical_evidence_scope']=='direct_app_input_connection_protocol' and protocol['physical_real_ime_composition_exercised']=='false' and all(protocol[k]=='true' for k in ['physical_app_composing_replacement_verified','physical_app_selection_commit_delete_verified','physical_app_next_focus_verified','physical_app_done_hide_verified','physical_synthetic_draft_restored_empty']))
final={}
for line in stdout.splitlines():
    if line.startswith('INSTRUMENTATION_RESULT: '):
        k,sep,v=line[len('INSTRUMENTATION_RESULT: '):].partition('=')
        if sep:final[k]=v
check('owned_task_cleanup_and_launch_complete',all(final[k]=='true' for k in ['physical_cleanup_complete','physical_ime_selection_unchanged','physical_launch_contract_complete']) and final['physical_owned_task_id']=='37082' and final['physical_owned_activities']=='1' and final['physical_rejected_creations']=='0')
check('actual_app_observer_signer_binding',final['verified_app_sha256']==profile['app_sha256']==recon['app_sha256']=='f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e' and final['verified_test_sha256']==profile['observer_sha256']==recon['observer_sha256']=='a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6' and final['verified_certificate_sha256']=='52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654')
check('separate_observer_target_library_revisions',ad['observer_source_commit']=='dd3080a48a7a317eb1b7935ba13021ab46a8fe1a' and final['operator_source_revision']==profile['source_revision']=='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9' and final['operator_library_revision']==profile['library_revision']=='e17bec64e38a2d4f1758f993dc1199a57b321a1a')
check('geometry_fixed_usb_tuple',profile['dimensions']==dict(content_width_px=1000,content_height_px=1600,density_dpi=421,rotation=0,display_id=0) and profile['launch_rect']==[40,300,1040,1900])
for name in ['probe','launch']:
    r=read(name+'.terminal.json');h=json.loads(r['stdout'])
    check(name+'_terminal_identity',r['exit_code']==0 and r['stderr']=='' and h['uid']==2000 and h['display']==0 and h['windowing_mode']==5 and h['bounds']=='40 300 1040 1900' and h['nonce']==invocation['floating_reference']['nonce'] and h['mode']==name)
    check(name+'_mode_result',h.get('launched') is False if name=='probe' else h.get('start_result')==0)
for name in ['probe','launch','instrument']:check('unknown_receipt_preserved:'+name,read(name+'.unknown.json')['outcome']=='unknown')
before=read('before.json');pre=read('pre-dispatch.json');after=read('after.json')
for name in ['target','observer','focus','ime','external_activity_sha256']:
    check('three_endpoint_equality:'+name,before[name]==pre[name]==after[name])
for name in ['device','production']:check('three_public_endpoint_equality:'+name,before['public'][name]==pre['public'][name]==after['public'][name])
check('existing_ime_binding_not_selection',before['ime']==ad['selected_ime']==recon['existing_ime']==final['admitted_existing_ime'])
check('exact_driver_source',digest(P/'sources/run_ime.py')==ad['driver_sha256']=='10197bb97a55c608bade4c76a2e4e6e39998065ab9ad2c99f58a47192160ac90')
check('exact_driver_peer_review',digest(P/'sources/run-ime-peer-review.md')=='4a03d5f84d120b60e9d26ebf86666163200cdd11d5216ce1385767f8445db366')
check('original_fit_binding_and_snapshot_semantics',digest(P/'sources/manual-fit-original-input.json')==ad['fit_sha256']=='825c9057143ff12efabbdf976b8d6f0a9bf16568a2923242a4796ffdd272e24f' and json.loads((P/'sources/manual-fit-original-input.json').read_text())==read('fit.json'))
check('no_broader_acceptance',recon['physical_performance_acceptance'] is False and recon['production_ready'] is False and term['physical_performance_acceptance'] is False)
check('no_binary_or_image_payloads',not any(x.suffix.lower() in ('.apk','.jar','.png','.jpg','.zip','.tar','.gz') for x in P.rglob('*') if x.is_file()))
links=re.findall(r'\]\(([^)]+)\)',(P/'README.md').read_text())
for rel in links:
    if rel=='archive-validation.json':continue
    check('readme_link:'+rel,(P/rel).exists())
print(json.dumps({'schema':'control-usb-physical-ime-archive-validation-v1','status':'PASS','checks_passed':len(checks),'checks_failed':0,'checks':checks,'scope':'Archive byte/JSON/result consistency only; no device/helper/test/build reruns','source_files':16,'source_bytes':55115,'device_actions':False,'runtime_reruns':False},indent=2))
