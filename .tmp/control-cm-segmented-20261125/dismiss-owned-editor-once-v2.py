"""One normal Back for the observed empty QA editor; no text or global IME action."""
import hashlib,json,os,re,subprocess,types,xml.etree.ElementTree as ET
from pathlib import Path
B=Path('/data/local/.tmp/control-cm-provider-e4-20261124');P=B/'code/update-qa3c16-once-519747b8.py'
b=P.read_bytes();assert hashlib.sha256(b).hexdigest()=='519747b80e094e48d1f8a2408a4643e04c0f0881f25b618489499dc9fd9494bd'
m=types.ModuleType('owned_editor');m.__file__=str(P);exec(compile(b,str(P),'exec'),m.__dict__)
os.umask(0o077);rt=m.Runtime();c=rt.c;rt.out=B/'cm-qa3c16-dismiss-owned-editor-02';rt.out.mkdir(mode=0o700);rt.sample=0
result=dict(status='held',input_attempted=False,text_entered=False,original_provider_tap_failed=True)
def collect(label,snapshot):
 raw={k:rt.original.command('/system/bin/dumpsys',*a) for k,a in dict(activities=('activity','activities'),displays=('window','displays'),input=('input',),ime=('input_method',)).items()};c.save(rt.out,label+'-raw.json',raw)
 f=c.focus(raw['displays']);inv=c.task_inventory(raw['activities']);a=inv['activities'].get('4294007');t=inv['tasks'].get('8886')
 c.need(rt.identity()==dict(device='amethyst',boot_id=m.BOOT),'device_changed')
 c.need(snapshot['qa']['uid']==10716 and snapshot['qa']['apk_sha256']==m.APP,'qa_identity')
 c.need(a and t and t['token']=='e75e902' and t['display']==0 and t['mode']=='freeform' and t['visible'] and a['task']=='8886' and a['component']==c.COMPONENT and a['root'] and a['root_caller'] and a['resumed'],'owned_task_changed')
 c.need(f==dict(component=c.COMPONENT,rotation=0,task='8886',token='4294007',user=0,window='cff429c'),'owned_focus_changed')
 i=c.input_owner(raw['input'],f);c.need(i['uid']==10716 and i['pid']==27580 and any(p['pid']==27580 and not p.get('exited_during_sample') for p in snapshot['qa']['processes']),'owned_input_changed')
 c.need(re.findall(r'\bmInputShown=(true|false)\b',raw['ime'])==['true'],'own_editor_no_longer_shown')
 clients=re.findall(r'^\s*mCurClient=(ClientState\{[^\n]+\})\s*$',raw['ime'],re.M)
 c.need(len(clients)==1 and 'mUid=10716 mPid=27580 mSelfReportedDisplayId=0' in clients[0],'ime_client_changed')
 return dict(focus=f,input=i,client=clients[0])
try:
 s=rt.snapshot(m.APP);c.save(rt.out,'snapshot.json',s);first=collect('first',s)
 x=rt.out/'pre-hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(x)],capture_output=True);c.save(rt.out,'hierarchy-terminal.json',dict(exit_code=u.returncode,stderr=u.stderr.decode(),exists=x.exists()));c.need(u.returncode==0 and x.exists(),'hierarchy_unknown')
 nodes=list(ET.fromstring(x.read_bytes()).iter('node'));ed=[n for n in nodes if n.get('focused')=='true' and n.get('class')=='android.widget.EditText']
 c.need(len(ed)==1 and ed[0].get('package')==c.QA and ed[0].get('password')=='true' and ed[0].get('text')==ed[0].get('hint')=='Tunnel ID','owned_empty_editor_changed')
 second=collect('dispatch',s);c.need(first==second,'fresh_owner_changed');c.save(rt.out,'dispatch-admission.json',second)
 argv=['/system/bin/input','-d','0','keyevent','KEYCODE_BACK'];c.save(rt.out,'input-unknown.json',dict(argv=argv));result['input_attempted']=True
 p=subprocess.Popen(argv,stdout=subprocess.PIPE,stderr=subprocess.PIPE);out,err=p.communicate();term=dict(argv=argv,exit_code=p.returncode,stdout=out.decode(),stderr=err.decode());c.save(rt.out,'input-terminal.json',term);c.need(p.returncode==0 and not err,'back_terminal_unknown')
 # A fresh ordinary collector requires IME hidden after this one Back.
 after=rt.collect();c.save(rt.out,'after.json',after);c.need(after['focus']==second['focus'],'focus_changed_after_back')
 x=rt.out/'hierarchy-private.xml';u=subprocess.run(['/system/bin/uiautomator','dump',str(x)],capture_output=True);c.need(u.returncode==0 and x.exists(),'post_hierarchy_unknown')
 settled=rt.collect();c.save(rt.out,'settled.json',settled)
 png=rt.out/'screen-private.png';rt.original.command('/system/bin/screencap','-p',str(png))
 result.update(status='owned_editor_back_observed',terminal=term,hierarchy_sha256=hashlib.sha256(x.read_bytes()).hexdigest(),screenshot=dict(path=str(png),sha256=hashlib.sha256(png.read_bytes()).hexdigest(),bytes=png.stat().st_size))
except Exception as e:result.update(reason=str(e) if isinstance(e,(m.Hold,c.Hold)) else type(e).__name__)
finally:c.save(rt.out,'result.json',result);print(json.dumps(result),flush=True)
raise SystemExit(0 if result['status']=='owned_editor_back_observed' else 1)
