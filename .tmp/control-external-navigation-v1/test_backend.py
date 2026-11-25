"""Real adapter/packet reader against finite fake smart-socket streams, never ADB."""
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import socket
import struct
import tempfile
import unittest
from unittest.mock import patch

from test_controller import C,B,Clock,RUN_ROOT,profile

ENGINE=Path('/workspace/control/docs/qa/20261124-control-app/e4c20fb-usb-normal-resume-01/sources/usb-stage-install-f6f85f45.py')
raw=ENGINE.read_bytes()
assert hashlib.sha256(raw).hexdigest()==C.ENGINE_SHA
spec=importlib.util.spec_from_file_location('exact_f6',ENGINE)
E=importlib.util.module_from_spec(spec);spec.loader.exec_module(E)


def packet(kind,data):return struct.pack('<BI',kind,len(data))+data


class Stream:
    def __init__(self,data):self.data=bytearray(data);self.sent=[]
    def recv(self,n):
        chunk=bytes(self.data[:min(n,3)]);del self.data[:len(chunk)];return chunk
    def sendall(self,data):self.sent.append(data)
    def __enter__(self):return self
    def __exit__(self,*args):return False


class Backend(unittest.TestCase):
    def setUp(self):
        self.network=patch.object(socket,'socket',side_effect=AssertionError('NETWORK_FORBIDDEN'));self.network.start()
        parent=Path(tempfile.mkdtemp(prefix='transport-',dir=RUN_ROOT));parent.chmod(0o700)
        self.store=C.Store(parent/'synthetic-transport');self.clock=Clock()
        self.backend=B.USB(profile(),self.store,E,None,C.Hold)
    def tearDown(self):self.store.close();self.network.stop()
    def wire(self,data,delay=0,changed=False):
        stream=Stream(b'OKAYOKAY'+data);clock=self.clock;p=self.backend.p
        class Adb:
            selected=p['transport']
            def inventory(self):
                clock.n+=delay
                return dict(self.selected,transport_id=10) if changed else self.selected
            def connect(self):return stream
        self.backend.b=Adb();return stream
    def test_drain_matches_exact_f6_valid_stdout_stderr_exit(self):
        raw=packet(1,b'abc')+packet(2,b'warning')+packet(1,b'def')+packet(3,b'\x07')
        oldout,olderr=[],[];oldcode=E.shell_packets(Stream(raw),oldout.append,olderr.append)
        out,err,frames=io.BytesIO(),io.BytesIO(),io.BytesIO()
        code=B.drain_shell(Stream(raw),out,err,frames,C.need)
        self.assertEqual((code,out.getvalue(),err.getvalue()),(oldcode,b''.join(oldout),b''.join(olderr)))
    def test_partial_stdout_bytes_and_framing_survive_eof(self):
        self.wire(struct.pack('<BI',1,9)+b'abc')
        with self.assertRaises(C.Hold):self.backend._command(['/system/bin/screencap','-p'])
        self.assertTrue(self.backend.unknown_command)
        self.assertEqual((self.store.path/'command-00001.stdout').read_bytes(),b'abc')
        self.assertTrue((self.store.path/'command-00001.framing').read_bytes().endswith(struct.pack('<BI',1,9)))
        self.assertFalse((self.store.path/'command-00001.terminal.json').exists())
    def test_partial_header_retained(self):
        self.wire(b'\x01\x05')
        with self.assertRaises(C.Hold):self.backend._command(['/system/bin/id','-u'])
        self.assertTrue((self.store.path/'command-00001.framing').read_bytes().endswith(b'\x01\x05'))
    def test_exit_then_extra_packet_unknown_not_drained(self):
        self.wire(packet(3,b'\x00')+packet(1,b'late'))
        with self.assertRaises(C.Hold):self.backend._command(['/system/bin/id','-u'])
        self.assertTrue(self.backend.unknown_command)
    def test_no_terminal_not_success(self):
        self.wire(packet(1,b'2000\n'))
        with self.assertRaises(C.Hold):self.backend._command(['/system/bin/id','-u'])
        self.assertEqual((self.store.path/'command-00001.stdout').read_bytes(),b'2000\n')
    def test_freshness_after_real_selection_before_input_service(self):
        stream=self.wire(packet(3,b'\x00'),delay=2000000000)
        def fresh():C.need(self.clock.n<1000000000,'dispatch_guard_stale')
        self.backend.prepare_input(0,[900,400])
        with self.assertRaises(C.Hold):self.backend.input(fresh)
        self.assertFalse(self.backend.input_submission_possible);self.assertFalse(self.backend.unknown_command)
        self.assertTrue(any(b'host:transport-id:9' in x for x in stream.sent))
        self.assertFalse(any(b'shell,v2,raw:' in x for x in stream.sent))
    def test_exact_transport_change_holds_before_connect_input(self):
        stream=self.wire(packet(3,b'\x00'),changed=True)
        self.backend.prepare_input(0,[900,400])
        with self.assertRaises(C.Hold):self.backend.input(lambda:None)
        self.assertEqual(stream.sent,[]);self.assertFalse(self.backend.input_submission_possible)
    def test_single_normal_input_argv_and_terminal(self):
        stream=self.wire(packet(3,b'\x00'));self.backend.prepare_input(0,[900,400])
        out=self.backend.input(lambda:None)
        self.assertEqual(out,dict(exit_code=0,drained=True,stdout_bytes=0,stderr_bytes=0))
        commands=[x for x in stream.sent if b'shell,v2,raw:' in x]
        self.assertEqual(len(commands),1);self.assertTrue(commands[0].endswith(b'/system/bin/input -d 0 tap 900 400'))
        self.assertTrue((self.store.path/'command-00001.terminal.json').exists())
        self.assertFalse(self.backend.unknown_command)
    def test_all_bad_framing_rejected_without_retry(self):
        for data in (packet(4,b''),packet(3,b'\0\0'),b''):
            with self.subTest(data=data):
                with self.assertRaises(C.Hold):B.drain_shell(Stream(data),io.BytesIO(),io.BytesIO(),io.BytesIO(),C.need)
    def test_clock_before_bound_process_birth_rejected(self):
        self.backend.read=lambda argv:b'10.00 1.00\n'
        with self.assertRaisesRegex(C.Hold,'clock_before_process_birth'):self.backend.sample_clock()


if __name__=='__main__':unittest.main(verbosity=2)
