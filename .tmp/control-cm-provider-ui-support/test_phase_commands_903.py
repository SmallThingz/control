"""Focused candidate-binding controls; no backend or device calls."""
from pathlib import Path
import hashlib
import json
import types
import unittest

H = Path(__file__).parent


def load(name):
    m = types.ModuleType(name)
    exec(compile((H/(name+'.py')).read_bytes(), name, 'exec'), m.__dict__)
    return m


old = load('phase_commands')
new = load('phase_commands_903')


class Candidate(unittest.TestCase):
    def test_all_eighteen_phase_argv_deltas_only_expected_app_and_new_journal(self):
        for scenario in ('positive','control-decline','provider-decline'):
            for phase in (new.POSITIVE if scenario == 'positive' else new.NEGATIVE):
                with self.subTest(scenario=scenario,phase=phase):
                    prior=old.phase_argv(scenario,phase,'case01')
                    actual=new.phase_argv_903(scenario,phase,'case01')
                    expected=list(prior)
                    expected[expected.index('--expected-qa-sha256')+1]=new.APP
                    expected[expected.index('--state')+1]=str(new.BASE/'state'/('bd555-case01-'+scenario+'-long.json'))
                    self.assertEqual(actual,expected)

    def test_no_negative_call_or_path_escape(self):
        for args in [('control-decline','call-status','case01'),('provider-decline','call-echo','case01'),('positive','baseline','../old'),('other','baseline','case01')]:
            with self.assertRaises(ValueError):new.phase_argv_903(*args)

    def test_profile_pins_and_pending_status(self):
        p=json.loads((H/'phase-profile-903.pending.json').read_bytes())
        self.assertEqual((p['app_sha256'],p['source_commit'],p['library_commit'],p['feature_script_sha256']),
            (new.APP,new.SOURCE,new.LIBRARY,new.FEATURE))
        self.assertFalse(p['installation_observed']);self.assertFalse(p['fixture_current_identity_verified'])
        self.assertFalse(p['provider_flow_passed'])

    def test_original_source_still_exact(self):
        self.assertEqual(hashlib.sha256((H/'phase_commands.py').read_bytes()).hexdigest(),
            '91827d0f05601ab8d57763231abb4a935f77d2711a3cb8aef2986df0968839ef')


if __name__ == '__main__':
    unittest.main(verbosity=2)
