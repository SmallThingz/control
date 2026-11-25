"""Selected pure functions/phase AST with fakes; never imports the controller."""
import ast
import copy
import hashlib
import json
from pathlib import Path
import re

H=Path(__file__).resolve().parent
source=(H/'b13-native-cpu-control-v4.py').read_bytes()
old=(H/'reference-v3.py').read_bytes()
assert hashlib.sha256(old).hexdigest()=='8e712094d0c96aaccf06b890159714b693c3fe0c256ae49a6dbd8be280296259'
a,b=ast.parse(source),ast.parse(old)
dump=lambda n:ast.dump(n,include_attributes=False)
def functions(tree):return {n.name:n for n in tree.body if isinstance(n,ast.FunctionDef)}
def phases(tree):
 return {ast.unparse(n.test):n.body for n in ast.walk(tree) if isinstance(n,ast.If) and ast.unparse(n.test).startswith('phase ==')}
def block(body):return ast.Module(body=body,type_ignores=[])
fa,fb=functions(a),functions(b); pa,pb=phases(a),phases(b)
for name in ('save','run','prop','process'):assert dump(fa[name])==dump(fb[name]),name
for name in ("phase == 'stop'","phase == 'restore'"):assert dump(block(pa[name]))==dump(block(pb[name])),name
# All original export statements remain in order, except its receipt now adds native evidence.
core=[]
for n in pa["phase == 'export'"]:
 text=ast.unparse(n)
 if text.startswith(('final =','baseline =','native =','assert final[','assert native_restoration_verdict','assert tracing_restored_observation','no_native_process(')):continue
 if text.startswith("save('restoration-binding.json'"):
  n=next(x for x in pb["phase == 'export'"] if ast.unparse(x).startswith("save('restoration-binding.json'"))
 core.append(n)
assert dump(block(core))==dump(block(pb["phase == 'export'"]))
ia=ast.parse((H/'root-native-cpu-four-inputs-v4.py').read_bytes())
ib=ast.parse((H/'reference-inputs-v3.py').read_bytes())
assert dump(functions(ia)['structural'])==dump(functions(ib)['structural'])
assert dump(next(n for n in ia.body if isinstance(n,ast.For)))==dump(next(n for n in ib.body if isinstance(n,ast.For)))
cfg=(H/'native-cpu-v4.pending.pbtxt').read_text()
assert cfg.count('target_pid: __FRESH_QA_TGID__')==1
assert 'target_cmdline: "app.smallthingz.control.uiqa.cloud"' in cfg
assert all(x not in cfg for x in ('duration_ms:','max_file_size_bytes:','max_daemon_memory_kb:','additional_cmdline_count:'))
assert 'kernel_frames: false' in cfg and 'frequency: 100' in cfg
sets=[];kills=[]
for n in ast.walk(a):
 if isinstance(n,ast.List) and n.elts and all(isinstance(v,ast.Constant) for v in n.elts):
  vals=[v.value for v in n.elts]
  if vals[0]=='/system/bin/setprop':sets.append(vals[1:])
assert sorted(sets)==sorted([['persist.traced.enable','1'],['persist.traced.enable','0'],['persist.traced.enable','false'],['persist.traced_perf.enable','1'],['persist.traced_perf.enable','0'],['persist.traced_perf.enable','false']])

ns={'re':re,'Path':Path,'hashlib':hashlib,'json':json}
for name in ('NATIVE_RC_SHA','NATIVE_KEYS','TRACING_KEYS','QA_PACKAGE'):
 node=next(n for n in a.body if isinstance(n,ast.Assign) and any(isinstance(t,ast.Name) and t.id==name for t in n.targets))
 ns[name]=ast.literal_eval(node.value)
ns['TRACING_RESTORED']=dict(zip(ns['TRACING_KEYS'],('false','stopped','stopped','stopped')))
exec(compile(block([fa[n] for n in ('native_baseline_allowed','native_restoration_verdict')]),'v4-selected-pure','exec'),ns)
def native(values):return dict(states=dict(zip(ns['NATIVE_KEYS'],values)),init_rc_sha256=ns['NATIVE_RC_SHA'])
base=native(('', 'false','','1'));stopped=native(('stopped','false','','1'))
rows=[]
def check(name,actual,expected=True):rows.append(dict(name=name,actual=actual,expected=expected,passed=actual==expected))
for name,state,expected in (
 ('baseline_never_started',base,True),('baseline_stopped',stopped,True),
 ('foreign_running',native(('running','false','','1')),False),
 ('forced_already',native(('stopped','1','','1')),False),
 ('lazy_active',native(('stopped','false','1','1')),False),
 ('missing_lsm',native(('stopped','false','','')),False)):
 check(name,ns['native_baseline_allowed'](state),expected)
wrong_rc=copy.deepcopy(base);wrong_rc['init_rc_sha256']='0'*64
check('unknown_oem_definition',ns['native_baseline_allowed'](wrong_rc),False)
check('owned_initialized_stopped',ns['native_restoration_verdict'](base,stopped,True)['accepted'])
check('unproved_initialized_transition',ns['native_restoration_verdict'](base,stopped,False)['accepted'],False)
check('stopped_exact',ns['native_restoration_verdict'](stopped,stopped,True)['accepted'])
for name,vals in (('persistent_not_restored',('stopped','','','1')),('lazy_not_restored',('stopped','false','1','1')),('service_still_running',('running','false','','1')),('lsm_changed',('stopped','false','',''))):
 check(name,ns['native_restoration_verdict'](base,native(vals),True)['accepted'],False)

# Evaluate only new mutation-phase bodies with fake observations/transport.
cases=H/'host-cases-01';cases.mkdir(mode=0o700)
for phase in ('native-enable','native-stop','native-property-restore'):
 for fault in ('none','foreign_or_unknown','state_changed'):
  root=cases/(phase+'-'+fault);root.mkdir(mode=0o700)
  def write(rel,value):
   p=root/rel;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(json.dumps(value))
  identity={'synthetic_identity':True};owner={'pid':40001,'uid':9999,'start_ticks':123,'cmdline_sha256':'1'*64,'argv':['/system/bin/traced_perf']}
  write('readiness.json',{'ready':True});write('enable-stage/baseline.json',{'native':base})
  write('restore/result.json',{'restoration_commands_terminal':True,'capture_sessions_remaining':0})
  write('native-owner.json',{'identity':identity,'owner':owner})
  stop_result={'stopped_and_normalized':True,'native':native(('stopped','','','1')),'tracing_states':ns['TRACING_RESTORED']}
  write('native-stop-check/result.json',stop_result)
  write('native-stopped.json',dict(receipt=str(root/'native-stop-check/result.json'),**stop_result))
  writes=[];saved={}
  current={'native-enable':base,'native-stop':native(('running','1','','1')),'native-property-restore':native(('stopped','','','1'))}[phase]
  current=copy.deepcopy(current)
  if fault=='state_changed':current['states']['traced.lazy.traced_perf']='1'
  def absent(label):
   assert fault!='foreign_or_unknown'
  def observed_process(label,expected):
   assert fault!='foreign_or_unknown';assert expected==owner;return owner
  def fake_run(label,argv,*args,**kwargs):
   writes.append(argv);return dict(stdout=b'',stderr=b'',exit_code=0)
  env=dict(ns,ROOT=root,identity=identity,
      readiness=lambda label:{'ready':True},native_observation=lambda label:copy.deepcopy(current),
      no_native_process=absent,native_process=observed_process,
      tracing_restored_observation=lambda label:dict(ns['TRACING_RESTORED']),
      run=fake_run,prop=lambda *args:None,save=lambda name,value:saved.__setitem__(name,value))
  error=None
  try:exec(compile(block(pa["phase == '"+phase+"'"]),'selected-phase','exec'),env)
  except AssertionError:error='held'
  check(phase+'-'+fault,(error is None and len(writes)==1) if fault=='none' else (error=='held' and not writes))
  if fault=='none':
   expected={'native-enable':'1','native-stop':'0','native-property-restore':'false'}[phase]
   check(phase+'-exact-property-write',writes==[['/system/bin/setprop','persist.traced_perf.enable',expected]])

files=[]
for name in ('b13-native-cpu-control-v4.py','native-cpu-v4.pending.pbtxt','root-native-cpu-four-inputs-v4.py','reference-v3.py','reference-inputs-v3.py','binding.pending.json'):
 raw=(H/name).read_bytes();files.append(dict(path=name,bytes=len(raw),sha256=hashlib.sha256(raw).hexdigest()))
result=dict(status='PASS' if all(r['passed'] for r in rows) else 'FAIL',controls=len(rows),passed=sum(r['passed'] for r in rows),results=rows,files=files,
 original_run_save_prop_process_ast_identical=True,original_stop_restore_ast_identical=True,original_export_checks_preserved_in_order=True,
 original_input_structural_and_two_cycle_loop_ast_identical=True,only_two_property_keys_written=True,
 controller_imported=False,device_calls=False,subprocesses=False,actual_native_capture=False,
 limits='Synthetic pure/selected-phase controls; OEM property permission, actual daemon startup/unwinding and service settlement require root admission and actual evidence.')
(H/'host-controls-result.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result,indent=2))
raise SystemExit(0 if result['status']=='PASS' else 1)
