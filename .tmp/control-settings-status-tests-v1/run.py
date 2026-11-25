#!/usr/bin/env python3
"""Focused exact-source host tests; no Gradle/app build, device, or network."""
from pathlib import Path
import gzip, hashlib, json, os, subprocess

os.umask(0o077)
W=Path(__file__).resolve().parents[2]
H=Path(__file__).resolve().parent
OUT=H/'run-01';OUT.mkdir();(OUT/'scratch').mkdir()
P='app/src/main/java/dev/aicore/app/phone/'
BASE='727ad0688901007dc0d74f3294da8653ad0353cd'
def sha(b):return hashlib.sha256(b).hexdigest()
def descriptor(p):
 b=p.read_bytes();return dict(path=str(p),sha256=sha(b),bytes=len(b))
def base(name):return subprocess.check_output(['git','show',BASE+':'+name],cwd=W).decode()
def section(s,start,end):return s[s.index(start):s.index(end)]
activity=(W/P/'PhoneActivity.kt').read_text();old=base(P+'PhoneActivity.kt')
old_config='        screenFrame.bindTheme(headerTheme)\n        onSettingsEdited()\n        render()'
new_config=old_config.replace('onSettingsEdited()','resetSettingsStatus(draftChanged = false)')
old_method=section(old,'    private fun onSettingsEdited()', '    private fun dismissTunnelKeyboard()')
new_method=section(activity,'    private fun onSettingsEdited()', '    private fun dismissTunnelKeyboard()')
assert old.count(old_config)==1 and activity==old.replace(old_config,new_config,1).replace(old_method,new_method,1)
assert 'private fun onSettingsEdited() = resetSettingsStatus(draftChanged = true)' in new_method
for resource in ('rc_settings_discard_warning','rc_settings_integration_apply_failed','rc_tunnel_apply_failed'):
 assert 'getString(R.string.'+resource+')' in new_method
assert 'shouldClearSettingsDraftStatus(status.text,' in new_method
source=(W/P/'PhoneSettingsDraft.kt').read_text();original_draft=base(P+'PhoneSettingsDraft.kt')
addition=section(source,'/** Apply summaries describe', '/** A system Back warning')
assert source.replace(addition,'',1)==original_draft
policy=section(source,'internal fun shouldClearSettingsDraftStatus(', '/** A system Back warning')
model='package dev.aicore.app.phone\n\n'+policy+'\n'+section(source,'internal class SettingsIntegrationDraft','internal enum class SettingsConsentResult')+'\n'+section(source,'internal class SettingsIntegrationVerification','internal class SettingsThemeDraft')+'\n'+section(source,'internal class SettingsApplyOperation','/** A successful local credential rotation')
body='discardWarning.contentEquals(current) || (draftChanged &&\n    (integrationApplyFailure.contentEquals(current) || applyFailure.contentEquals(current)))'
assert model.count(body)==1
variants={'candidate':model,'original-clear-discard-only':model.replace(body,'discardWarning.contentEquals(current)',1),'clear-every-status':model.replace(body,'true',1)}
test=W/'app/src/test/java/dev/aicore/app/phone/PhoneSettingsStatusTest.kt'
prior=json.loads(Path('/workspace/control/.tmp/control-product-provider-marker-v1/host-controls-01/result.json').read_bytes())
cmd=prior['operations'][0]['argv'];java=cmd[0];compiler=cmd[cmd.index('-cp')+1]
stdlib=[p for p in prior['tools'] if '/kotlin-stdlib/' in p or '/annotations/' in p]
junit='/home/agent/.gradle/caches/modules-2/files-2.1/junit/junit/4.13.2/8ac9e16d933b6fb43bc7f576336b8f4d7eb5ba12/junit-4.13.2.jar'
hamcrest='/home/agent/.gradle/caches/modules-2/files-2.1/org.hamcrest/hamcrest-core/1.3/42a25dc3219429f0e5d060061f71acb49bf010a0/hamcrest-core-1.3.jar'
for p in compiler.split(':')+stdlib:assert sha(Path(p).read_bytes())==prior['tools'][p]
classpath=':'.join(stdlib+[junit,hamcrest])
tools={p:sha(Path(p).read_bytes()) for p in set(compiler.split(':')+stdlib+[junit,hamcrest,java])}
protected=[P+'PhoneMcpProviderSettings.kt',P+'mcp/AndroidMcpClient.kt',P+'mcp/AndroidMcpState.kt',P+'ControlImport.kt']
protected_pins={p:sha(base(p).encode()) for p in protected}
record={'schema':'control-settings-status-host-controls-v1','base':BASE,'inputs':[descriptor(W/P/'PhoneActivity.kt'),descriptor(W/P/'PhoneSettingsDraft.kt'),descriptor(test)],'activity_delta_only_status_reset_and_configuration':True,'draft_delta_only_pure_status_policy':True,'protected_source_pins':protected_pins,'tool_inputs':tools,'operations':[],'cases':[],'limits':'Only new7JUnit tests on exact extracted pure production policy/draft/apply-operation code. Activity wiring statically verified; no Android Activity, pixels or provider ledger runtime claim.','device_actions':False,'network':False,'app_build':False,'compute_timeout':None}
def save(): (OUT/'result.json').write_text(json.dumps(record,indent=2)+'\n')
def run(name,argv):
 op={'name':name,'argv':argv,'status':'unknown'};record['operations'].append(op);save()
 with (OUT/(name+'.stdout')).open('xb') as out,(OUT/(name+'.stderr')).open('xb') as err:
  done=subprocess.run(argv,stdout=out,stderr=err)
 op.update(status='terminal',exit_code=done.returncode,stdout=descriptor(OUT/(name+'.stdout')),stderr=descriptor(OUT/(name+'.stderr')));save();return done.returncode
for name,text in variants.items():
 v=OUT/name;v.mkdir();classes=v/'classes';classes.mkdir();f=v/'StatusProduction.kt';f.write_text(text)
 jvm=[java,'-XX:-UsePerfData','-Xmx384m','-Djava.io.tmpdir='+str(OUT/'scratch')]
 code=run(name+'-compile',jvm+['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',classpath,'-d',str(classes),str(f),str(test)])
 assert code==0,(name,code)
 code=run(name+'-test',jvm+['-cp',str(classes)+':'+classpath,'org.junit.runner.JUnitCore','dev.aicore.app.phone.PhoneSettingsStatusTest'])
 raw=(OUT/(name+'-test.stdout')).read_text()
 expected=(code==0 and 'OK (7 tests)' in raw) if name=='candidate' else (code!=0 and 'Tests run: 7,' in raw)
 record['cases'].append({'name':name,'passed_expected_control':expected,'exit_code':code,'generated_source':descriptor(f)});save()
 print(name,code,expected,raw.splitlines()[-2:],flush=True)
 assert expected,(name,raw)
record['tool_inputs_unchanged']=all(sha(Path(p).read_bytes())==h for p,h in tools.items())
record['input_sources_unchanged']=all(sha(Path(x['path']).read_bytes())==x['sha256'] for x in record['inputs'])
record['all_controls_passed']=all(x['passed_expected_control'] for x in record['cases']) and record['tool_inputs_unchanged'] and record['input_sources_unchanged']
save();print(json.dumps(descriptor(OUT/'result.json')),flush=True)
assert record['all_controls_passed']
