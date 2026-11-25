"""Host-only compact public archive; never exports screenshots, XML, or API proofs."""
from pathlib import Path
import datetime,hashlib,json,shutil
ROOT=Path('/workspace/control');S=ROOT/'.tmp/control-cm-segmented-20261125';D=ROOT/'docs/qa/20261125-segmented-cm-ui-01'
D.mkdir(parents=True,exist_ok=False)
shutil.copytree(S/'public-receipts',D/'receipts')
shutil.copy2(S/'terminal-eof-index.json',D/'terminal-eof-index.json')
def read(p):return json.loads((S/'public-receipts'/p).read_text())
u=read('cm-qa3c16-inactive-update-01/result.json');r=read('cm-qa3c16-owned8886-resize-01/result.json');cl=read('cm-qa3c16-close8886-reconcile-01/result.json')
assert u['status']=='inactive_same_key_qa_update_verified' and u['comparison']['checks_passed']
assert cl['qa_activities_absent'] and cl['qa_windows_absent'] and cl['caller_preserved'] and cl['comparison']['checks_passed']
f=read('cm-qa3c16-settings-open-02/result.json');a=read('cm-qa3c16-theme-auto-restore-01/result.json');assert f['hierarchy']['sha256']==a['hierarchy']['sha256']
idx=json.loads((D/'terminal-eof-index.json').read_text());assert all(x['eof_empty'] and x['eof_closed'] and x['terminal_exit']==x['eof_exit'] for x in idx['operations']) and idx['cm_claim_release']['released']
summary={
'schema':1,'source_commit':u['source_revision'],'library_commit':u['library_revision'],
'qa_apk_sha256':u['expected_apk_sha256'],'qa_apk_bytes':34568537,'qa_uid':10716,
'native_test_apk_sha256':'95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a','native_fixture_uid':10743,
'native_methods_passed':2,'native_junit_seconds':0.582,'native_junit_stdout_sha256':'784cbfedc3c043fd9270ea0512bcc36f10695cce5a69ffecb549025fed316417','native_archive_commit':'a4f338b',
'qa_update_verified':True,'qa_update_preservation_checks':u['comparison']['checks'],
'wide_fit':{'task':8886,'logical_bounds':r['owned']['logical_bounds'],'physical_frame':r['owned']['input']['frame'],'observed_scale':0.7,'rotation':0,'effective_density_dpi':464,'home_visually_readable':True,'settings_theme_visually_readable':True,'provider_labels_visibly_spaced_in_captured_view':True},
'normal_theme_dark_then_auto_restoration':True,'theme_restored_hierarchy_sha256':a['hierarchy']['sha256'],'apply_disabled_after_theme_restore':True,
'provider_selection_accepted':False,'provider_undo_accepted':False,
'preserved_failures':[{'operation':'provider draft tap','reason':'ime_input_conflict','tap_attempted':True,'observed_outcome':'empty ChatGPT Tunnel ID editor focused, no text entered'}, {'operation':'first editor Back admission','reason':'owned_empty_editor_changed','input_attempted':False,'observed_format':'UIAutomator text equals hint Tunnel ID'}, {'operation':'second editor Back','reason':'ime_input_conflict after one terminal0 Back','input_attempted':True}, {'operation':'immediate normal task close','reason':'finishing task/window records remained; separate fresh reconciliation passed'}],
'cleanup':{'qa_activities_absent':True,'qa_windows_absent':True,'ime_hidden_in_fresh_collector':True,'caller_restored':True,'preservation_checks_passed':True,'changed_qa_files':cl['comparison']['changed_qa_files'],'normal_close_replayed':False,'cm_claim_released':True,'owned_jobs_all_terminal_empty_eof':True},
'credential_issued_or_entered':False,'settings_apply_or_start_executed':False,'production_updated':False,'global_density_or_font_written':False,
'performance_accepted':False,'connected_mcp_or_recovery_accepted':False,'original_direct07_reclassified':False,
'limits':['Endpoint equality is sampled preservation, not continuous isolation.','Native tests are unattached real-View measurement; physical UI observations are separate.','Provider captured readability does not establish the held selection or Undo.','Historical 8831/preservation/performance and 903 failures remain unchanged.']}
(D/'outcome.json').write_text(json.dumps(summary,indent=2)+'\n')
(D/'README.md').write_text('''# CM spacing candidate: actual outcome\n\nQA **3c16ae6c…**, actual source **01be3f8e… / d3aced…**, installed by one normal same-key update. All twelve declared preservation checks passed. Production was not updated.\n\nThe isolated native fixture **95724a2d…** was freshly installed as UID10743. Exactly the two requested `NativeSegmentedSpacingIntegrationTest` methods passed (`OK (2 tests)`, 0.582s, instrumentation exit0). Its separate source/control/JUnit archive is commit `a4f338b`, `docs/qa/20261125-segmented-spacing-cm-headless/`; no suite was rerun during this archive.\n\nNew owned task8886 was normally resized once to logical `[64,350,1624,1570]`, physical `[64,350,1156,1204]` (1560×1220 →1092×854, observed scale0.7, rotation0, effective464dpi). Home and Settings Theme were visually readable. Normal Dark selection and Auto restoration completed; the final hierarchy exactly equals the original and Apply is disabled. Provider labels were readable and separated in the captured wide view.\n\n**Provider selection/Undo is not accepted.** The subsequent tap held after input with `ime_input_conflict`; a read-only screenshot showed the empty ChatGPT Tunnel ID editor focused. No text, credential, Apply, or Start was sent. The original scroll driver captured its PNG before UIAutomator settled. Its later hierarchy and the pre-tap hierarchy are identical (`a405c5a5…`) and contain no Provider RadioButtons. The tap driver checked this whole-file hash but did not require the intended control to be present. This is a concrete stale-observation/target-admission defect in the diagnostic UI driver, not evidence of an app Provider defect. The exact motion mechanism is not established. Do not reuse that input recipe: capture after settled UI and require the intended control before admitting a point.\n\nThe first owned-editor Back guard held before input because Android reports `text=hint=Tunnel ID`. A narrowly corrected guard admitted one normal Back; its immediate IME post-check still held. One normal close of only task8886 then restored the caller and passed preservation checks, while finishing records remained in the immediate snapshot. A separate read-only reconciliation confirmed all QA activities/windows absent, IME hidden, caller restored and all twelve checks true, with no tracked QA file changes. No closure was replayed. All operation streams drained to empty closed EOF and the CM claim was released.\n\n[Outcome](outcome.json), [terminal/EOF index](terminal-eof-index.json), and [retained structural projection](receipts/retained-ui-structural-projection.json) preserve the distinctions. Raw screenshots, full XML, private state and API proofs remain private; this packet contains public result receipts and artifact hashes. Full MCP/recovery and performance acceptance remain blocked/unaccepted. Old failures are not reclassified.\n''')
files=[]
for p in sorted(D.rglob('*')):
 if p.is_file():
  b=p.read_bytes();files.append(dict(path=str(p.relative_to(D)),bytes=len(b),sha256=hashlib.sha256(b).hexdigest()))
source=[]
for p in sorted(S.glob('*.py')):
 b=p.read_bytes();source.append(dict(path=str(p.relative_to(ROOT)),bytes=len(b),sha256=hashlib.sha256(b).hexdigest()))
(D/'manifest.json').write_text(json.dumps(dict(files=files,executed_or_prepared_local_sources=source,raw_ui_exported=False),indent=2)+'\n')
old=json.loads((S/'status.json').read_text());(S/'status-preparation-history.json').write_text(json.dumps(old,indent=2)+'\n')
(S/'status.json').write_text(json.dumps(dict(updated_utc=datetime.datetime.now(datetime.timezone.utc).isoformat(),phase='Complete bounded run; CM released; host archive',native_tests_passed=2,qa_installed=summary['qa_apk_sha256'],wide_home_theme=True,provider_selection_accepted=False,owned_task=None,claim_held=False,outcome=str((D/'outcome.json').relative_to(ROOT))),indent=2)+'\n')
for p in D.rglob('*.json'):json.loads(p.read_text())
print(json.dumps(dict(archive=str(D),files=len(files)+1,bytes=sum(x['bytes'] for x in files),outcome_sha256=hashlib.sha256((D/'outcome.json').read_bytes()).hexdigest(),checks='JSON/hash/17 terminal-EOF associations; no tests rerun')))
