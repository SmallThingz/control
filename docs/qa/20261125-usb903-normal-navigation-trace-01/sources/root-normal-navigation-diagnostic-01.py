import hashlib,json,os,sys,time,types
from pathlib import Path
os.umask(0o077)
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
p=Path('/mnt/downloads/control-usb-903-normal-fit-prep-20261125-01/sources/run-active-lifecycle-86fb2372.py')
raw=p.read_bytes();assert hashlib.sha256(raw).hexdigest()=='86fb2372d9fe9793280997296ecf1ceaf115c56ac8e6b1ab09a8c02b7c6df786'
d=types.ModuleType('root_nav_diagnostic');d.__file__=str(p);exec(compile(raw,str(p),'exec'),d.__dict__)
e=d.module(B/'usb-stage-install-f6f85f45.py',d.ENGINE);m=d.module(B/'launch-floating-usb-6ef7fbb5.py',d.READER)
h=d.module(Path('/mnt/downloads/control-usb-903-normal-fit-prep-20261125-01/sources/settings-close-root-v4-903.py'),'7aff386dcdf570027345f374b0006787a28a9d040d51aee62411ead118357bdc')
ctx=h.pinned_context(e,B/'bd555-observer06-normal-fit-02',json.loads(sys.argv[1]))
x,y=int(sys.argv[2]),int(sys.argv[3]);assert 40<x<1040 and 300<y<1900
image=B/'bd555-observer06-home-return-view-02'/'screen.stdout';assert hashlib.sha256(image.read_bytes()).hexdigest()==sys.argv[4]
root=B/'normal-navigation-diagnostic-01';root.mkdir(exist_ok=False)
e.save(root,'method.json',dict(cycles=2,actions=4,settings_point=[x,y],selected_home_png=str(image),selected_home_sha256=sys.argv[4],quiet_before_seconds=.5,quiet_after_seconds=.5,full_apk_hashing_between_inputs=False,performance_acceptance=False,context=ctx))
b=e.Adb();a=m.Adb();a.admit();reader=m.Reader(a)
assert b.selected==ctx['before']['public']['device']['transport']
def structural():
 raw=m.collect(reader);current=h.post_launch_structural(m,raw,ctx['guard'],11519)
 assert current['qa_root']==ctx['owned']['qa_root'] and current['current_focus']==ctx['owned']['current_focus']
 assert list(current['logical_bounds'])==[40,300,1040,1900] and list(current['physical_frame'])==[40,300,1040,1900]
 assert current['density_dpi']==421 and current['rotation_degrees']==0 and current['permission_prompt'] is None
 m.quiet(raw['audio'],raw['ime']);m.keyguard(raw['policy'])
 assert not m.instrumentation(raw['processes'])['active_section_present']
 external=sorted(r for r in m.activity_records(raw['activities']) if r[2].split('/')[0]!=m.QA)
 assert hashlib.sha256(json.dumps(external).encode()).hexdigest()==ctx['before']['external_activity_sha256']
 return dict(owned=current,projection=m.qa_projection(raw))
for cycle in (1,2):
 for action in ('settings','back'):
  state=root/(str(cycle)+'-'+action);h.new_step(e,state,ctx,'ordinary_navigation_'+action)
  e.save(state,'before.json',structural());time.sleep(.5)
  h.command(e,b,state,'uptime-before',['/system/bin/cat','/proc/uptime'])
  args=['/system/bin/input','-d','0','tap',str(x),str(y)] if action=='settings' else ['/system/bin/input','-d','0','keyevent','4']
  h.command(e,b,state,'input',args)
  h.command(e,b,state,'uptime-after',['/system/bin/cat','/proc/uptime']);time.sleep(.5)
  e.save(state,'after.json',structural())
  png=h.command(e,b,state,'screen',['/system/bin/screencap','-p']);assert png.startswith(bytes.fromhex('89504e470d0a1a0a'))
  print(json.dumps({'cycle':cycle,'action':action,'terminal':True,'image':str(state/'screen.stdout'),'semantic_review_pending':True}),flush=True)
e.save(root,'result.json',dict(terminal=True,actions=4,performance_acceptance=False,semantic_review_pending=True))
