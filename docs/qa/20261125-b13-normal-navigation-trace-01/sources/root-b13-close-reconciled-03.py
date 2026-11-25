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
root=B/'b13-observer06-normal-fit-01'
expected=json.loads(sys.argv[2])
ctx=h.pinned_context(e,root,expected)
b=e.Adb();a=m.Adb();a.admit();reader=m.Reader(a)

# Original launch context stays immutable. Only reconcile foreign records after
# a completed foreign turn; all exact owned-task and preservation guards remain.
source_ctx=ctx
fresh=B/'b13-close-readonly-reconcile-03'
rec=json.loads((fresh/'reconciliation.json').read_text())
assert rec['instrumentation']['active_section_present'] is False
assert rec['old_external_sha256']==source_ctx['before']['external_activity_sha256']
assert rec['new_external_sha256']=='864121f46bb62b72c38415bd36fc6fa5d78f44238529a8c732ccc96c25fa0a1d'
assert ["51631433",0,"com.android.launcher3/com.android.launcher3.uioverrides.QuickstepLauncher",37296] in rec['external']
reconciled=dict(source_ctx['before'],external_activity_sha256=rec['new_external_sha256'])
provenance=B/'b13-close03-derived-context'
provenance.mkdir(mode=0o700,exist_ok=False)
e.save(provenance,'before.json',reconciled)
ctx=dict(source_ctx,before=reconciled,record_sha256=dict(source_ctx['record_sha256'],before=hashlib.sha256((provenance/'before.json').read_bytes()).hexdigest()),baseline_reconciliation=dict(original_record_sha256=source_ctx['record_sha256'],current_external_records=rec['external'],original_external_sha256=rec['old_external_sha256'],historical_external_preservation_claimed=False,foreign_change_attribution='unresolved; observed after foreign instrumentation',fresh_snapshot=str(fresh)))
e.save(provenance,'context.json',ctx)
h.close(d,e,m,b,reader,ctx,B/'b13-observer06-owned-close-03')
print(json.dumps({'status':'terminal_success','historical_external_preservation_claimed':False,'fresh_external_preservation_checked':True}),flush=True)
