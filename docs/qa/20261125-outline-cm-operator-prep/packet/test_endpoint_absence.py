"""Focused hidden-window endpoint regression; source import only, no processes/network."""
import os
from pathlib import Path
import socket
import subprocess
import types
import unittest
from unittest.mock import patch
P=Path(os.environ['CONTROL_OPERATOR_SOURCE'])
m=types.ModuleType('operator_absence');m.__file__=str(P)
exec(compile(P.read_bytes(),str(P),'exec'),m.__dict__)
class Absence(unittest.TestCase):
    def setUp(self):
        self.r=object.__new__(m.Runtime);self.r.owned_identity=dict(task=9000,activity='actnew')
        self.no_process=patch.object(subprocess,'Popen',side_effect=AssertionError('process forbidden'));self.no_process.start()
        self.no_socket=patch.object(socket,'socket',side_effect=AssertionError('network forbidden'));self.no_socket.start()
    def tearDown(self):self.no_process.stop();self.no_socket.stop()
    def sample(self,row):return dict(projection={'activities':{}},input_rows=[],all_input_rows=[row] if row else [])
    def test_hidden_fixture_row_is_not_absent(self):
        row='win '+m.COMPONENT+', id=1, displayId=0, inputConfig=NOT_VISIBLE'
        with self.assertRaisesRegex(m.Hold,'fixture_window_present'):self.r.no_fixture(self.sample(row))
    def test_owned_caption_cannot_be_left_behind(self):
        row='Embedded{Miui Caption of Task=9000}, id=1, displayId=0, inputConfig=NOT_VISIBLE'
        with self.assertRaisesRegex(m.Hold,'owned_fixture_window_remains'):self.r.no_fixture(self.sample(row))
    def test_owned_sink_cannot_be_left_behind(self):
        row='actnew ActivityRecordInputSink '+m.COMPONENT+', id=1, displayId=0, inputConfig=NOT_VISIBLE'
        with self.assertRaisesRegex(m.Hold,'fixture_window_present'):self.r.no_fixture(self.sample(row))
    def test_genuine_absence_and_unrelated_caption_pass(self):
        self.r.no_fixture(self.sample(''))
        self.r.no_fixture(self.sample('Embedded{Miui Caption of Task=333}, id=1, displayId=0, inputConfig=NOT_VISIBLE'))
if __name__=='__main__':unittest.main(verbosity=2)
