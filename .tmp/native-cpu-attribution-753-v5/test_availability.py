"""Exact-AST host controls. No controller import, subprocess, query or device."""
import ast
import copy
import hashlib
import json
from pathlib import Path
import re
import sys
import unittest

D = Path(__file__).resolve().parent
H = D.parent / 'native-cpu-attribution-b13/v4'
SOURCE = D / 'native_cpu_753_v5.py'
RAW = SOURCE.read_bytes()
assert hashlib.sha256(RAW).hexdigest() == 'f6f3d3b37f316c7bae92875a40026b2c139ee5f41ed1318e5e0ea4e52d3dc10b'
OLD = (H / 'b13-native-cpu-control-v4-init-stop-v2.py').read_bytes()
assert hashlib.sha256(OLD).hexdigest() == '7f8cb551352ee35cdcec3c0c7a1bd8d178e0298a47ec3c5fb8df023ec4628edb'
TREE, OLD_TREE = ast.parse(RAW), ast.parse(OLD)
RUN = Path(sys.argv[1]).resolve(); RUN.mkdir(mode=0o700)
dump = lambda n: ast.dump(n, include_attributes=False)
module = lambda ns: ast.Module(body=ns, type_ignores=[])
F = {n.name:n for n in TREE.body if isinstance(n,ast.FunctionDef)}
OF = {n.name:n for n in OLD_TREE.body if isinstance(n,ast.FunctionDef)}
C = {}
for n in TREE.body:
    if isinstance(n, ast.Assign) and len(n.targets)==1 and isinstance(n.targets[0],ast.Name):
        try: C[n.targets[0].id]=ast.literal_eval(n.value)
        except (ValueError,TypeError): pass
C['APP_AUDIT'] = json.loads((D/'binding.pending.json').read_text())['app_audit']
ENV = dict(C, re=re, Path=Path, json=json, hashlib=hashlib, phase='process-before')
for name in ['real_perf_registration','forced_native_available','validate_binding']:
    exec(compile(module([F[name]]), 'exact-'+name, 'exec'), ENV)
QUERY=(D/'query-v51.2.fixture.txt').read_bytes()
OWNER=dict(pid=5074,uid=9999,start_ticks=93890335,cmdline_sha256='8d3a051e73333b1fa2f30c8bfab02ba5dfa210e76cdcf01a95d8c91092eee781',argv=['/system/bin/traced_perf'])
REG=dict(producer_id=29,producer_name='perfetto.traced_perf',pid=5074,uid=9999,data_source='linux.perf')
parse=ENV['real_perf_registration'];available=ENV['forced_native_available']

def native(lazy=''):
    return dict(init_rc_sha256=C['NATIVE_RC_SHA'],states=dict(zip(C['NATIVE_KEYS'],('running','1',lazy,'1'))))

def complete_binding():
    v=json.loads((D/'binding.pending.json').read_text())
    v.update(identity={'synthetic':True},java_profile_terminal_and_released=True,fresh_fit_reviewed=True,fit_root='/synthetic/fresh-fit',settings_point=[100,400])
    v['target'].update(pid=6001,start_ticks=8001,cmdline_sha256='a'*64)
    for name in ['java_terminal_receipt','fit_receipt','home_png']: v[name]=dict(path='/synthetic/'+name,sha256='b'*64)
    return v

class Controls(unittest.TestCase):
    def reject(self,raw,owner=None,expected=None):
        with self.assertRaises((AssertionError,ValueError,IndexError,UnicodeDecodeError)):
            parse(raw,owner or OWNER,expected)

    def test_exact_real_join(self): self.assertEqual(parse(QUERY,OWNER),REG)
    def test_builtin_alone_rejected(self):
        self.reject(b'\n'.join(l for l in QUERY.splitlines() if b'perfetto.traced_perf' not in l))
    def test_source_missing_real_rejected(self):
        self.reject(QUERY.replace(b'linux.perf                               perfetto.traced_perf (29)',b''))
    def test_foreign_pid_rejected(self): self.reject(QUERY.replace(b'29     5074',b'29     6074'))
    def test_foreign_uid_rejected(self): self.reject(QUERY.replace(b'5074     9999',b'5074     2000'))
    def test_stale_owner_rejected(self): self.reject(QUERY,dict(OWNER,pid=6074))
    def test_stale_registration_id_rejected(self): self.reject(QUERY,expected=dict(REG,producer_id=30))
    def test_wrong_source_id_rejected(self): self.reject(QUERY.replace(b'perfetto.traced_perf (29)',b'perfetto.traced_perf (1)'))
    def test_duplicate_real_producer_rejected(self):
        self.reject(QUERY.replace(b'DATA SOURCES REGISTERED:',b'30 5074 9999 perfetto.traced_perf\n\nDATA SOURCES REGISTERED:'))
    def test_duplicate_id_rejected(self):
        self.reject(QUERY.replace(b'DATA SOURCES REGISTERED:',b'29 9000 9999 foreign\n\nDATA SOURCES REGISTERED:'))
    def test_duplicate_real_source_rejected(self):
        self.reject(QUERY.replace(b'TRACING SESSIONS:',b'linux.perf perfetto.traced_perf (29)\n\nTRACING SESSIONS:'))
    def test_fake_alias_rejected(self): self.reject(QUERY.replace(b'perfetto.traced_perf',b'traced_perf'))
    def test_foreign_flags_on_real_rejected(self): self.reject(QUERY.replace(b'9999            perfetto',b'9999 FROZEN perfetto'))
    def test_missing_header_rejected(self): self.reject(QUERY.replace(b'DATA SOURCES REGISTERED:',b'UNKNOWN SOURCES:'))
    def test_duplicate_header_rejected(self): self.reject(QUERY+b'\nPRODUCER PROCESSES CONNECTED:\n')
    def test_source_outside_section_cannot_satisfy(self):
        line=b'linux.perf                               perfetto.traced_perf (29)'
        self.reject(QUERY.replace(line,b'')+b'\n'+line+b'\n')
    def test_malformed_row_rejected(self): self.reject(QUERY.replace(b'29     5074',b'29     wrong'))
    def test_empty_lazy_is_forced_availability_not_sampling(self): self.assertTrue(available(native('')))
    def test_one_lazy_is_forced_availability_not_sampling(self): self.assertTrue(available(native('1')))
    def test_unknown_lazy_rejected(self): self.assertFalse(available(native('false')))
    def test_forced_state_and_security_still_required(self):
        for key,value in [('init.svc.traced_perf','stopped'),('persist.traced_perf.enable',''),('sys.init.perf_lsm_hooks','0')]:
            v=native();v['states'][key]=value
            with self.subTest(key=key): self.assertFalse(available(v))
        v=native();v['init_rc_sha256']='0'*64;self.assertFalse(available(v))
    def test_pending_binding_not_admitted(self):
        v=json.loads((D/'binding.pending.json').read_text())
        self.assertIsNone(v['identity']); self.assertIsNone(v['target']['pid']); self.assertIsNone(v['target']['start_ticks'])
        with self.assertRaises(AssertionError): ENV['validate_binding'](v)
    def test_complete_synthetic_binding_passes_source_contract_only(self):
        self.assertEqual(ENV['validate_binding'](complete_binding())['target']['pid'],6001)
    def test_wrong_artifact_or_source_rejected(self):
        for key in ['app_source_commit','library_commit']:
            v=complete_binding();v[key]='a'*40
            with self.subTest(key=key),self.assertRaises(AssertionError): ENV['validate_binding'](v)
        v=complete_binding();v['target']['apk_sha256']='0'*64
        with self.assertRaises(AssertionError): ENV['validate_binding'](v)
    def test_pid_birth_not_inherited(self):
        for key in ['pid','start_ticks']:
            v=complete_binding();v['target'][key]=None
            with self.subTest(key=key),self.assertRaises(AssertionError): ENV['validate_binding'](v)
    def test_changed_audit_rejected(self):
        v=complete_binding();v['app_audit']['sha256']='0'*64
        with self.assertRaises(AssertionError): ENV['validate_binding'](v)
    def test_pid_only_config_exact_narrow_derivation(self):
        before=(H/'native-cpu-v4.pending.pbtxt').read_bytes()
        after=(D/'native-cpu-753-v5.pending.pbtxt').read_bytes()
        expected=before.replace(b'Native CPU V4',b'Native CPU 753 V5').replace(b'control-native-cpu-normal-navigation-v4-01',b'control-native-cpu-753-normal-navigation-v5-01').replace(b'        target_cmdline: "app.smallthingz.control.uiqa.cloud"\n',b'')
        self.assertEqual(after,expected);self.assertEqual(after.count(b'target_pid:'),1);self.assertNotIn(b'target_cmdline:',after)
        self.assertIn(b'__FRESH_QA_TGID__',after)
        for term in [b'duration_ms',b'max_file_size_bytes',b'max_daemon_memory_kb']: self.assertNotIn(term,after)
    def test_protected_functions_phases_and_input_loop_unchanged(self):
        self.assertEqual(set(F)-set(OF),{'real_perf_registration','bind_real_registration','forced_native_available'})
        for name in OF:
            if name not in ['readiness','validate_binding']: self.assertEqual(dump(F[name]),dump(OF[name]),name)
        def phase_bodies(tree):
            return {ast.literal_eval(n.test.comparators[0]):n.body for n in ast.walk(tree) if isinstance(n,ast.If) and isinstance(n.test,ast.Compare) and isinstance(n.test.left,ast.Name) and n.test.left.id=='phase' and len(n.test.ops)==1 and isinstance(n.test.ops[0],ast.Eq)}
        normalized=RAW.decode().replace('native-cpu-753-v5.pending.pbtxt','native-cpu-v4.pending.pbtxt')
        a,b=phase_bodies(ast.parse(normalized)),phase_bodies(OLD_TREE)
        self.assertEqual(set(a),set(b))
        for name in b:
            if name not in ['native-ready','start']: self.assertEqual(dump(module(a[name])),dump(module(b[name])),name)
        old_input=ast.parse((H/'root-native-cpu-four-inputs-v4.py').read_bytes());new_input=ast.parse((D/'root_native_cpu_four_inputs_753_v5.py').read_bytes())
        cycle=lambda t:next(n for n in t.body if isinstance(n,ast.For) and isinstance(n.target,ast.Name) and n.target.id=='cycle')
        self.assertEqual(dump(cycle(old_input)),dump(cycle(new_input)))
        self.assertEqual(hashlib.sha256((H/'b13-native-cpu-control-v4-init-stop-v2.py').read_bytes()).hexdigest(),'7f8cb551352ee35cdcec3c0c7a1bd8d178e0298a47ec3c5fb8df023ec4628edb')

suite=unittest.defaultTestLoader.loadTestsFromTestCase(Controls)
r=unittest.TextTestRunner(verbosity=2).run(suite)
(RUN/'result.json').write_text(json.dumps(dict(source_sha256=hashlib.sha256(RAW).hexdigest(),test_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),tests=r.testsRun,failures=len(r.failures),errors=len(r.errors),successful=r.wasSuccessful(),scope='exact AST functions, source contracts and synthetic query fixture; no controller import, CLI, device or runtime'),indent=2)+'\n')
sys.exit(0 if r.wasSuccessful() else 1)
