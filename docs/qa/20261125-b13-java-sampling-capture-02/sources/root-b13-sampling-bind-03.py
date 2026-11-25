import hashlib,json,os,sys,types
from pathlib import Path

def back_to_home(h,d,e,m,b,reader,ctx,state,view_state):
 h.new_step(e,state,ctx,'root_selected_back_to_home')
 e.save(state,'before.json',h.owned_guard(d,e,m,b,reader,ctx))
 h.command(e,b,state,'back',['/system/bin/input','-d','0','keyevent','4'])
 e.save(state,'after.json',h.owned_guard(d,e,m,b,reader,ctx))
 h.view(d,e,m,b,reader,ctx,view_state)

os.umask(0o077)
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
p=Path('/mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/fit/driver.py')
raw=p.read_bytes()
assert hashlib.sha256(raw).hexdigest()=='e3b19d93c26c6c56a82ee1d933b5e040431faaba2745ef6a9d38630787668c89'
d=types.ModuleType('root_f1_continue');d.__file__=str(p);exec(compile(raw,str(p),'exec'),d.__dict__)
e=d.module(B/'usb-stage-install-f6f85f45.py',d.ENGINE)
m=d.module(B/'launch-floating-usb-6ef7fbb5.py',d.READER)
h=d.module(Path('/mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/fit/settings-close.py'),'2957340d5ffec708ee7b03da0914cfe09eb1a94565792fc97d964af39ddb23d5')
root=B/'b13-observer06-sampling-fit-02'
expected=json.loads(sys.argv[2])
ctx=h.pinned_context(e,root,expected)
b=e.Adb();a=m.Adb();a.admit();reader=m.Reader(a)

sampler=d.module(B/'b13-java-sampling-v5-private-parent.py','41cf6ca8f01f5b9cd773ebab445f226110cb0bc60dfd64718c15347eae523dd0')
state=B/'b13-java-binding-prep-03'
h.new_step(e,state,ctx,'fresh_readonly_java_sampling_binding')
e.save(state,'guard.json',h.owned_guard(d,e,m,b,reader,ctx))
pidraw=h.command(e,b,state,'pidof',['/system/bin/pidof',m.QA]).split()
assert len(pidraw)==1 and pidraw[0].isdigit()
pid=int(pidraw[0]);assert pid>1
stat=h.command(e,b,state,'stat',['/system/bin/cat','/proc/'+str(pid)+'/stat'])
status=h.command(e,b,state,'status',['/system/bin/cat','/proc/'+str(pid)+'/status'])
cmdline=h.command(e,b,state,'cmdline',['/system/bin/cat','/proc/'+str(pid)+'/cmdline'])
fields=stat.decode().rsplit(')',1)[1].split();assert len(fields)>=20
process=dict(pid=pid,uid=11519,start_ticks=int(fields[19]),cmdline_sha256=hashlib.sha256(cmdline).hexdigest())
sampler.process_identity(stat,status,cmdline,process)
again=h.command(e,b,state,'stat-final',['/system/bin/cat','/proc/'+str(pid)+'/stat'])
sampler.process_identity(again,status,cmdline,process)
current=e.identity(b);assert current==ctx['before']['public']['device']
template=B/'b13-java-binding.pending-02.json'
assert hashlib.sha256(template.read_bytes()).hexdigest()=='e0e456c6764dc5880b2441c15782b575bae2353111090c7c48440bbe746843b5'
binding=json.loads(template.read_bytes())
binding.update(device=current,process=process,context_sha256=expected,remote_dir='/data/local/tmp/control-b13-java-'+os.urandom(16).hex())
sampler.prepare(binding)
e.save(B,'b13-java-binding.actual-02.json',binding)
e.save(state,'result.json',dict(binding_path=str(B/'b13-java-binding.actual-02.json'),binding_sha256=hashlib.sha256((B/'b13-java-binding.actual-02.json').read_bytes()).hexdigest(),process=process,device=current,phone_mutations=False))
print(json.dumps(dict(binding=str(B/'b13-java-binding.actual-02.json'),process=process,phone_mutations=False)),flush=True)
