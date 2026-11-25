import importlib.util,hashlib,json,os,time
from pathlib import Path
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
p=B/'usb-stage-install-f6f85f45.py'
assert hashlib.sha256(p.read_bytes()).hexdigest()=='f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6'
spec=importlib.util.spec_from_file_location('engine',p); e=importlib.util.module_from_spec(spec);spec.loader.exec_module(e)
os.umask(0o077); out=B/'external-capability-metadata-01';out.mkdir(exist_ok=False)
a=e.Adb(); ident=e.identity(a)
assert ident['boot_id']=='0fb741cc-14ad-4b55-983b-835b55278692'
(out/'selection.json').write_text(json.dumps({'identity':ident,'scope':'read_only_properties_init_socket_no_service_mutation'},indent=2)+'\n')
commands=[(k,['/system/bin/getprop',k]) for k in ('persist.traced.enable','init.svc.traced','init.svc.traced_probes','init.svc.traced_relay','debug.atrace.user_initiated','persist.device_config.global_settings.sys_traced')]
commands += [('perfetto-rc',['/system/bin/cat','/system/etc/init/perfetto.rc']),('socket-metadata',['/system/bin/ls','-lZ','/dev/socket/traced_consumer','/dev/socket/traced_producer'])]
for label,argv in commands:
    d={'argv':argv,'dispatched_at_ns':time.time_ns(),'outcome':'unknown'}
    (out/(label+'.dispatch.json')).write_text(json.dumps(d,indent=2)+'\n')
    r=a.shell(argv)
    receipt={'argv':argv,'exit_code':r['exit_code'],'terminal':True,'drained':True,'finished_at_ns':time.time_ns()}
    for stream in ('stdout','stderr'):
        b=r[stream];(out/(label+'.'+stream)).write_bytes(b)
        receipt[stream]={'bytes':len(b),'sha256':hashlib.sha256(b).hexdigest()}
    (out/(label+'.json')).write_text(json.dumps(receipt,indent=2)+'\n')
    print(json.dumps({'label':label,'exit_code':r['exit_code'],'stdout':r['stdout'].decode(errors='replace'),'stderr':r['stderr'].decode(errors='replace')}),flush=True)
print(json.dumps({'path':str(out),'terminal':True}),flush=True)
