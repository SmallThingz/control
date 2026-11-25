"""Pure prospective903e phase argv. No installation, backend or UI execution."""
from pathlib import PurePosixPath
import re

BASE = PurePosixPath('/data/local/.tmp/control-cm-provider-e4-20261124')
APP = '903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f'
SOURCE = 'bd555487b3c746c65006b606fe1dab2ac7197977'
LIBRARY = 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'
FEATURE = 'edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef'
PYTHON = '/data/data/com.termux/files/usr/bin/python'
POSITIVE = ('baseline', 'request-enable', 'resume-enable', 'active', 'call-status', 'call-echo', 'revoked', 'finish')
NEGATIVE = ('baseline', 'request-enable', 'resume-denial', 'denied-inactive', 'finish')


def phase_argv_903(scenario, phase, attempt):
    if scenario not in ('positive', 'control-decline', 'provider-decline'):
        raise ValueError('scenario')
    if phase not in (POSITIVE if scenario == 'positive' else NEGATIVE):
        raise ValueError('phase_for_scenario')
    if not isinstance(attempt, str) or not re.fullmatch('[A-Za-z0-9_-]{1,64}', attempt):
        raise ValueError('attempt_name')
    # New candidate journals cannot collide with the retained f233 argv namespace.
    state = BASE / 'state' / ('bd555-' + attempt + '-' + scenario + '-long.json')
    return [PYTHON, '-B', str(BASE / 'code/feature_flow.py'), phase,
        '--qa-scripts-dir', str(BASE / 'code'), '--state', str(state),
        '--expected-qa-sha256', APP, '--expected-script-sha256', FEATURE,
        '--variant', 'long', '--scenario', scenario]
