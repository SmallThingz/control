import copy
import importlib.util
from pathlib import Path
import sys
import unittest
from platform_stubs import classify_overlaps, mapping_stubs, verify_mapping_identity

P = Path('/workspace/control/scripts/qa_shared_abi.py')
s = importlib.util.spec_from_file_location('fixture_abi', P)
m = importlib.util.module_from_spec(s); sys.modules[s.name] = m; s.loader.exec_module(m)
N = 'Landroid/window/OnBackInvokedCallback;'
MID = 'a' * 64
MAPPING = ('# compiler_version: 9.5.28\n# pg_map_id: ' + MID + '\n'
           'android.window.OnBackInvokedCallback -> android.window.OnBackInvokedCallback:\n'
           '# {"id":"com.android.tools.r8.synthesized"}\n'
           '    void <clinit>() -> <clinit>\n'
           '      # {"id":"com.android.tools.r8.synthesized"}\n')


class Controls(unittest.TestCase):
    def setUp(self):
        self.app = {N: m.Definition(parents=('Ljava/lang/Object;',), methods={('<clinit>', '()V')}, access_flags=0x1601)}
        self.sdk = {N: m.Definition(parents=('Ljava/lang/Object;',), access_flags=0x601)}
        self.candidates = mapping_stubs(MAPPING)

    def test_minimal_class_and_interface(self):
        self.assertEqual((len(classify_overlaps(self.app, self.sdk, self.candidates)[0]), classify_overlaps(self.app,self.sdk,self.candidates)[1]), (1, []))
        self.app[N].access_flags = 0x1001; self.sdk[N].access_flags = 0x21
        self.assertEqual(len(classify_overlaps(self.app,self.sdk,self.candidates)[0]), 1)

    def test_independent_invalid_declarations_rejected(self):
        mutations = [('app', 'access_flags', 1), ('sdk', 'access_flags', 0x600),
                     ('sdk', 'access_flags', 1), ('app', 'parents', ('Lother/Parent;',)),
                     ('app', 'fields', {('value', 'I')}),
                     ('app', 'methods', {('<clinit>', '()V'), ('call', '()V')})]
        for where, field, value in mutations:
            with self.subTest(where=where, field=field, value=value):
                a, p = copy.deepcopy(self.app), copy.deepcopy(self.sdk)
                setattr((a if where == 'app' else p)[N], field, value)
                self.assertEqual(len(classify_overlaps(a,p,self.candidates)[1]),1)

    def test_marker_or_identity_alone_insufficient(self):
        for text in [MAPPING.replace('      # {"id":"com.android.tools.r8.synthesized"}\n',''),
                     MAPPING.replace('# {"id":"com.android.tools.r8.synthesized"}\n','',1),
                     MAPPING.replace('android.window.OnBackInvokedCallback ->','other.Class ->',1),
                     MAPPING.replace('void <clinit>() -> <clinit>', 'void run() -> run')]:
            with self.subTest(text=text):
                self.assertEqual(len(classify_overlaps(self.app,self.sdk,mapping_stubs(text))[1]),1)

    def test_ordinary_platform_duplicate_rejected(self):
        self.assertEqual(len(classify_overlaps(self.app,self.sdk,set())[1]),1)

    def test_non_android_synthetic_duplicate_rejected(self):
        self.assertEqual(len(classify_overlaps({'Lcustom/C;':self.app[N]}, {'Lcustom/C;':self.sdk[N]}, {'Lcustom/C;'})[1]),1)

    def test_mapping_link(self):
        marker = {'pg-map-id':MID, 'version':'9.5.28','backend':'dex','compilation-mode':'release'}
        self.assertEqual(verify_mapping_identity(MAPPING,[marker]),MID)
        for field,value in [('pg-map-id','b'*64),('version','wrong'),('backend','cf'),('compilation-mode','debug')]:
            with self.subTest(field=field):
                bad = dict(marker); bad[field]=value
                with self.assertRaises(ValueError): verify_mapping_identity(MAPPING,[bad])
        for text,markers in [(MAPPING,[]),(MAPPING+'# pg_map_id: '+MID+'\n',[marker])]:
            with self.assertRaises(ValueError): verify_mapping_identity(text,markers)

    def test_duplicate_mapping_output_rejected(self):
        with self.assertRaises(ValueError): mapping_stubs(MAPPING+MAPPING)

    def test_original_inaccessible_edge_still_rejected_both_graphs(self):
        self.app.update({'Lqd;':m.Definition(parents=('Lkotlin/collections/Hidden;',),access_flags=0x401),
                         'Lkotlin/collections/Hidden;':m.Definition(access_flags=0)})
        for definitions in ({**self.sdk,**self.app},{**self.app,**self.sdk}):
            self.assertEqual(m.inheritance_access_errors(self.app,definitions)[0]['child'],'Lqd;')


if __name__ == '__main__': unittest.main(verbosity=2)
