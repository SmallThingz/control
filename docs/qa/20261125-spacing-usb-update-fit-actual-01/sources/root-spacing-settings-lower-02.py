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
p=Path('/mnt/downloads/control-usb-spacing-update-fit-prep-20261125-01/fit/driver.py')
raw=p.read_bytes()
assert hashlib.sha256(raw).hexdigest()=='6ff0bfaf927b0c0997f336d776c2b5945408817b6af2582ca298b26993427b89'
d=types.ModuleType('root_f1_continue');d.__file__=str(p);exec(compile(raw,str(p),'exec'),d.__dict__)
e=d.module(B/'usb-stage-install-f6f85f45.py',d.ENGINE)
m=d.module(B/'launch-floating-usb-6ef7fbb5.py',d.READER)
h=d.module(Path('/mnt/downloads/control-usb-spacing-update-fit-prep-20261125-01/fit/settings-close-spacing.py'),'5354835403d359a01dc50efb4695b29268a606ebd461de3de58c524c0f5422f0')
root=B/'spacing-observer06-normal-fit-01'
expected=json.loads(sys.argv[2])
ctx=h.pinned_context(e,root,expected)
b=e.Adb();a=m.Adb();a.admit();reader=m.Reader(a)
assert sys.argv[1]=='lower'
x1,y1,x2,y2=map(int,sys.argv[3:7]);assert 40<x1<1040 and 40<x2<1040 and 300<y1<1900 and 300<y2<1900 and y2<y1
state=B/'spacing-observer06-settings-lower-01'
h.new_step(e,state,ctx,'root_selected_vertical_scroll_to_settings_fields')
e.save(state,'before.json',h.owned_guard(d,e,m,b,reader,ctx))
h.command(e,b,state,'scroll',['/system/bin/input','-d','0','swipe',str(x1),str(y1),str(x2),str(y2),'500'])
e.save(state,'after.json',h.owned_guard(d,e,m,b,reader,ctx))
h.view(d,e,m,b,reader,ctx,B/'spacing-observer06-settings-lower-view-01')
print(json.dumps({'status':'terminal_success','visual_review_pending':True}),flush=True)
