"""Exact process-before AST with synthetic proc/query files; no controller import/device."""
import ast
import hashlib
import json
from pathlib import Path
import re
import sys
import unittest

D=Path(__file__).resolve().parent
RAW=(D/'native_cpu_753_v5.py').read_bytes()
assert hashlib.sha256(RAW).hexdigest()=='f6f3d3b37f316c7bae92875a40026b2c139ee5f41ed1318e5e0ea4e52d3dc10b'
TREE=ast.parse(RAW)
F={n.name:n for n in TREE.body if isinstance(n,ast.FunctionDef)}
module=lambda ns:ast.Module(body=ns,type_ignores=[])
ACTIVE=next(n.body for n in ast.walk(TREE) if isinstance(n,ast.If) and isinstance(n.test,ast.Compare) and isinstance(n.test.left,ast.Name) and n.test.left.id=='phase' and isinstance(n.test.ops[0],ast.In) and ast.literal_eval(n.test.comparators[0])==('process-before','process-after'))
RUN=Path(sys.argv[1]).resolve();RUN.mkdir(mode=0o700)
QUERY=(D/'query-v51.2.fixture.txt').read_bytes()
def proc(pid,uid,birth,argv):
    return dict(pid=pid,uid=uid,start_ticks=birth,argv=argv,cmdline_sha256=hashlib.sha256(b'\0'.join(s.encode() for s in argv)+b'\0').hexdigest())

class Fixture:
    def __init__(self,name,lazy=''):
        self.root=RUN/name;self.root.mkdir(mode=0o700)
        self.out=self.root/'process-before';self.out.mkdir()
        self.identity={'synthetic_boot':name}
        self.native=proc(5074,9999,93890335,['/system/bin/traced_perf'])
        self.client=proc(5209,2000,93891360,['/system/bin/perfetto','--background-wait'])
        self.target=proc(6001,11519,8001,['app.smallthingz.control.uiqa.cloud'])
        self.sf=proc(1068,1000,33,['surfaceflinger'])
        self.table={p['pid']:dict(p) for p in [self.native,self.client,self.target,self.sf]}
        self.pidof={'traced_perf':5074,'app.smallthingz.control.uiqa.cloud':6001,'surfaceflinger':1068}
        self.query=self.root/'query.stdout';self.query.write_bytes(QUERY)
        self.capture=dict(identity=self.identity,owner=self.client,capture_active=True,real_registration=dict(query=dict(path=str(self.query),sha256=hashlib.sha256(QUERY).hexdigest()),registration=dict(producer_id=29,producer_name='perfetto.traced_perf',pid=5074,uid=9999,data_source='linux.perf')))
        self.put('native-owner.json',dict(owner=self.native))
        self.put('start/ready.json',self.capture)
        self.calls=[]
        keys=('init.svc.traced_perf','persist.traced_perf.enable','traced.lazy.traced_perf','sys.init.perf_lsm_hooks')
        rc='757876dc3c2c849394c600b5b823d7a1cd45cb8ba63923c90020be45525341eb'
        self.observed=dict(init_rc_sha256=rc,states=dict(zip(keys,('running','1',lazy,'1'))))
        self.env=dict(Path=Path,re=re,json=json,hashlib=hashlib,ROOT=self.root,o=self.out,identity=self.identity,phase='process-before',NATIVE_KEYS=keys,NATIVE_RC_SHA=rc,QA_PACKAGE='app.smallthingz.control.uiqa.cloud',binding={'target':dict(package='app.smallthingz.control.uiqa.cloud',**self.target)},run=self.run,save=lambda n,v:self.put('process-before/'+n,v),native_observation=lambda label:self.observed)
        for name in ['real_perf_registration','forced_native_available','native_process','process','target_process']:
            exec(compile(module([F[name]]),'exact-'+name,'exec'),self.env)
    def put(self,name,value):
        p=self.root/name;p.parent.mkdir(exist_ok=True,parents=True);p.write_text(json.dumps(value)+'\n')
    def execute(self):exec(compile(module(ACTIVE),'exact-active-phase','exec'),self.env)
    def run(self,label,argv,allowed=(0,)):
        self.calls.append(list(argv))
        if argv[0]=='/system/bin/pidof':out=str(self.pidof[argv[1]]).encode()+b'\n'
        elif argv==['/system/bin/getconf','CLK_TCK']:out=b'100\n'
        elif argv[0]=='/system/bin/cat':
            _,pid,kind=argv[1].strip('/').split('/');p=self.table[int(pid)]
            if kind=='stat':out=(pid+' (fixture) '+' '.join(['S']+['0']*18+[str(p['start_ticks'])])).encode()
            elif kind=='status':out=('Uid:\t'+'\t'.join([str(p['uid'])]*4)+'\n').encode()
            elif kind=='cmdline':out=b'\0'.join(s.encode() for s in p['argv'])+b'\0'
            else:raise AssertionError(argv)
        else:raise AssertionError('unexpected/unsafe synthetic operation '+repr(argv))
        return dict(stdout=out,stderr=b'',exit_code=0)

class Controls(unittest.TestCase):
    def case(self,lazy=''):return Fixture(self._testMethodName,lazy)
    def held(self,c):
        with self.assertRaises((AssertionError,KeyError)):c.execute()
        self.assertFalse((c.out/'processes.json').exists())
    def test_empty_lazy_binds_real_live_owner_and_client(self):
        c=self.case();c.execute();j=json.loads((c.out/'native-availability.json').read_text())
        self.assertEqual(j['lazy_property'],'');self.assertFalse(j['target_sampling_proven'])
        self.assertTrue(j['registration_observed_before_start']);self.assertEqual(j['real_registration']['registration']['producer_id'],29)
        self.assertIn(['/system/bin/cat','/proc/5209/stat'],c.calls)
    def test_lazy_one_retains_same_contract(self):
        c=self.case('1');c.execute();self.assertEqual(json.loads((c.out/'native-availability.json').read_text())['lazy_property'],'1')
    def test_unknown_lazy_retained_then_held(self):
        c=self.case('unknown');self.held(c);self.assertEqual(json.loads((c.out/'native-active.json').read_text())['states']['traced.lazy.traced_perf'],'unknown')
    def test_foreign_native_pid_held(self):
        c=self.case();c.pidof['traced_perf']=6074;self.held(c)
    def test_restarted_native_birth_held(self):
        c=self.case();c.table[5074]['start_ticks']+=1;self.held(c)
    def test_dead_capture_client_held(self):
        c=self.case();del c.table[5209];self.held(c)
    def test_restarted_target_held(self):
        c=self.case();c.table[6001]['start_ticks']+=1;self.held(c)
    def test_changed_query_bytes_held(self):
        c=self.case();c.query.write_bytes(QUERY+b'changed');self.held(c)
    def test_stale_registration_record_held(self):
        c=self.case();c.capture['real_registration']['registration']['producer_id']=30;c.put('start/ready.json',c.capture);self.held(c)

r=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Controls))
(RUN/'result.json').write_text(json.dumps(dict(source_sha256=hashlib.sha256(RAW).hexdigest(),test_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),tests=r.testsRun,failures=len(r.failures),errors=len(r.errors),successful=r.wasSuccessful(),scope='exact active phase AST with synthetic process/query I/O only'),indent=2)+'\n')
sys.exit(0 if r.wasSuccessful() else 1)
