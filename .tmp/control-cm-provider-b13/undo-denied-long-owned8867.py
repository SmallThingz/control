"""One normal Undo of the denied long-fixture draft; no provider reset."""
import hashlib,json,os,re,subprocess,types
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
def load(name,sha):
    p=B/'code'/name; data=p.read_bytes()
    assert hashlib.sha256(data).hexdigest()==sha
    m=types.ModuleType(name);m.__file__=str(p);exec(compile(data,str(p),'exec'),m.__dict__)
    return m
m=load('update-qab13-once-74029e00.py','74029e00efae6e986fc65cdb15de01ece0bdd0dc75ed2491de4fb84b4dfdb1d6')
g=load('continuation_guard_30c01d8b.py','30c01d8b74d66ec2d95101465505072c477fae040128e3199866683eff798ff4')
os.umask(0o077);rt=m.Runtime();c=rt.c
rt.out=B/'cm-qab13-denied-long-undo-01';rt.out.mkdir(mode=0o700);rt.sample=0
origin=B/'cm-qab13-normal-open-01';ref=B/'cm-qab13-owned8867-resize-01'
launch=json.loads((origin/'launch-terminal.json').read_text());dispatch=json.loads((origin/'dispatch-admission.json').read_text())
binding=json.loads((ref/'binding.json').read_text());core=(B/'code/launch_owned_cm_wide_91adffd3.py').read_bytes()
expected=json.loads((ref/'current-owned.json').read_text());reference=json.loads((B/'cm-qab13-long-denied-apply-01/raw-2.json').read_text())
def front(raw):
 rows=re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
 ids=[i for i,r in enumerate(rows) if r.split(', id=',1)[0]=='26894dc '+c.COMPONENT]
 c.need(len(ids)==1,'main_window_ambiguous');return rows[:ids[0]+1]
def observe(snapshot):
 rt.collect();raw=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text())
 current=g.observe(core,raw,snapshot,binding,launch,dispatch)
 c.need(all(current[k]==expected[k] for k in ('focus','input','logical_bounds','display0_transform')),'current_owned_geometry_changed')
 c.need(front(raw)==front(reference),'current_front_changed')
 return current
result=dict(status='held',tap_attempted=False,action='Undo denied LongDescription draft; preserve actual provider denial',original_direct07_passed=False)
try:
 snapshot=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',snapshot)
 f=load('feature_flow.py','edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef')
 fixture=f.package_identity(rt.original.q,f.FIXTURE,f.FIXTURE_SHA);c.need(fixture['uid']==10714,'fixture_uid_changed');c.save(rt.out,'fixture-identity.json',fixture)
 first=observe(snapshot)
 fresh_xml=rt.out/'pre-input-hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(fresh_xml)],capture_output=True);c.save(rt.out,'pre-hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=fresh_xml.exists()))
 c.need(u.returncode==0 and fresh_xml.exists() and hashlib.sha256(fresh_xml.read_bytes()).hexdigest()=='d4e706dbdc2ead16a427bf3d71504318ffb1eb85972c95e1fcb82faddecff20c','current_settings_hierarchy_changed')
 import xml.etree.ElementTree as ET
 c.need(sum(n.get('content-desc')=='Undo changes' and n.get('enabled')=='true' for n in ET.fromstring(fresh_xml.read_bytes()).iter('node'))==1,'undo_control_not_unique')
 second=observe(snapshot)
 c.need(first['focus']==second['focus'] and first['input']==second['input'],'fresh_input_changed')
 review=dict(input_sha256=second['input_sha256'],window='26894dc',point=[139,484],unobscured=True,visual_evidence_sha256='981939b97dd1f441f57d436ff51df4c3b03d665954695d6ea166a5b93dcbe9d7',basis='Operator viewed Settings PNG: Header Undo changes control at139,484 fully visible in settled physical PNG; logical XML bounds are clipped and NOT used as coordinates; fresh exact hierarchy and current front/frame/focus unchanged')
 plan=g.input_point(second,139,484,review);c.save(rt.out,'dispatch-admission.json',second);c.save(rt.out,'point-review.json',review);c.save(rt.out,'tap-unknown.json',plan)
 result['tap_attempted']=True
 r=subprocess.run(plan['argv'],capture_output=True);terminal=dict(argv=plan['argv'],exit_code=r.returncode,stdout=r.stdout.decode(),stderr=r.stderr.decode());c.save(rt.out,'tap-terminal.json',terminal)
 c.need(r.returncode==0 and not r.stderr,'tap_terminal_unknown')
 current=observe(snapshot);c.save(rt.out,'post-input-owned.json',current)
 xml=rt.out/'hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(xml)],capture_output=True);c.save(rt.out,'hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=xml.exists()))
 current=observe(snapshot);c.save(rt.out,'settled-owned.json',current)
 screen=rt.out/'screen-private.png';rt.original.command('/system/bin/screencap','-p',str(screen));data=screen.read_bytes()
 nodes=list(ET.fromstring(xml.read_bytes()).iter('node')) if xml.exists() else []
 checks={}
 for variant,pid in f.PROVIDERS.items():
  rows=[n for n in nodes if n.get('content-desc','').startswith('Control MCP QA fixture\n'+pid)]
  desc='Control MCP QA fixture\n'+pid+('\n\nFrom this integration: '+f.DESCRIPTIONS[variant] if f.DESCRIPTIONS[variant] else '')
  checks[variant]=len(rows)==1 and rows[0].get('checked')=='false' and rows[0].get('content-desc')==desc
 result['undo_runtime_checks']={'all_three_committed_off':all(checks.values()),'fixture_rows':checks,'apply_disabled':sum(n.get('content-desc')=='Apply changes' and n.get('enabled')=='false' for n in nodes)==1,'obsolete_pending_footer_absent':not any('Some integration changes are pending.' in ((n.get('text') or '')+' '+(n.get('content-desc') or '')) for n in nodes),'undo_control_absent':not any(n.get('content-desc')=='Undo changes' for n in nodes)}
 result['fixture_ledger_reset_performed']=False
 result.update(status='normal_own_draft_undo_terminal_observed',terminal=terminal,screenshot=dict(path=str(screen),sha256=hashlib.sha256(data).hexdigest(),bytes=len(data)),hierarchy=dict(path=str(xml),exists=xml.exists(),sha256=hashlib.sha256(xml.read_bytes()).hexdigest() if xml.exists() else None),visual_settings_acceptance=False)
 c.need(all(v for k,v in result['undo_runtime_checks'].items() if k!='fixture_rows'),'undo_runtime_acceptance_failed')
except Exception as e:
 result.update(status='held_after_tap' if result['tap_attempted'] else 'held_before_tap',reason=str(e) if isinstance(e,(c.Hold,m.Hold,ValueError)) else type(e).__name__)
finally:
 c.save(rt.out,'result.json',result);print(json.dumps(result,sort_keys=True),flush=True)
raise SystemExit(0 if result['status']=='normal_own_draft_undo_terminal_observed' else 1)
