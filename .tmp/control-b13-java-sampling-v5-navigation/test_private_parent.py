"""Focused 770/private-parent controls. All device transport is synthetic."""
import importlib.util
import json
import os
from pathlib import Path
import socket
import tempfile
import unittest
from unittest.mock import patch

H=Path(__file__).parent


def load(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m


s=load('private_parent_v5',H/'sampling.py')
old=load('retained_fake_backend',H.parent/'control-b13-java-sampling-v1/test_sampling.py')
v3=load('previous_cmdline_sampler',H.parent/'control-b13-java-sampling-v3-cmdline-padding/sampling.py')
RAW=s.QA.encode()+b'\0'*65


class Backend(old.Backend):
    def __init__(self,b):
        super().__init__(b);self.mode='770';self.owner=2000;self.links=1;self.kind='regular file'
        self.after_file=None;self.after_cat=None

    def shell(self,argv,*,sinks):
        if argv[0]=='/system/bin/stat' and argv[-1].endswith('/methods.trace'):
            self.calls.append(list(argv))
            sinks[0](f'{self.kind}:{self.owner}:{self.mode}:{self.links}:{self.file_inode}:{len(self.file_data)}\n'.encode())
            if self.after_file:self.after_file()
            return {'exit_code':0}
        if argv[0]=='/system/bin/cat' and argv[-1].endswith('/cmdline'):
            self.calls.append(list(argv));sinks[0](RAW);return {'exit_code':0}
        result=super().shell(argv,sinks=sinks)
        if self.after_cat and argv==['/system/bin/cat',self.b['remote_dir']+'/methods.trace']:self.after_cat()
        return result


class PrivateParentControls(unittest.TestCase):
    def setUp(self):
        self.network=patch.object(socket,'socket',side_effect=AssertionError('network forbidden'));self.network.start()
        self.mask=os.umask(0o077);self.root=Path(tempfile.mkdtemp(dir=os.environ['TEST_OUTPUT_ROOT']))
        self.b=dict(remote_dir='/data/local/tmp/control-b13-java-'+'e'*32,
                    process=dict(pid=43210,uid=11519,start_ticks=900001,cmdline_sha256=s.digest(RAW)))
        old.e.save(self.root,'binding.json',self.b);self.a=Backend(self.b)

    def tearDown(self):os.umask(self.mask);self.network.stop()

    def c(self,name,module=s):return module.Capture(self.b,self.root,name,old.e,self.a,lambda:{'synthetic':True})

    def start(self):self.c('start').start()

    def test_original_mode_hold_preserved_and_new_status_accepts_private_770(self):
        self.start()
        with self.assertRaisesRegex(ValueError,'remote_file_owner_links_mode'):self.c('old-status',v3).status()
        self.c('status').status()
        r=json.loads((self.root/'status/result.json').read_text());self.assertTrue(r['runtime_acknowledged']);self.assertFalse(r['completion'])
        self.assertTrue((self.root/'status/file-parent.stdout').exists())
        self.assertEqual(s.digest(RAW),'c2d294664fd1cab4d05c8dace6e3bbf4744259e0b77c39293ea76834350337d4')

    def test_770_not_accepted_without_explicit_opt_in(self):
        self.start()
        with self.assertRaisesRegex(ValueError,'remote_file_owner_links_mode'):self.c('default').file('file')

    def test_exact_mode_only_and_file_owner_type_link_guards(self):
        self.start()
        for i,change in enumerate(({'mode':'771'},{'mode':'772'},{'mode':'777'},{'mode':'0770'},
                                   {'owner':0},{'links':2},{'kind':'directory'})):
            self.a.mode='770';self.a.owner=2000;self.a.links=1;self.a.kind='regular file'
            for k,v in change.items():setattr(self.a,k,v)
            with self.subTest(change=change),self.assertRaisesRegex(ValueError,'remote_file_owner_links_mode'):
                self.c('bad-'+str(i)).file('file',private_parent_770=True)

    def test_parent_mode_uid_and_inode_must_match_at_file_check(self):
        self.start()
        for i,directory in enumerate((b'directory:2000:750:111\n',b'directory:0:700:111\n',b'directory:2000:700:999\n')):
            self.a.directory=directory
            with self.subTest(directory=directory),self.assertRaises(ValueError):
                self.c('parent-'+str(i)).file('file',private_parent_770=True)

    def test_parent_rechecked_after_file_stat_not_only_at_phase_entry(self):
        self.start();self.a.after_file=lambda:setattr(self.a,'directory',b'directory:2000:750:111\n')
        with self.assertRaisesRegex(ValueError,'remote_private_directory'):self.c('status').status()
        self.assertFalse((self.root/'status/result.json').exists())

    def test_missing_pinned_parent_never_authorizes_770(self):
        with self.assertRaises(FileNotFoundError):self.c('no-parent').file('file',private_parent_770=True)

    def test_original_safe_file_modes_still_work(self):
        self.start()
        for mode in ('600','644'):
            self.a.mode=mode;self.c('mode-'+mode).file('file')

    def test_export_preserves_raw_mode_hash_and_no_chmod(self):
        self.start();self.c('stop').stop();self.c('export').export()
        r=json.loads((self.root/'export/result.json').read_text())
        self.assertEqual(r['trace']['sha256'],s.digest(self.a.file_data));self.assertFalse(r['completion'])
        self.assertIn(':770:',(self.root/'export/file-before.stdout').read_text())
        self.assertTrue((self.root/'export/file-before-parent.stdout').exists())
        self.assertTrue((self.root/'export/file-after-parent.stdout').exists())
        self.assertFalse(any(a[0].endswith('chmod') for a in self.a.calls))

    def test_export_rejects_inode_drift_and_keeps_raw_stream(self):
        self.start();self.c('stop').stop();self.a.after_cat=lambda:setattr(self.a,'file_inode',333)
        with self.assertRaisesRegex(ValueError,'trace_changed_or_transfer_mismatch'):self.c('export').export()
        self.assertEqual((self.root/'export/trace.stdout').read_bytes(),self.a.file_data)
        self.assertFalse((self.root/'export/result.json').exists())


if __name__=='__main__':unittest.main(verbosity=2)
