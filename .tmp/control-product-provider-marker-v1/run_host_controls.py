#!/usr/bin/env python3
"""Exact bd555 helper bodies on host filesystem and a counting Context double."""
import hashlib,json,os,re,subprocess
from pathlib import Path

os.umask(0o077)
HERE=Path(__file__).resolve().parent
REPO=Path('/workspace/control')
BASE='bd555487b3c746c65006b606fe1dab2ac7197977'
APP='app/src/main/java/dev/aicore/app/phone/'
def sha(b):return hashlib.sha256(b).hexdigest()
def source(name):return subprocess.check_output(['git','show',BASE+':'+APP+name],cwd=REPO).decode()
def section(s,start,end):return s[s.index(start):s.index(end)]
before=source('ControlImport.kt');after=(HERE/'ControlImport.candidate.kt').read_text()
old='        val marker = settingsDeviceMarker(context)\n        if (pending != null || !CommittedPhoneSettings.markerPresent(marker)) {'
new='        val marker = if (pending == null) settingsDeviceMarker(context) else null\n        if (marker == null || !CommittedPhoneSettings.markerPresent(marker)) {'
assert before.count(old)==1 and after==before.replace(old,new,1)
method=lambda s:section(s,'internal fun tunnelProviderBeforeSettingsRecovery','internal fun settingsRouteRecoveryRequired')
storage=source('ControlStorage.kt');transaction=source('ControlSettingsTransaction.kt')
helpers='\n'.join([
 section(transaction,'internal object CommittedPhoneSettings','// The no-backup device-protected marker'),
 section(before,'private fun readControlJson','private fun JSONObject.flag'),
 section(before,'internal fun readCommittedSettingsString','private fun settingsDeviceMarker'),
 section(before,'private fun settingsDeviceMarker','internal fun tunnelProviderBeforeSettingsRecovery'),
 next(line for line in storage.splitlines() if line.startswith('internal fun deviceStorage')),
 storage[storage.index('internal fun readControlBytes'):],
])
candidate=method(after)
variants={'BaselineProvider':method(before),'CandidateProvider':candidate,
 'NoMarkerProvider':candidate.replace('val marker = if (pending == null) settingsDeviceMarker(context) else null','val marker: File? = null'),
 'NoRollbackProvider':candidate.replace('readCommittedSettingsString(pending, "tunnelProvider", read)','read()')}
assert all(v!=candidate for k,v in variants.items() if k!='CandidateProvider')
fixture=(HERE/'MarkerFixture.kt').read_text()
generated=fixture.replace('// @@HELPERS@@',helpers).replace('// @@VARIANTS@@','\n'.join('object '+k+' {\n'+v+'}\n' for k,v in variants.items()))
output=HERE/'host-controls-01';output.mkdir(mode=0o700);(output/'scratch').mkdir();(output/'classes').mkdir()
kotlin=output/'MarkerFixture.kt';kotlin.write_text(generated)
prior=json.loads(Path('/workspace/kotlin-ui/.worktree/control-icon-density-guard/docs/qa/e17-icon-density-guard-host-result.json').read_text())
cmd=prior['cases'][0]['compile_command'];compiler_cp=cmd[cmd.index('-cp')+1];test_cp=cmd[cmd.index('-classpath')+1]
for p in compiler_cp.split(':')+test_cp.split(':'):assert sha(Path(p).read_bytes())==prior['tool_inputs'][p]
extra=[Path('/home/agent/.gradle/caches/modules-2/files-2.1/com.google.code.gson/gson/2.11.0/527175ca6d81050b53bdd4c457a6d6e017626b0e/gson-2.11.0.jar'),Path('/home/agent/.gradle/caches/modules-2/files-2.1/org.json/json/20250517/d67181bbd819ccceb929b580a4e2fcb0c8b17cd8/json-20250517.jar')]
test_cp+=':'+':'.join(map(str,extra))
tools={p:sha(Path(p).read_bytes()) for p in set(compiler_cp.split(':')+test_cp.split(':'))}
java=cmd[0];jvm=[java,'-XX:-UsePerfData','-Xmx384m','-Djava.io.tmpdir='+str(output/'scratch')]
result={'schema':'control-provider-unused-marker-host-v1','base':BASE,'baseline_sha256':sha(before.encode()),'candidate_sha256':sha(after.encode()),'source_delta_exactly_two_lines':True,'helpers_sha256':sha(helpers.encode()),'fixture_sha256':sha(fixture.encode()),'generated_sha256':sha(generated.encode()),'runner_sha256':sha(Path(__file__).read_bytes()),'tools':tools,'operations':[],'cases':[],'device_actions':False,'application_build':False,'limits':'Exact production branch/rollback/stream helpers on host Files; Context counter double and host Gson JsonReader API. No OEM, Android, latency or speedup claim.'}
def save(): (output/'result.json').write_text(json.dumps(result,indent=2)+'\n')
def run(name,argv):
 row={'name':name,'argv':argv,'status':'unknown'};result['operations'].append(row);save()
 completed=subprocess.run(argv,capture_output=True)
 for stream in ('stdout','stderr'):
  raw=getattr(completed,stream);(output/(name+'.'+stream)).write_bytes(raw);row[stream]={'sha256':sha(raw),'bytes':len(raw)}
 row.update(status='terminal',exit_code=completed.returncode);save();return completed
compiled=run('compile',jvm+['-cp',compiler_cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',test_cp,'-d',str(output/'classes'),str(kotlin)])
if compiled.returncode:print(compiled.stderr.decode());raise SystemExit(1)
for variant in ('candidate','baseline-work-control','skip-locked-marker','skip-rollback'):
 c=run(variant,jvm+['-cp',str(output/'classes')+':'+test_cp,'MarkerFixtureKt',variant,str(output/variant)])
 match=re.findall(r'RESULT passed=(\d+) failed=(\d+)',c.stdout.decode());assert len(match)==1
 passed,failed=map(int,match[0]);ok=(c.returncode==0 and failed==0) if variant=='candidate' else (c.returncode!=0 and failed>0)
 result['cases'].append({'variant':variant,'passed':passed,'failed':failed,'expected_rejection':variant!='candidate','control_passed':ok});save();print(result['cases'][-1],flush=True)
result['tool_inputs_unchanged']=all(sha(Path(p).read_bytes())==h for p,h in tools.items())
result['all_controls_passed']=all(c['control_passed'] for c in result['cases']) and result['tool_inputs_unchanged'];save()
print('RESULT',sha((output/'result.json').read_bytes()),result['all_controls_passed'],flush=True)
raise SystemExit(0 if result['all_controls_passed'] else 1)
