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
p=Path('/mnt/downloads/control-usb-753-ordinary-prep-20261125-01/fit/driver.py')
raw=p.read_bytes()
assert hashlib.sha256(raw).hexdigest()=='44f13ebb40a6ee48b550b03793bf3ee458d33912cf110fc29d8726df3d935390'
d=types.ModuleType('root_f1_continue');d.__file__=str(p);exec(compile(raw,str(p),'exec'),d.__dict__)
e=d.module(B/'usb-stage-install-f6f85f45.py',d.ENGINE)
m=d.module(B/'launch-floating-usb-6ef7fbb5.py',d.READER)
h=d.module(Path('/mnt/downloads/control-usb-753-ordinary-prep-20261125-01/fit/settings-close.py'),'1ce74978abd882452bc399ce1d0575c5bbe807dcff8dbe94740d88d0f7579e13')
root=B/'srgb753-pascal-observer06-normal-fit-01'
expected=json.loads(sys.argv[2])
ctx=h.pinned_context(e,root,expected)
b=e.Adb();a=m.Adb();a.admit();reader=m.Reader(a)
mode=sys.argv[1]
if mode=='settings':
 h.settings_click(d,e,m,b,reader,ctx,B/'srgb753-pascal-observer06-settings-click-01',int(sys.argv[3]),int(sys.argv[4]),root/'home.png',sys.argv[5])
 h.view(d,e,m,b,reader,ctx,B/'srgb753-pascal-observer06-settings-view-01')
elif mode=='back':
 back_to_home(h,d,e,m,b,reader,ctx,B/'srgb753-pascal-observer06-back-home-01',B/'srgb753-pascal-observer06-home-return-view-01')
elif mode=='close':
 h.close(d,e,m,b,reader,ctx,B/'srgb753-pascal-observer06-owned-close-01')
else:raise ValueError('unknown mode')
print(json.dumps({'mode':mode,'status':'terminal_success'}),flush=True)
