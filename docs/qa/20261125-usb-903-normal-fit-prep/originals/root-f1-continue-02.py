import hashlib,json,os,sys,types
from pathlib import Path
os.umask(0o077)
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
p=B/'run-active-f1-7db40f89.py'
raw=p.read_bytes()
assert hashlib.sha256(raw).hexdigest()=='7db40f891b190b20e2fd9b0522227c2b233aa6493cf4b5542a686b4d21be1797'
d=types.ModuleType('root_f1_continue');d.__file__=str(p);exec(compile(raw,str(p),'exec'),d.__dict__)
e=d.module(B/'usb-stage-install-f6f85f45.py',d.ENGINE)
m=d.module(B/'launch-floating-usb-6ef7fbb5.py',d.READER)
h=d.module(Path('/mnt/downloads/dev/ai/control/.tmp/f1-usb-app-update-20261124/settings-close-root-v4.py'),'a8f2078babb9ffd25448a8dfe07dbf1f9395794cb84a82d28616eb51b82375d6')
root=B/'f1-normal-fit-01'
expected=json.loads(sys.argv[2])
ctx=h.pinned_context(e,root,expected)
b=e.Adb();a=m.Adb();a.admit();reader=m.Reader(a)
mode=sys.argv[1]
if mode=='settings':
 h.settings_click(d,e,m,b,reader,ctx,B/'f1-settings-click-01',int(sys.argv[3]),int(sys.argv[4]),root/'home.png',sys.argv[5])
 h.view(d,e,m,b,reader,ctx,B/'f1-settings-view-01')
elif mode=='close':
 h.close(d,e,m,b,reader,ctx,B/'f1-owned-close-01')
else:raise ValueError('unknown mode')
print(json.dumps({'mode':mode,'status':'terminal_success'}),flush=True)
