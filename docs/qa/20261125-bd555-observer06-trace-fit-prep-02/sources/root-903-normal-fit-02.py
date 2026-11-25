import hashlib,json,os,types,time
from pathlib import Path
os.umask(0o077)
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
p=Path('/mnt/downloads/control-usb-903-normal-fit-prep-20261125-01/sources/run-active-lifecycle-86fb2372.py');raw=p.read_bytes();assert hashlib.sha256(raw).hexdigest()=='86fb2372d9fe9793280997296ecf1ceaf115c56ac8e6b1ab09a8c02b7c6df786'
d=types.ModuleType('root_f1_fit');d.__file__=str(p);exec(compile(raw,str(p),'exec'),d.__dict__)
e=d.module(B/'usb-stage-install-f6f85f45.py',d.ENGINE)
m=d.module(B/'launch-floating-usb-6ef7fbb5.py',d.READER)
h=d.module(Path('/mnt/downloads/control-usb-903-normal-fit-prep-20261125-01/sources/settings-close-root-v4-903.py'),'7aff386dcdf570027345f374b0006787a28a9d040d51aee62411ead118357bdc')
out=B/'bd555-observer06-normal-fit-02';out.mkdir(mode=0o700,exist_ok=False)
save=lambda name,value:e.save(out,name,value)
start=time.time()
def fresh():assert 0<=time.time()-start<90,'dispatch admission expired'
before=d.observe(e,m,dict(serial='MZONCYTO5DW8Y9S8',usb='3-2',transport_id=1));save('before.json',before)
a=m.Adb();a.admit();reader=m.Reader(a);raw=m.collect(reader);guard=m.guard(raw,before['focus']['component']);save('guard.json',guard)
assert guard['focus']==before['focus']
assert before['observer']['apk']['sha256']==d.OBSERVER
nonce=os.urandom(16).hex();jar='/data/local/tmp/control-usb-physical-e4-20261124/control-floating-launch-usb.jar'
b=e.Adb();assert e.checked(b,['/system/bin/sha256sum',jar]).strip()==d.HELPER+'  '+jar
def helper(mode):
 argv=['/system/bin/env','-u','LD_LIBRARY_PATH','-u','LD_PRELOAD','CLASSPATH='+jar,'/system/bin/app_process','/system/bin','ControlFloatingLaunch',mode,nonce,'40','300','1040','1900']
 fresh();response=h.command(e,b,out,mode,argv);v=json.loads(response)
 assert v['uid']==2000 and v['mode']==mode and v['nonce']==nonce and v['bounds']=='40 300 1040 1900' and v['display']==0 and v['windowing_mode']==5
 assert v.get('launched') is False if mode=='probe' else v.get('start_result')==0
helper('probe')
latest=d.observe(e,m,dict(serial='MZONCYTO5DW8Y9S8',usb='3-2',transport_id=1));save('dispatch-before.json',latest)
assert all(e.unchanged(before['public'],latest['public']).values())
assert all(before[k]==latest[k] for k in ('focus','ime','external_activity_sha256','target','observer'))
helper('launch')
raw=m.collect(reader);owned=h.post_launch_structural(m,raw,guard,11519);save('owned.json',owned);save('projection.json',m.qa_projection(raw))
assert owned['logical_bounds']==(40,300,1040,1900) and owned['density_dpi']==421 and owned['rotation_degrees']==0 and owned['physical_frame']==(40,300,1040,1900)
assert owned['permission_prompt'] is None
now=m.focus(m.display_zero(reader.query('/system/bin/dumpsys window displays')));assert now==owned['current_focus']
png=h.command(e,b,out,'home-screen',['/system/bin/screencap','-p']);(out/'home.png').write_bytes(png)
assert png.startswith(bytes.fromhex('89504e470d0a1a0a'))
save('home-capture.json',dict(exit_code=0,bytes=len(png),sha256=hashlib.sha256(png).hexdigest(),manual_visual_fit=False))
print(json.dumps(dict(owned=owned,home_png=str(out/'home.png'),visual_fit=False)),flush=True)
