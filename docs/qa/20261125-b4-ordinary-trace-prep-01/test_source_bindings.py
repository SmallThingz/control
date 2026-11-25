"""Host-only exact-source binding controls. Never imports a device-capable module."""
from pathlib import Path
import ast, hashlib, json, re, socket, unittest
socket.socket = lambda *a, **k: (_ for _ in ()).throw(AssertionError("network forbidden"))
P=Path(__file__).parent
B=json.loads((P/'source-bindings.json').read_text())
def digest(b):return hashlib.sha256(b).hexdigest()
def expected(entry):
 raw=Path(entry['source']).read_bytes()
 assert digest(raw)==entry['source_sha256']
 text=raw.decode()
 for old,new in entry['replacements']:
  assert old in text
  text=text.replace(old,new)
 return text.encode()
def validate_sources(overrides=None):
 overrides=overrides or {}
 for e in B['pairs']:
  raw=overrides.get(e['destination'],(P/e['destination']).read_bytes())
  assert raw==expected(e),e['destination']
  assert digest(raw)==e['sha256']
  before=ast.parse(Path(e['source']).read_text());after=ast.parse(raw)
  a=[ast.dump(x,include_attributes=False) for x in before.body if isinstance(x,(ast.FunctionDef,ast.AsyncFunctionDef,ast.ClassDef))]
  b=[ast.dump(x,include_attributes=False) for x in after.body if isinstance(x,(ast.FunctionDef,ast.AsyncFunctionDef,ast.ClassDef))]
  assert a==b,e['destination']+' protected definitions changed'
def config_body(b):
 return '\n'.join(s for s in b.decode().splitlines() if not s.startswith('#') and not s.startswith('unique_session_name:'))
def validate_config(raw=None):
 raw=(P/'expected-config.pbtxt').read_bytes() if raw is None else raw
 assert config_body(raw)==config_body((P/'base-navigation.pbtxt').read_bytes())
 assert b'max_file_size_bytes' not in raw and b'duration_ms' not in raw
 assert b'size_kb: 16384' in raw and b'write_into_file: true' in raw
 assert b'file_write_period_ms: 1000' in raw
class BindingControls(unittest.TestCase):
 def test_exact_six_programs_and_protected_definitions(self):
  self.assertEqual(len(B['pairs']),6);validate_sources()
 def test_config_only_label_change(self):validate_config()
 def test_actual_artifact_identity_and_pending_runtime(self):
  j=json.loads((P/'producer-completed-handoff.json').read_text())
  self.assertEqual(digest((P/'producer-completed-handoff.json').read_bytes()),'444fa7017d5d465b47cf098dc3498bd309cb911e3ddda6fe5192d157dd373f49')
  self.assertEqual(j['signed_apk']['sha256'],'1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8')
  self.assertEqual(j['signed_apk']['bytes'],34552153)
  r=json.loads((P/'runtime.pending.json').read_text())
  self.assertFalse(r['root_admission']);self.assertFalse(r['actual_navigation'])
  for k in ['fresh_caller','fresh_task_activity_window','fresh_boot_id','app_process','surfaceflinger_process','fresh_home_image_sha256','settings_point','trace']:self.assertIsNone(r[k])
  self.assertTrue(all(r['fresh_fit'][k] is None for k in ['before_sha256','guard_sha256','owned_sha256']))
 def test_names_and_lifecycle_preserved(self):
  c=(P/'trace-control.py').read_text();n=(P/'root-b4-normal-navigation-01.py').read_text()
  self.assertIn("ROOT = B / 'b4-planck-normal-trace-01'",c)
  self.assertIn("root=B/'b4-planck-normal-navigation-diagnostic-01'",n)
  self.assertIn("for cycle in (1,2):",n);self.assertIn("for action in ('settings','back'):",n)
  self.assertEqual(n.count('time.sleep(.5)'),2)
  self.assertIn("for mod, sha in ((d, DRIVER)",(P/'fit/settings-close.py').read_text())
  self.assertIn("confirmed restoration required before export",c)
  self.assertIn("unknown startup requires separate reconciliation",c)
  self.assertIn("assert confirmations",c);self.assertIn("exist_ok=False",c)
 def rejected(self,name,old,new):
  raw=(P/name).read_bytes();self.assertIn(old,raw)
  with self.assertRaises(AssertionError):validate_sources({name:raw.replace(old,new)})
 def test_reject_changed_quiet_interval(self):self.rejected('root-b4-normal-navigation-01.py',b'time.sleep(.5)',b'time.sleep(.1)')
 def test_reject_removed_instrumentation_gate(self):self.rejected('root-b4-normal-navigation-01.py',b"assert not m.instrumentation(raw['processes'])['active_section_present']",b'assert True')
 def test_reject_restore_before_export_bypass(self):self.rejected('trace-control.py',b'assert confirmations,',b'assert True,')
 def test_reject_old_app_pin(self):self.rejected('fit/driver.py',b'1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8',b'b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4')
 def test_reject_old_context_namespace(self):self.rejected('root-b4-normal-navigation-01.py',b'b4-planck-observer06-normal-fit-01',b'b13-observer06-normal-fit-01')
 def test_reject_file_cap(self):
  with self.assertRaises(AssertionError):validate_config((P/'expected-config.pbtxt').read_bytes()+b'\nmax_file_size_bytes: 16777216\n')
if __name__=='__main__':unittest.main(verbosity=2)
