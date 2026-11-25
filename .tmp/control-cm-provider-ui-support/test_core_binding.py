"""Focused offline core allowlist controls; no module/device execution."""
from pathlib import Path
import types
import unittest

HERE = Path(__file__).parent
suite = types.ModuleType('retained_support_tests')
suite.__file__ = str(HERE / 'test_support.py')
exec(compile((HERE/'test_support.py').read_bytes(), suite.__file__, 'exec'), suite.__dict__)


class CoreBindings(unittest.TestCase):
    def test_both_exact_cores_and_reject_unreviewed_core(self):
        fixture = suite.Guards();fixture.setUp()
        core = types.SimpleNamespace(projection=lambda raw: fixture.p, protected=lambda p,uid: {'unchanged':True})
        identities = {'qa': {'uid':10716, 'sha256':suite.g.APP}}
        for sha in ('391daf7b958db9395e1244c1dab8cd0b0de19207e70e3c63617280140ed4f7c2',
                    '91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10'):
            with self.subTest(sha=sha):
                fixture.binding['core_sha256'] = sha
                self.assertIs(suite.g.context(core, {}, fixture.binding, identities), fixture.p)
        fixture.binding['core_sha256'] = '0' * 64
        with self.assertRaisesRegex(ValueError, 'core_binding'):
            suite.g.context(core, {}, fixture.binding, identities)


if __name__ == '__main__':
    unittest.main(verbosity=2)
