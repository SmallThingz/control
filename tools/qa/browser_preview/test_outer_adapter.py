"""Synthetic raw/dispatch controls; no device constructors or actual transport."""
import hashlib, importlib.util, json, tempfile, unittest
from pathlib import Path
from test_receipt_gate import ReceiptControls
ROOT=Path(__file__).resolve().parent
def load(name,path):
 s=importlib.util.spec_from_file_location(name,path);m=importlib.util.module_from_spec(s);s.loader.exec_module(m);return m
wire=load('browserwire',ROOT/'outer/deps/browser_wire.py')
op=load('browseroperator',ROOT/'outer/run_browser_preview_once.py')
class OuterControls(unittest.TestCase):
 def fixture(self):
  rows,final,old=ReceiptControls().fixture()
  b=dict(app_sha256='a'*64,test_sha256='b'*64,source_revision='c'*40,library_revision='d'*40,certificate_sha256='e'*64,target_uid=11519,owned_task_id=73,admitted_existing_ime='public.ime/.Service',geometry='1000x782@0',floating_reference=old['physical_floating_reference'])
  identity=wire.expected_identity(b)
  for r in [*rows,final]:r.update(identity)
  for r in rows:r.update(qa_uptime_ms=1,qa_elapsed_ms=2,qa_wall_ms=3,physical_display=0)
  final['stream']='\nOK (1 test)\n';j=dict(**{'class':wire.CLASS},test=wire.METHOD,numtests=1,current=1)
  return [('status',rows[0],'0'),('status',dict(j),'1')]+[('status',r,'0') for r in rows[1:]]+[('status',dict(j),'0'),('result',final,'-1')],b
 def encode(self,frames):
  out=[]
  for kind,row,code in frames:
   for k,v in row.items():
    if type(v) is bool:v=str(v).lower()
    out.append(('INSTRUMENTATION_STATUS: ' if kind=='status' else 'INSTRUMENTATION_RESULT: ')+k+'='+str(v)+'\n')
   out.append(('INSTRUMENTATION_STATUS_CODE: ' if kind=='status' else 'INSTRUMENTATION_CODE: ')+code+'\n')
  return ''.join(out).encode()
 def terminal(self,raw):
  t=dict(signal=None,exit_code=0)
  for c,r in [('stdout',raw),('stderr',b'')]:t.update({c+'_closed':True,c+'_eof_observed':True,c+'_lost_bytes':0,c+'_bytes':len(r),c+'_sha256':hashlib.sha256(r).hexdigest(),c+'_delivered_bytes':len(r),c+'_delivered_sha256':hashlib.sha256(r).hexdigest(),c+'_storage_complete':True,c+'_storage_errors':[]})
  return t
 def evaluate(self,f,b):
  raw=self.encode(f);return wire.evaluate(raw,b'',self.terminal(raw),b)
 def test_positive_raw_complete_visual_false(self):
  r=self.evaluate(*self.fixture());self.assertTrue(r['passed'],r);self.assertEqual(len(r['_images']),3);self.assertFalse(r['visual_qualification'])
 def test_late_negative_after_terminal_without_envelope(self):
  f,b=self.fixture();raw=self.encode(f)+b'INSTRUMENTATION_STATUS: qa_phase=late_owned_cleanup_required\n';r=wire.evaluate(raw,b'',self.terminal(raw),b)
  self.assertFalse(r['passed']);self.assertEqual(r['negative_phases'],['late_owned_cleanup_required'])
 def test_each_eof_loss_storage_unknown_holds(self):
  f,b=self.fixture();raw=self.encode(f)
  for k,v in [('stdout_eof_observed',False),('stderr_eof_observed',False),('exit_code',None),('stdout_lost_bytes',1),('stderr_storage_complete',False),('stdout_delivered_bytes',0)]:
   t=self.terminal(raw);t[k]=v
   with self.subTest(key=k):self.assertFalse(wire.evaluate(raw,b'',t,b)['passed'])
 def test_premature_case_raw_holds(self):
  f,b=self.fixture();i=next(i for i,(_,r,_) in enumerate(f) if r.get('qa_phase')=='browser_preview_case_result');f.insert(2,f.pop(i));self.assertFalse(self.evaluate(f,b)['passed'])
 def test_bool_end_counter_holds(self):
  f,b=self.fixture();next(r for _,r,_ in f if r.get('qa_phase')=='browser_image_end')['browser_image_chunks']=True;self.assertFalse(self.evaluate(f,b)['passed'])
 def test_exact_named_junit_not_summary_only(self):
  f,b=self.fixture();f[-2][1]['test']='wrong';self.assertFalse(self.evaluate(f,b)['passed'])
 def test_unframed_trailing_bytes_hold(self):
  f,b=self.fixture();raw=self.encode(f)+b'unrelated trailing bytes\n';self.assertFalse(wire.evaluate(raw,b'',self.terminal(raw),b)['passed'])
 def test_unbound_before_runtime(self):
  self.assertTrue(all(getattr(op,k) is None for k in ('APP','APP_BYTES','TEST','TEST_BYTES','SOURCE','LIBRARY','CERT')))
  with self.assertRaisesRegex(ValueError,'future_signed_pair_unbound'):op.validate_inputs({}, {}, '0'*64, '1'*64, 'test')
 def test_split_arm_once_new_phase_admitted(self):
  _,b=self.fixture();calls=[];d=op.Dispatch(wire.expected_identity(b),lambda:calls.append(1),[])
  for phase in ('physical_artifacts_verified','physical_float_launch_armed','browser_preview_copy_requested'):
   raw=self.encode([('status',dict(d.identity,qa_phase=phase),'0')])
   for i in range(0,len(raw),7):d.feed(raw[i:i+7])
  self.assertEqual(calls,[1]);self.assertFalse(d.failed)
  d.feed(self.encode([('status',dict(d.identity,qa_phase='physical_float_launch_armed'),'0')]))
  self.assertTrue(d.failed);self.assertEqual(calls,[1])
 def test_unknown_launch_no_replay(self):
  _,b=self.fixture();calls=[]
  def launch():calls.append(1);raise RuntimeError('unknown after send')
  d=op.Dispatch(wire.expected_identity(b),launch,[]);raw=self.encode([('status',dict(d.identity,qa_phase='physical_artifacts_verified'),'0'),('status',dict(d.identity,qa_phase='physical_float_launch_armed'),'0')]);d.feed(raw);d.feed(raw)
  self.assertTrue(d.failed and d.consumed);self.assertEqual(calls,[1])
 def test_evidence_before_arm_hold(self):
  _,b=self.fixture();d=op.Dispatch(wire.expected_identity(b),lambda:self.fail('dispatch'),[]);d.feed(self.encode([('status',dict(d.identity,qa_phase='browser_preview_copy_requested'),'0')]));self.assertTrue(d.failed);self.assertFalse(d.consumed)
 def test_partial_raw_sink_retained_unknown(self):
  with tempfile.TemporaryDirectory(dir="/dev/shm") as td:
   cap=op.Capture(Path(td),'synthetic');cap.dispatched=True;cap.write(0,b'partial');cap.close();r=cap.receipt()
   self.assertEqual((Path(td)/'synthetic.stdout').read_bytes(),b'partial');self.assertEqual(r['outcome'],'unknown');self.assertFalse(r['stdout_eof_observed']);self.assertFalse(r['retry_allowed'])
if __name__=='__main__':unittest.main(verbosity=2)
