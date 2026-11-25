"""Pure argv builder for the retained f233 CM flow; never executes anything."""
from pathlib import PurePosixPath
import re

BASE = PurePosixPath('/data/local/.tmp/control-cm-provider-e4-20261124')
APP = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
FEATURE = 'edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef'
PYTHON = '/data/data/com.termux/files/usr/bin/python'
POSITIVE = ('baseline', 'request-enable', 'resume-enable', 'active', 'call-status', 'call-echo', 'revoked', 'finish')
NEGATIVE = ('baseline', 'request-enable', 'resume-denial', 'denied-inactive', 'finish')


def phase_argv(scenario, phase, attempt):
    if scenario not in ('positive', 'control-decline', 'provider-decline'):
        raise ValueError('scenario')
    if phase not in (POSITIVE if scenario == 'positive' else NEGATIVE):
        raise ValueError('phase_for_scenario')
    if not isinstance(attempt, str) or not re.fullmatch('[A-Za-z0-9_-]{1,64}', attempt):
        raise ValueError('attempt_name')
    state = BASE / 'state' / (attempt + '-' + scenario + '-long.json')
    return [PYTHON, '-B', str(BASE / 'code/feature_flow.py'), phase,
        '--qa-scripts-dir', str(BASE / 'code'), '--state', str(state),
        '--expected-qa-sha256', APP, '--expected-script-sha256', FEATURE,
        '--variant', 'long', '--scenario', scenario]


def local_tool_argv():
    """Explicit separate local exec/read/write exercise; requires admitted backend."""
    return [PYTHON, '-B', str(BASE / 'code/qa_recovery_mcp.py'),
            '--expected-qa-sha256', APP]
