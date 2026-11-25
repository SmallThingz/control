import hashlib,json,os,sys,time,types
from pathlib import Path
os.umask(0o077)
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')

# Additional host-only binding checks; the original two-cycle/four-input loop is unchanged.
assert len(sys.argv) == 7, 'CONTEXT_JSON X Y HOME_SHA BINDING_PATH BINDING_SHA required'
binding_raw=Path(sys.argv[5]).read_bytes()
assert hashlib.sha256(binding_raw).hexdigest()==sys.argv[6]
binding=json.loads(binding_raw)
assert binding['fresh_fit_reviewed'] is True and binding['java_profile_terminal_and_released'] is True
assert binding['target']['uid']==11519 and binding['target']['package']=='app.smallthingz.control.uiqa.cloud'
assert binding['app_source_commit']=='7530138778fd37429fe5d9f00834b32426edfd2e'
assert binding['library_commit']=='7e4b0c382d255d4251e60c81306c35a2eeb1977d'
assert binding['target']['apk_sha256']=='d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f'
native_root=B/'native-cpu-753-normal-trace-v5-01'
assert (native_root/'binding.json').read_bytes()==binding_raw
before_process=json.loads((native_root/'process-before/processes.json').read_text())
assert before_process['identity']==binding['identity']
target=before_process['processes']['app']
assert all(target[k]==binding['target'][k] for k in ('pid','uid','start_ticks','cmdline_sha256'))
assert json.loads((native_root/'start/ready.json').read_text())['capture_active']
assert not (native_root/'stop').exists() and not (native_root/'restore').exists()

p=Path('/mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/fit/driver.py')
raw=p.read_bytes();assert hashlib.sha256(raw).hexdigest()=='e3b19d93c26c6c56a82ee1d933b5e040431faaba2745ef6a9d38630787668c89'
d=types.ModuleType('root_nav_diagnostic');d.__file__=str(p);exec(compile(raw,str(p),'exec'),d.__dict__)
e=d.module(B/'usb-stage-install-f6f85f45.py',d.ENGINE);m=d.module(B/'launch-floating-usb-6ef7fbb5.py',d.READER)
h=d.module(Path('/mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/fit/settings-close.py'),'2957340d5ffec708ee7b03da0914cfe09eb1a94565792fc97d964af39ddb23d5')
ctx=h.pinned_context(e,Path(binding['fit_root']),json.loads(sys.argv[1]))
x,y=int(sys.argv[2]),int(sys.argv[3]);assert 40<x<1040 and 300<y<1900
assert [x,y]==binding['settings_point']
image=Path(binding['home_png']['path']);assert hashlib.sha256(image.read_bytes()).hexdigest()==sys.argv[4]==binding['home_png']['sha256']
root=B/'native-cpu-753-normal-navigation-v5-01';root.mkdir(exist_ok=False)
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
