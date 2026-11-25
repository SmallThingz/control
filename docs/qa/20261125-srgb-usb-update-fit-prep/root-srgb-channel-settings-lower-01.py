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
p=Path('/mnt/downloads/control-usb-srgb-update-fit-prep-20261125-01/fit/driver.py')
raw=p.read_bytes()
assert hashlib.sha256(raw).hexdigest()=='1f2bd481c98022ef3072d3589129f3634ec4a6ba26c8e8ea417ac9ee93f3ae9d'
d=types.ModuleType('root_f1_continue');d.__file__=str(p);exec(compile(raw,str(p),'exec'),d.__dict__)
e=d.module(B/'usb-stage-install-f6f85f45.py',d.ENGINE)
m=d.module(B/'launch-floating-usb-6ef7fbb5.py',d.READER)
h=d.module(Path('/mnt/downloads/control-usb-srgb-update-fit-prep-20261125-01/fit/settings-close.py'),'56189051e36bcdc2df1f6d8db3c607e6138a8de67fbef7f41ce793c07de3906d')
root=B/'srgb-channel-observer06-normal-fit-01'
expected=json.loads(sys.argv[2])
ctx=h.pinned_context(e,root,expected)
b=e.Adb();a=m.Adb();a.admit();reader=m.Reader(a)
state=B/'srgb-channel-observer06-settings-lower-01'
h.new_step(e,state,ctx,'root_selected_scroll_within_Settings')
e.save(state,'before.json',h.owned_guard(d,e,m,b,reader,ctx))
h.command(e,b,state,'scroll',['/system/bin/input','-d','0','swipe','980','1740','980','850','500'])
e.save(state,'after.json',h.owned_guard(d,e,m,b,reader,ctx))
h.view(d,e,m,b,reader,ctx,B/'srgb-channel-observer06-settings-lower-view-01')
print(json.dumps({'mode':'lower','status':'terminal_success'}),flush=True)
