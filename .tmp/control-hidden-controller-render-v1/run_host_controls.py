"""Compile exact extracted controller methods once; run focused host controls only."""
from pathlib import Path
import datetime, hashlib, json, os, re, subprocess

HERE=Path(__file__).resolve().parent
REPO=HERE.parents[1]
BASE='01be3f8e1f87b9a7668b64a2ab84df34ff406583'
FILE='app/src/main/java/dev/aicore/app/phone/PhoneActivity.kt'
def sha(b):return hashlib.sha256(b).hexdigest()
before=subprocess.check_output(['git','show',BASE+':'+FILE],cwd=REPO).decode()
after=(REPO/FILE).read_text()
start='    private fun renderController() {\n'
guard='        if (!externalBridge) {\n            controllerSection.visibility = View.GONE\n            return\n        }\n'
assert before.count(start)==1 and after==before.replace(start,start+guard,1)
assert '    private val externalBridge = false\n' in before
def method(s):return s[s.index(start):s.index('    private fun chooseRoot(',s.index(start))].rstrip()
old,new=method(before),method(after)
saved=before[before.index('    private fun savedController('):before.index('    private fun controllerForNormalStart(')].rstrip().replace('private fun','protected fun',1)
variants={'Baseline':old,'Candidate':new,
 'LateGuard':new.replace(guard,'',1).replace('        val stored = savedController()\n','        val stored = savedController()\n'+guard,1),
 'WrongPredicate':new.replace('if (!externalBridge)','if (externalBridge)',1),
 'NoReturn':new.replace('            return\n','',1)}
assert all(v!=new for k,v in variants.items() if k!='Candidate')
fixture=(HERE/'ControllerFixture.kt').read_text()
generated=fixture.replace('// @@SAVED_CONTROLLER@@',saved).replace('// @@VARIANTS@@','\n'.join(
 'class '+name+'(input:Input,failAt:String?=null):Fixture(input,failAt) {\n'+body+'\n    override fun drive()=renderController()\n}' for name,body in variants.items()))
out=HERE/'host-controls-01';out.mkdir();(out/'scratch').mkdir();(out/'classes').mkdir()
kotlin=out/'ControllerFixture.kt';kotlin.write_text(generated)
prior=json.loads(Path('/workspace/kotlin-ui/.worktree/control-icon-density-guard/docs/qa/e17-icon-density-guard-host-result.json').read_text())
cmd=prior['cases'][0]['compile_command'];compiler=cmd[cmd.index('-cp')+1];runtime=cmd[cmd.index('-classpath')+1]
tools={p:sha(Path(p).read_bytes()) for p in set(compiler.split(':')+runtime.split(':'))}
assert all(tools[p]==prior['tool_inputs'][p] for p in tools)
java=cmd[0];env=dict(os.environ,TMPDIR=str(out/'scratch'),TMP=str(out/'scratch'),TEMP=str(out/'scratch'))
jvm=[java,'-XX:-UsePerfData','-Djava.io.tmpdir='+str(out/'scratch')]
result={'schema':'control-hidden-controller-render-host-v1','base_commit':BASE,'base_source_sha256':sha(before.encode()),'candidate_source_sha256':sha(after.encode()),'method_before_sha256':sha(old.encode()),'method_after_sha256':sha(new.encode()),'saved_controller_body_sha256':sha(saved.encode()),'fixture_sha256':sha(fixture.encode()),'generated_sha256':sha(generated.encode()),'runner_sha256':sha(Path(__file__).read_bytes()),'tools':tools,'java':java,'operations':[],'cases':[],'source_change_exactly_four_line_guard':True,'outside_render_controller_byte_identical':True,'literal_external_bridge_false':True,'android_execution':False,'candidate_build':False,'device_actions':False,'limits':'Exact method bodies with deterministic view/resource/style doubles. No Android layout, accessibility timing, process sampling or speedup claim.'}
def save():(out/'result.json').write_text(json.dumps(result,indent=2)+'\n')
def run(name,argv):
    row={'name':name,'argv':argv,'started':datetime.datetime.now(datetime.timezone.utc).isoformat(),'status':'unknown'};result['operations'].append(row);save()
    p=subprocess.run(argv,cwd=HERE,env=env,capture_output=True)
    for n in ('stdout','stderr'):
        data=getattr(p,n);(out/(name+'.'+n)).write_bytes(data);row[n]={'bytes':len(data),'sha256':sha(data)}
    row.update(exit_code=p.returncode,status='terminal');save();return p
p=run('compile',jvm+['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',str(out/'classes'),str(kotlin)])
if p.returncode:print(p.stderr.decode());raise SystemExit(p.returncode)
for name in ['candidate','baseline-work-control','late-guard','wrong-predicate','no-return']:
    p=run(name,jvm+['-cp',str(out/'classes')+':'+runtime,'ControllerFixtureKt',name])
    matches=re.findall(r'RESULT passed=(\d+) failed=(\d+) enabled_failed=(\d+)',p.stdout.decode());assert len(matches)==1
    passed,failed,enabled_failed=map(int,matches[0]);ok=(p.returncode==0 and failed==0) if name=='candidate' else (p.returncode!=0 and failed>0)
    if name=='baseline-work-control':ok=ok and enabled_failed==0
    row={'name':name,'passed':passed,'failed':failed,'enabled_failed':enabled_failed,'expected_rejection':name!='candidate','control_passed':ok};result['cases'].append(row);save();print(json.dumps(row),flush=True)
result['tool_inputs_unchanged']=all(sha(Path(p).read_bytes())==h for p,h in tools.items())
result['all_controls_passed']=result['tool_inputs_unchanged'] and all(x['control_passed'] for x in result['cases'])
save();print('RESULT',sha((out/'result.json').read_bytes()),result['all_controls_passed'],flush=True)
raise SystemExit(0 if result['all_controls_passed'] else 1)
