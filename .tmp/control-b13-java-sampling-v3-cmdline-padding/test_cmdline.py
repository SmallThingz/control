"""Narrow actual-cmdline regression and adversarial host controls; sockets forbidden."""
import hashlib
import importlib.util
import os
from pathlib import Path
import socket
import unittest
from unittest.mock import patch

H=Path(__file__).parent


def load(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
    return module


s=load('padding_v3',H/'sampling.py')
old=load('padding_original',H.parent/'control-b13-java-sampling-v1/sampling.py')
RAW=bytes.fromhex('6170702e736d616c6c7468696e677a2e636f6e74726f6c2e756971612e636c6f75640000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000')
RAW_SHA='c2d294664fd1cab4d05c8dace6e3bbf4744259e0b77c39293ea76834350337d4'


def stat(pid=12488,birth=900123):
    return (str(pid)+' (qa) with spaces) '+' '.join(['S']+['0']*18+[str(birth)]+['0']*10)+'\n').encode()


class CmdlineControls(unittest.TestCase):
    def setUp(self):
        self.net=patch.object(socket,'socket',side_effect=AssertionError('network forbidden'));self.net.start()
        self.p=dict(pid=12488,uid=11519,start_ticks=900123,cmdline_sha256=RAW_SHA)
        self.status=b'Uid:\t11519\t11519\t11519\t11519\n'
        self.b=dict(schema='control-b13-java-sampling-v1',process=self.p,context_sha256={},
                    remote_dir='/data/local/tmp/control-b13-java-'+'d'*32,audit='/synthetic/no-read')

    def tearDown(self):self.net.stop()

    def test_actual_99_bytes_original_failure_new_pass(self):
        self.assertEqual(len(RAW),99);self.assertEqual(RAW,s.QA.encode()+b'\0'*65)
        self.assertEqual(hashlib.sha256(RAW).hexdigest(),RAW_SHA)
        with self.assertRaisesRegex(ValueError,'process_cmdline'):
            old.process_identity(stat(),self.status,RAW,self.p)
        s.process_identity(stat(),self.status,RAW,self.p)

    def test_terminated_exact_argv0_with_only_padding(self):
        for n in (1,2,65,128):
            raw=s.QA.encode()+b'\0'*n
            with self.subTest(n=n):s.process_identity(stat(),self.status,raw,dict(self.p,cmdline_sha256=s.digest(raw)))

    def test_wrong_or_unterminated_argv_reject_even_with_matching_raw_hash(self):
        qa=s.QA.encode()
        for raw in (b'',qa,b'\0',b'x'+qa+b'\0',qa+b'x\0',qa+b' \0',qa+b'\0second\0',qa+b'\0\0second\0',b'\0'+qa+b'\0',qa+b'\0\n'):
            with self.subTest(raw=raw),self.assertRaisesRegex(ValueError,'process_cmdline'):
                s.process_identity(stat(),self.status,raw,dict(self.p,cmdline_sha256=s.digest(raw)))

    def test_entire_raw_hash_remains_exact_not_normalized(self):
        for raw,sha in ((RAW,s.digest(s.QA.encode()+b'\0')),(RAW[:-1],RAW_SHA),(RAW,'f'*64)):
            with self.subTest(rawlen=len(raw),sha=sha),self.assertRaisesRegex(ValueError,'process_cmdline'):
                s.process_identity(stat(),self.status,raw,dict(self.p,cmdline_sha256=sha))

    def test_pid_birth_and_each_uid_column_still_reject(self):
        for raw in (stat(pid=12489),stat(birth=900124)):
            with self.subTest(raw=raw),self.assertRaises(ValueError):s.process_identity(raw,self.status,RAW,self.p)
        for column in range(4):
            ids=['11519']*4;ids[column]='2000'
            with self.subTest(column=column),self.assertRaisesRegex(ValueError,'process_uids'):
                s.process_identity(stat(),('Uid:\t'+'\t'.join(ids)+'\n').encode(),RAW,self.p)

    def test_prepare_actual_raw_hash_reaches_artifact_validation(self):
        with patch.object(old,'pinned',side_effect=AssertionError('must not read')) as pin, self.assertRaisesRegex(ValueError,'process_binding'):
            old.prepare(self.b)
        pin.assert_not_called()
        with patch.object(s,'pinned',side_effect=RuntimeError('artifact validation reached')) as pin, self.assertRaisesRegex(RuntimeError,'artifact validation reached'):
            s.prepare(self.b)
        pin.assert_called_once_with('/synthetic/no-read',s.AUDIT)

    def test_prepare_bad_hash_syntax_holds_before_any_artifact_read(self):
        for sha in (None,True,1,'','a'*63,'a'*65,'G'*64,'A'*64,RAW_SHA+'\n'):
            with self.subTest(sha=sha),patch.object(s,'pinned',side_effect=AssertionError('must not read')) as pin, self.assertRaisesRegex(ValueError,'process_binding'):
                s.prepare(dict(self.b,process=dict(self.p,cmdline_sha256=sha)))
            pin.assert_not_called()


if __name__=='__main__':unittest.main(verbosity=2)
