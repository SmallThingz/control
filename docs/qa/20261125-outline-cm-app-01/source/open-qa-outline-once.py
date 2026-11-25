"""One fresh QA903 floating open through the already-qualified immutable helper."""
import hashlib, json, os, re, secrets, types
from pathlib import Path

BASE=Path('/data/local/.tmp/control-cm-provider-e4-20261124')
P=BASE/'code/update-qa-outline-once-19512bdc.py'
b=P.read_bytes(); assert hashlib.sha256(b).hexdigest()=='19512bdc5f180519ebc1be9d1591cf460d7aa92b42b6fa04775ee194204cf76d'
m=types.ModuleType('normal903');m.__file__=str(P);exec(compile(b,str(P),'exec'),m.__dict__)
os.umask(0o077);rt=m.Runtime();c=rt.c
rt.out=BASE/'cm-qaoutline-normal-open-01';rt.out.mkdir(mode=0o700);rt.sample=0
result=dict(status='held',launch_attempted=False,original_direct07_passed=False,
            retry_allowed=False,visual_fit_accepted=False,normal_ui_input_performed=False)
RECT=[64,350,2016,1570]

def front(raw, value):
    rows=re.findall(r'^\s*\d+: name=([^\n]*)$',raw['input'],re.M)
    visible=[r for r in rows if 'displayId=0,' in r and 'NOT_VISIBLE' not in r]
    name=value['focus']['window']+' '+value['focus']['component']
    matches=[i for i,r in enumerate(visible) if r.split(', id=',1)[0]==name]
    c.need(len(matches)==1,'current_background_window_unknown')
    # Only the inspected display0 rows above the current full-screen background
    # are compared. User tasks/activities on other displays are not frozen.
    return [{k:c.unique(p,r,'front_'+k) for k,p in dict(
        name=r'^([^,]+), id=',uid=r'\bownerUid=(\d+)',
        frame=r'\bframe=(\[[^,\n]+,[^\n]+?\]), globalScale=',
        region=r'\btouchableRegion=(.*?), ownerPid=',
        config=r'\binputConfig=(.*?), miuiFlags=').items()} for r in visible[:matches[0]]]




try:
    c.need(rt.identity()==dict(device='amethyst',boot_id=m.BOOT),'device_changed')
    before=rt.snapshot(m.APP);c.save(rt.out,'before.json',before)
    first=rt.collect();m.inactive(before,first)
    raw_first=json.loads((rt.out/'raw-0.json').read_text())
    reference_raw=json.loads((BASE/'cm-qaoutline-inactive-update-01/raw-2.json').read_text())
    reference=c.projection(reference_raw)
    c.need(first['focus']['rotation']==0 and first['input']['frame']==[0,0,1220,2712], 'fresh_portrait_background_required')
    c.need(rt.original.command('/system/bin/wm','density')=='Physical density: 480\nOverride density: 464\n','density_changed')
    c.need(front(raw_first,first)==front(reference_raw,reference),'new_front_window_or_inset')
    c.save(rt.out,'initial-admission.json',first)
    nonce=secrets.token_hex(16)
    probe=rt.original.helper('probe',nonce,RECT);c.save(rt.out,'probe.json',probe)
    c.helper_result(probe,'probe',nonce,RECT)
    second=rt.collect();m.inactive(before,second)
    raw_second=json.loads((rt.out/'raw-1.json').read_text())
    c.need(first['focus']==second['focus'] and first['input']==second['input'] and
           front(raw_first,first)==front(raw_second,second),'fresh_input_or_front_changed')
    c.save(rt.out,'dispatch-admission.json',second)
    c.save(rt.out,'launch-unknown.json',dict(helper_sha256=c.HELPER,nonce=nonce,rect=RECT))
    result['launch_attempted']=True
    terminal=rt.original.helper('launch',nonce,RECT);c.save(rt.out,'launch-terminal.json',terminal)
    c.helper_result(terminal,'launch',nonce,RECT)
    after_raw={k:rt.original.command('/system/bin/dumpsys',*v) for k,v in dict(
        activities=('activity','activities'),displays=('window','displays'),input=('input',),
        ime=('input_method',),windows=('window','windows')).items()}
    c.save(rt.out,'postlaunch-raw.json',after_raw)
    inv=c.task_inventory(after_raw['activities']);c.save(rt.out,'postlaunch-inventory.json',inv)
    members=[a for a in inv['activities'].values() if a['component'].split('/')[0]==c.QA]
    c.need(len(members)==1,'new_qa_activity_ambiguous');a=members[0];t=inv['tasks'][a['task']]
    c.need(a['component']==c.COMPONENT,'unexpected_qa_activity')
    c.need(a['task'] not in second['tasks'] and a['token'] not in second['activities'] and
           a['user']==0 and a['index']==0 and a['root'] and a['root_caller'] and a['flags'], 'new_root_provenance')
    c.need(t['user']==0 and t['display']==0 and t['mode']=='freeform' and
           t['affinity']==['10716:'+c.QA], 'new_task_identity')
    rows=re.findall(r'^\s*\d+: name=([0-9a-f]+ '+re.escape(c.COMPONENT)+r', id=[^\n]*)$',after_raw['input'],re.M)
    c.need(len(rows)==1,'new_main_window_unknown')
    row=rows[0];app=c.record(c.unique(r'applicationInfo.name='+c.AR,row,'new_main_activity'))
    c.need(all(a[k]==app[k] for k in app),'new_main_activity_changed')
    after=rt.snapshot(m.APP);c.save(rt.out,'after.json',after)
    pid=int(c.unique(r'\bownerPid=(\d+)',row,'new_pid'))
    c.need(c.unique(r'\bownerUid=(\d+)',row,'new_uid')=='10716' and
           any(p['pid']==pid and not p.get('exited_during_sample') for p in after['qa']['processes']), 'new_pid_identity')
    comparison=rt.compare(before,after);c.save(rt.out,'comparison.json',comparison)
    owned=dict(task=int(a['task']),task_token=t['token'],activity=a['token'],component=c.COMPONENT,
        uid=10716,window=row.split(' ',1)[0],pid=pid,logical_bounds=a['bounds'],requested_bounds=RECT,
        current_focus=c.focus(after_raw['displays']),input_row=row,comparison_checks_passed=comparison['checks_passed'])
    c.save(rt.out,'owned-identity.json',owned)
    screen=rt.out/'screen-private.png';rt.original.command('/system/bin/screencap','-p',str(screen));result['screenshot']={'path':str(screen),'sha256':hashlib.sha256(screen.read_bytes()).hexdigest(),'bytes':screen.stat().st_size}
    result.update(status='new_owned_qaoutline_observed_fit_pending',owned=owned,
        original_preservation_reclassified=False,physical_input_qualified=False)
except Exception as error:
    result['reason']=str(error) if isinstance(error,(c.Hold,m.Hold)) else type(error).__name__
finally:
    c.save(rt.out,'result.json',result);print(json.dumps(result,sort_keys=True),flush=True)
raise SystemExit(0 if result['status']=='new_owned_qaoutline_observed_fit_pending' else 1)
