"""Read-only endpoint evidence around Newton's separately owned floating protocol.

No launch, input, global write, retry or cleanup action is implemented here.
The caller supplies the already hash-verified frozen metadata/core modules.
"""
import hashlib
import json
import os
from pathlib import Path

EXPECTED_BOOT = '38dbc44a-275f-4a97-8b1f-1a597938efaa'
QA_METADATA_SHA = '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'
CORE_SHA = '91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10'

def save(out, name, value):
    with (out / name).open('x') as stream:
        json.dump(value, stream, sort_keys=True); stream.write('\n')
        stream.flush(); os.fsync(stream.fileno())

def observe(q, core, out, label):
    """Call only after exact frozen-module identity and owned-directory checks."""
    assert label in ('before', 'after')
    display = q.command('/system/bin/dumpsys', 'window', 'displays')
    with (out / (label + '-display-private.txt')).open('x') as stream:
        stream.write(display); stream.flush(); os.fsync(stream.fileno())
    value = dict(size=q.command('/system/bin/wm', 'size'),
                 density=q.command('/system/bin/wm', 'density'),
                 font_scale=q.command('/system/bin/settings', 'get', 'system', 'font_scale'),
                 focus=core.focus(display),
                 boot=Path('/proc/sys/kernel/random/boot_id').read_text().strip())
    save(out, label + '.json', value)
    return value

def admission(before):
    if before['boot'] != EXPECTED_BOOT:
        raise ValueError('boot_changed')
    # These are the approved CM configuration facts, never commands to repair it.
    if before['density'] != 'Physical density: 480\nOverride density: 464\n':
        raise ValueError('density_not_approved')
    if before['size'] != 'Physical size: 1220x2712\n':
        raise ValueError('display_size_not_approved')
    if before['focus']['rotation'] != 0:
        raise ValueError('rotation_not_approved')

def compare(before, after):
    fields = ('size', 'density', 'font_scale', 'focus', 'boot')
    return {key + '_samples_equal': before[key] == after[key] for key in fields}

def complete(protocol, endpoint_checks):
    """Require the complete raw-stream evaluator plus fresh final external checks.

    No boolean host-attestation substitute. The eventual operator must derive
    the five absence/preservation/order checks from retained actual observations
    after instrumentation EOF; compare() alone deliberately cannot pass this.
    """
    return bool(type(protocol) is dict
                and protocol.get('schema') == 'outline-e8d8-terminal-evaluation-v1'
                and protocol.get('passed') is True
                and protocol.get('whole_stream_through_final_terminal_and_eof') is True
                and type(protocol.get('junit')) is dict
                and protocol.get('junit', {}).get('passed') is True
                and protocol.get('negative_phases') == []
                and type(endpoint_checks) is dict
                and set(endpoint_checks) == {
                    'size_samples_equal', 'density_samples_equal', 'font_scale_samples_equal',
                    'focus_samples_equal', 'boot_samples_equal', 'fixture_activities_absent',
                    'fixture_windows_absent', 'fixture_instrumentation_absent',
                    'qa_and_production_preserved', 'observed_after_instrumentation_eof'}
                and all(v is True for v in endpoint_checks.values()))
