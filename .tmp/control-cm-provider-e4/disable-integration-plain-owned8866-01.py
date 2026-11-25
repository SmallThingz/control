"""One normal Plain fixture enable draft; no consent or Apply yet."""
import hashlib,json,os,re,subprocess,types
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
def load(name,sha):
    p=B/'code'/name; data=p.read_bytes()
    assert hashlib.sha256(data).hexdigest()==sha
    m=types.ModuleType(name);m.__file__=str(p);exec(compile(data,str(p),'exec'),m.__dict__)
    return m
m=load('update-qa903-once-67d4fe00.py','67d4fe00c4ca981794ce0918d982d8bcfde88e0026a8c8c8c781da520e08dd42')
g=load('continuation_guard_30c01d8b.py','30c01d8b74d66ec2d95101465505072c477fae040128e3199866683eff798ff4')
os.umask(0o077);rt=m.Runtime();c=rt.c
rt.out=B/'cm-qa903-integration-plain-disable-01';rt.out.mkdir(mode=0o700);rt.sample=0
origin=B/'cm-qa903-normal-open-03';ref=B/'cm-qa903-owned8866-resize-02'
launch=json.loads((origin/'launch-terminal.json').read_text());dispatch=json.loads((origin/'dispatch-admission.json').read_text())
binding=json.loads((ref/'binding.json').read_text());core=(B/'code/launch_owned_cm_wide_91adffd3.py').read_bytes()
expected=json.loads((ref/'current-owned.json').read_text());reference=json.loads((B/'cm-qa903-saved-enabled-scroll-03/raw-3.json').read_text())
def front(raw):
 rows=re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
 ids=[i for i,r in enumerate(rows) if r.split(', id=',1)[0]=='1774870 '+c.COMPONENT]
 c.need(len(ids)==1,'main_window_ambiguous')
 selected=rows[:ids[0]+1]
 # Exact observed own-task alpha-zero, empty-region/no-channel surface: only NOT_VISIBLE may vary.
 def compare_row(row):
  if row.startswith('MaskDark_8866#135753, id=135753, displayId=0, ') and all(x in row for x in (', alpha=0,', ', frame=[64,350][1156,1204],', ', touchableRegion=<empty>,', ', ownerPid=2918, ownerUid=1000,', ', token=0x0,')):
   m=re.search(r'inputConfig=([^,]+),',row)
   if m and set(m.group(1).split(' | ')) in ({'NO_INPUT_CHANNEL','TRUSTED_OVERLAY'},{'NO_INPUT_CHANNEL','NOT_VISIBLE','TRUSTED_OVERLAY'}):
    return row[:m.start(1)]+'NO_INPUT_CHANNEL | TRUSTED_OVERLAY'+row[m.end(1):]
  return row
 return [compare_row(row) for row in selected]
def observe(snapshot):
 rt.collect();raw=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text())
 current=g.observe(core,raw,snapshot,binding,launch,dispatch)
 c.need(all(current[k]==expected[k] for k in ('focus','input','logical_bounds','display0_transform')),'current_owned_geometry_changed')
 c.need(front(raw)==front(reference),'current_front_changed')
 return current
result=dict(status='held',tap_attempted=False,action='Select saved Plain fixture OFF draft',original_direct07_passed=False)
try:
 snapshot=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',snapshot)
 f=load('feature_flow.py','edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef')
 fixture=f.package_identity(rt.original.q,f.FIXTURE,f.FIXTURE_SHA);c.need(fixture['uid']==10714,'fixture_uid_changed');c.save(rt.out,'fixture-identity.json',fixture)
 first=observe(snapshot)
 fresh_xml=rt.out/'pre-input-hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(fresh_xml)],capture_output=True);c.save(rt.out,'pre-hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=fresh_xml.exists()))
 c.need(u.returncode==0 and fresh_xml.exists() and hashlib.sha256(fresh_xml.read_bytes()).hexdigest()=='b00c3fb18ca0560050be41cd6beaa4f0b1a2a5f3c7d9577f34898401a359d2a9','current_settings_hierarchy_changed')
 import xml.etree.ElementTree as ET
 nodes=list(ET.fromstring(fresh_xml.read_bytes()).iter('node'));descriptions={}
 for variant,pid in f.PROVIDERS.items():
  rows=[n for n in nodes if n.get('content-desc','').startswith('Control MCP QA fixture\n'+pid)]
  c.need(len(rows)==1 and rows[0].get('checkable')=='true' and rows[0].get('checked')==('true' if variant=='plain' else 'false') and rows[0].get('enabled')=='true','fixture_committed_states_changed')
  expected_description='Control MCP QA fixture\n'+pid+('\n\nFrom this integration: '+f.DESCRIPTIONS[variant] if f.DESCRIPTIONS[variant] else '')
  c.need(rows[0].get('content-desc')==expected_description,'fixture_description_or_pending_state_changed')
  descriptions[variant]={'expected_equal':True,'description_utf8_bytes':len(f.DESCRIPTIONS[variant].encode())}
 c.save(rt.out,'actual-description-check.json',descriptions);result['description_checks']=descriptions
 second=observe(snapshot)
 c.need(first['focus']==second['focus'] and first['input']==second['input'],'fresh_input_changed')
 review=dict(input_sha256=second['input_sha256'],window='1774870',point=[1043,1006],unobscured=True,visual_evidence_sha256='85c8e45ccf0e5ff729b5d28aa3e053897dc96b1130bdba8a79370a3102c46753',basis='Operator viewed Settings PNG: Plain fixture switch at1043,1006 fully visible in settled physical PNG; logical XML bounds are clipped and NOT used as coordinates; fresh exact hierarchy and current front/frame/focus unchanged')
 plan=g.input_point(second,1043,1006,review);c.save(rt.out,'dispatch-admission.json',second);c.save(rt.out,'point-review.json',review);c.save(rt.out,'tap-unknown.json',plan)
 result['tap_attempted']=True
 r=subprocess.run(plan['argv'],capture_output=True);terminal=dict(argv=plan['argv'],exit_code=r.returncode,stdout=r.stdout.decode(),stderr=r.stderr.decode());c.save(rt.out,'tap-terminal.json',terminal)
 c.need(r.returncode==0 and not r.stderr,'tap_terminal_unknown')
 current=observe(snapshot);c.save(rt.out,'post-input-owned.json',current)
 xml=rt.out/'hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(xml)],capture_output=True);c.save(rt.out,'hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=xml.exists()))
 current=observe(snapshot);c.save(rt.out,'settled-owned.json',current)
 screen=rt.out/'screen-private.png';rt.original.command('/system/bin/screencap','-p',str(screen));data=screen.read_bytes()
 result.update(status='normal_integration_toggle_terminal_observed',terminal=terminal,screenshot=dict(path=str(screen),sha256=hashlib.sha256(data).hexdigest(),bytes=len(data)),hierarchy=dict(path=str(xml),exists=xml.exists(),sha256=hashlib.sha256(xml.read_bytes()).hexdigest() if xml.exists() else None),visual_settings_acceptance=False)
except Exception as e:
 result.update(status='held_after_tap' if result['tap_attempted'] else 'held_before_tap',reason=str(e) if isinstance(e,(c.Hold,m.Hold,ValueError)) else type(e).__name__)
finally:
 c.save(rt.out,'result.json',result);print(json.dumps(result,sort_keys=True),flush=True)
raise SystemExit(0 if result['status']=='normal_integration_toggle_terminal_observed' else 1)
