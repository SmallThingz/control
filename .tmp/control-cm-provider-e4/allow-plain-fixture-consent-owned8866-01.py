"""One normal Allow on the actually opened, source-bound fixture consent."""
import hashlib,json,os,re,subprocess,types
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
def load(name,sha):
    p=B/'code'/name;b=p.read_bytes();assert hashlib.sha256(b).hexdigest()==sha
    m=types.ModuleType(name);m.__file__=str(p);exec(compile(b,str(p),'exec'),m.__dict__);return m
m=load('update-qa903-once-67d4fe00.py','67d4fe00c4ca981794ce0918d982d8bcfde88e0026a8c8c8c781da520e08dd42')
g=load('continuation_guard_30c01d8b.py','30c01d8b74d66ec2d95101465505072c477fae040128e3199866683eff798ff4')
f=load('feature_flow.py','edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef')
os.umask(0o077);rt=m.Runtime();c=rt.c;rt.out=B/'cm-qa903-fixture-allow-plain-01';rt.out.mkdir(mode=0o700);rt.sample=0
previous=B/'cm-qa903-integration-plain-apply-allow-01'
reference=json.loads((previous/'post-current.json').read_text());raw_reference=json.loads((previous/'raw-2.json').read_text())
COMPONENT=f.FIXTURE+'/'+f.FIXTURE+'.ConsentActivity'
def front(raw):
    rows=re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
    ix=[i for i,r in enumerate(rows) if r.split(', id=',1)[0]=='f9f46a7 '+COMPONENT]
    c.need(len(ix)==1,'consent_main_window_ambiguous');return rows[:ix[0]+1]
def observe(snapshot):
    current=rt.collect();raw=json.loads((rt.out/('raw-'+str(rt.sample-1)+'.json')).read_text())
    c.need(snapshot['boot_id']==m.BOOT and snapshot['qa']['uid']==10716 and snapshot['qa']['apk_sha256']==m.APP,'qa_identity_changed')
    c.need(current['focus']==reference['focus'] and current['input']==reference['input'],'consent_focus_input_changed')
    c.need(current['focus']==dict(component=COMPONENT,rotation=0,task='8866',token='255875212',user=0,window='f9f46a7'),'consent_identity')
    c.need(current['input']==dict(frame=[64,350,1156,1204],pid=13176,uid=10714),'consent_input_identity')
    head=current['tasks']['8866'];c.need(head['token']=='e7d5420' and head['display']==0 and head['mode']=='freeform' and head['visible'] and head['requested'],'owned_task_changed')
    members={k:a for k,a in current['activities'].items() if a['task']=='8866'}
    c.need(set(members)=={'65308754','255875212'},'owned_members_changed')
    c.need(all(members[k]==reference['activities'][k] for k in members),'owned_activity_changed')
    c.need(g.display0_transform(raw['input'])==[1.,0.,0.,0.,1.,0.,0.,0.,1.],'coordinate_transform_unqualified')
    c.need(front(raw)==front(raw_reference),'current_front_changed')
    proc=rt.original.q.process_identity(13176,10714);c.need(not proc.get('exited_during_sample'),'fixture_process_exited')
    return current,proc,raw
result=dict(status='held',tap_attempted=False,action='Normal plain-provider Allow',original_direct07_passed=False)
try:
    admitted=json.loads((previous/'tap-terminal.json').read_text())
    c.need(admitted['exit_code']==0 and not admitted['stderr'] and admitted['argv']==['/system/bin/input','-d','0','tap','1080','484'],'normal_apply_provenance')
    snapshot=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',snapshot)
    fixture=f.package_identity(rt.original.q,f.FIXTURE,f.FIXTURE_SHA);c.need(fixture['uid']==10714,'fixture_uid_changed');c.save(rt.out,'fixture-identity.json',fixture)
    first,proc,_=observe(snapshot)
    xml=rt.out/'pre-input-hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(xml)],capture_output=True);c.save(rt.out,'pre-hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=xml.exists()))
    c.need(u.returncode==0 and xml.exists() and hashlib.sha256(xml.read_bytes()).hexdigest()=='00075dd97f759a6353979b277f5eddc8ba7111d5665ba02c2ca74fa32d72f29e','consent_hierarchy_changed')
    import xml.etree.ElementTree as ET
    nodes=list(ET.fromstring(xml.read_bytes()).iter('node'))
    disclosure='app.smallthingz.control.uiqa.cloud\nPinned SHA-256: 52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654\nService: plain\nScopes: fixture_status and fixture_echo. Read-only synthetic data; no network or device changes.'
    c.need(sum(n.get('text')==disclosure for n in nodes)==1,'consent_disclosure_changed')
    c.need(sum(n.get('text','').upper()=='ALLOW THESE TWO TOOLS' and n.get('class')=='android.widget.Button' and n.get('enabled')=='true' and n.get('clickable')=='true' and n.get('package')==f.FIXTURE for n in nodes)==1,'allow_control_not_unique')
    second,proc2,raw=observe(snapshot);c.need(first['focus']==second['focus'] and first['input']==second['input'] and proc==proc2,'fresh_consent_changed')
    plan=dict(argv=['/system/bin/input','-d','0','tap','610','780'],point=[610,780],window='f9f46a7',visual_sha256='2f3516bf93c4c13a6bb364ec18d750bbb71d2269c8c875c4b26187f32a6af94a',input_sha256=hashlib.sha256(raw['input'].encode()).hexdigest(),basis='Actually viewed full signer, Service plain, read-only two-tool disclosure and unobscured physical ALLOW THESE TWO TOOLS button; exact current owner/identity mapping preserved')
    c.save(rt.out,'dispatch-admission.json',second);c.save(rt.out,'tap-unknown.json',plan);result['tap_attempted']=True
    r=subprocess.run(plan['argv'],capture_output=True);terminal=dict(argv=plan['argv'],exit_code=r.returncode,stdout=r.stdout.decode(),stderr=r.stderr.decode());c.save(rt.out,'tap-terminal.json',terminal);c.need(r.returncode==0 and not r.stderr,'tap_terminal_unknown')
    xml=rt.out/'hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(xml)],capture_output=True);c.save(rt.out,'hierarchy-terminal.json',dict(exit_code=u.returncode,stdout=u.stdout.decode(),stderr=u.stderr.decode(),file_exists=xml.exists()))
    try:
        current=rt.collect();c.save(rt.out,'post-current.json',current);result['post_focus']=current['focus'];result['post_input']=current['input']
    except Exception as e:result['post_projection_error']=str(e) if isinstance(e,(c.Hold,m.Hold,ValueError)) else type(e).__name__
    p=rt.out/'screen-private.png';rt.original.command('/system/bin/screencap','-p',str(p));data=p.read_bytes()
    result.update(status='normal_provider_allow_terminal_observed',terminal=terminal,screenshot=dict(path=str(p),sha256=hashlib.sha256(data).hexdigest(),bytes=len(data)),hierarchy=dict(path=str(xml),sha256=hashlib.sha256(xml.read_bytes()).hexdigest() if xml.exists() else None),provider_allow_acceptance=False)
except Exception as e:result.update(status='held_after_tap' if result['tap_attempted'] else 'held_before_tap',reason=str(e) if isinstance(e,(c.Hold,m.Hold,ValueError)) else type(e).__name__)
finally:c.save(rt.out,'result.json',result);print(json.dumps(result,sort_keys=True),flush=True)
raise SystemExit(0 if result['status']=='normal_provider_allow_terminal_observed' else 1)
