"""Bounded AOSP short-identity format controls; no device or input execution."""
from pathlib import Path
import types
import unittest

H=Path(__file__).parent
g=types.ModuleType('short_identity_guard')
exec(compile((H/'continuation_guard.py').read_bytes(),'continuation_guard.py','exec'),g.__dict__)
IDENTITY=[1.,0.,0.,0.,1.,0.,0.,0.,1.]
SHORT='  Display: 0\n    logicalSize=1220x2712\n        transform (ROT_0) (IDENTITY)\n    Windows:\n'


class ShortIdentity(unittest.TestCase):
    def test_reported_exact_short_identity(self):
        self.assertEqual(g.display0_transform(SHORT),IDENTITY)

    def test_short_is_not_unknown_rotated_or_malformed(self):
        for raw in (SHORT.replace('ROT_0','ROT_90'),SHORT.replace('ROT_0','ROT_270'),
                    SHORT.replace('(IDENTITY)','(UNKNOWN)'),SHORT.replace('(IDENTITY)','(SCALE)'),
                    SHORT.replace('1220x2712','0x2712'),SHORT.replace('    Windows:\n',''),
                    SHORT.replace('        transform','        junk\n        transform')):
            with self.subTest(raw=raw):self.assertIsNone(g.display0_transform(raw))

    def test_short_stays_within_single_complete_display0(self):
        other=SHORT.replace('Display: 0','Display: 1')
        self.assertIsNone(g.display0_transform('  Display: 0\n    logicalSize=1220x2712\n'+other))
        self.assertIsNone(g.display0_transform(SHORT+SHORT))
        self.assertIsNone(g.display0_transform(other))
        self.assertEqual(g.display0_transform(SHORT+other),IDENTITY)

    def test_existing_numeric_and_point_rotation_holds_remain(self):
        numeric='  Display: 0\n    logicalSize=1220x2712\n        transform (ROT_0) (IDENTITY)\n            1.0000  0.0000  0.0000\n            0.0000  1.0000  0.0000\n            0.0000  0.0000  1.0000\n    Windows:\n'
        self.assertEqual(g.display0_transform(numeric),IDENTITY)
        current=dict(schema=g.SCHEMA,focus=dict(rotation=1,window='sample'),input=dict(frame=[0,0,100,100]),
                     display0_transform=g.display0_transform(SHORT),input_sha256='a'*64)
        review=dict(input_sha256='a'*64,window='sample',point=[50,50],unobscured=True,visual_evidence_sha256='b'*64)
        with self.assertRaisesRegex(ValueError,'coordinate_transform'):g.input_point(current,50,50,review)
        current['focus']['rotation']=0
        self.assertEqual(g.input_point(current,50,50,review)['argv'][-2:],['50','50'])


if __name__=='__main__':unittest.main(verbosity=2)
