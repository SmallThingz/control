"""Narrow no-file-cap delta controls; host-only, no prior suite repetition."""
import unittest
from test_controller import C, profile


def receipt():
    return dict(schema='control-external-navigation-capture-ready-v2',ready=True,
                capture_id='synthetic',profile_sha256='4'*64,
                boot_id=profile()['identity']['boot_id'],clock_id=6,
                config_sha256='7'*64,max_file_size_bytes=None,
                buffer_bytes=16777216,max_duration_ms=None)


class CapturePolicy(unittest.TestCase):
    def valid(self, value):
        C.validate_capture(value,profile(),'4'*64)

    def test_allocation_is_not_fixed_file_ceiling(self):
        for size in (1,16777216,67108864):
            with self.subTest(size=size):
                self.valid(dict(receipt(),buffer_bytes=size))

    def test_every_declared_file_cap_rejected_including_zero(self):
        for cap in (0,1,16777216,True,False,'unlimited',0.0):
            with self.subTest(cap=cap),self.assertRaises(C.Hold):
                self.valid(dict(receipt(),max_file_size_bytes=cap))

    def test_duration_abort_rejected_including_zero(self):
        for cap in (0,15000,60000,False,'0'):
            with self.subTest(cap=cap),self.assertRaises(C.Hold):
                self.valid(dict(receipt(),max_duration_ms=cap))

    def test_allocation_must_be_explicit_positive_integer(self):
        for size in (None,0,-1,True,False,16777216.0,'16777216'):
            with self.subTest(size=size),self.assertRaises(C.Hold):
                self.valid(dict(receipt(),buffer_bytes=size))
        value=receipt();del value['buffer_bytes']
        with self.assertRaises(C.Hold):self.valid(value)

    def test_old_schema_fields_not_silently_reinterpreted(self):
        old=receipt();old.update(schema='control-external-navigation-capture-ready-v1',max_file_size_bytes=16777216,duration_ms=None)
        del old['max_duration_ms'];del old['buffer_bytes']
        alias=receipt();alias['duration_ms']=alias.pop('max_duration_ms')
        for value in (old,alias,dict(receipt(),schema='control-external-navigation-capture-ready-v1')):
            with self.subTest(value=value),self.assertRaises(C.Hold):self.valid(value)


if __name__=='__main__':unittest.main()
