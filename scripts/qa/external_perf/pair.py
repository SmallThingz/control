#!/usr/bin/env python3
"""One ordered A-to-B descriptive comparison. No campaign/CPU acceptance."""
import argparse
import json
from pathlib import Path

from extract import pin
from report import checked_file, strict_json, Findings, POLICY, BASELINE, CANDIDATE


def compare(baseline, candidate):
    f = Findings()
    for arm, report, apk in (('baseline', baseline, BASELINE), ('candidate', candidate, CANDIDATE)):
        f.require(report.get('schema') == 'control-external-frame-report-v1' and report.get('policy') == POLICY, 'report_schema', arm=arm)
        f.require(report.get('arm') == arm and report.get('manifest', {}).get('identity', {}).get('apk_sha256') == apk, 'arm_identity', arm=arm)
        f.require(report.get('status') == 'DESCRIPTIVE_COMPLETE' and report.get('issues') == [], 'arm_incomplete', arm=arm)
        f.require(report.get('performance_acceptance') is False, 'unexpected_acceptance', arm=arm)
    a, b = baseline.get('manifest', {}), candidate.get('manifest', {})
    for key in ('pair_id', 'controller_sha256', 'transport', 'caller', 'geometry', 'workload', 'policy'):
        f.require(key in a and key in b and a[key] == b[key], 'pair_context', field=key)
    f.require(a.get('attempt_id') != b.get('attempt_id'), 'same_attempt')
    f.require(a.get('identity', {}).get('boot_id') == b.get('identity', {}).get('boot_id'), 'pair_boot')
    f.require(baseline.get('reader', {}).get('sha256') == candidate.get('reader', {}).get('sha256')
              and bool(baseline.get('reader', {}).get('sha256')), 'reader_source')
    try:
        f.require(baseline['controller']['block']['end']['upper_ns'] < candidate['controller']['block']['start']['lower_ns'], 'not_a_then_b')
    except (KeyError, TypeError):
        f.add('pair_boundary_missing')
    endpoints = {}
    for name in ('app_completion', 'display_presentation'):
        ad = baseline.get('frames', {}).get(name, {}).get('distribution', {})
        bd = candidate.get('frames', {}).get(name, {}).get('distribution', {})
        endpoints[name] = {'baseline': ad, 'candidate': bd, 'candidate_minus_baseline_ns': {}}
        for key in ('p50_ns', 'p95_ns', 'p99_ns'):
            av, bv = ad.get(key), bd.get(key)
            endpoints[name]['candidate_minus_baseline_ns'][key] = bv - av if type(av) is int and type(bv) is int else None
    return {'schema': 'control-external-frame-pair-v1', 'policy': POLICY,
            'status': 'DESCRIPTIVE_COMPLETE' if not f.items else 'INCOMPLETE', 'issues': f.items,
            'performance_acceptance': False, 'campaign_acceptance': False, 'cpu_confidence_satisfied': False,
            'app_causality': False, 'observer_cost_subtraction': False, 'endpoints': endpoints,
            'limits': ['Single A-to-B pair has order/load confounding.', 'Separate endpoint definitions; no FrameMetrics equivalence or old-gate replacement.',
                       'Partial/ambiguous arms remain incomplete even when a descriptive subset is available.']}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--inputs', required=True, help='Hash-bound baseline/candidate report descriptors')
    p.add_argument('--output', required=True)
    a = p.parse_args()
    output = Path(a.output).absolute()
    if '.tmp' not in output.parts or output.exists():
        p.error('Use a new .tmp output')
    envelope_pin = pin(a.inputs)
    try:
        inputs = strict_json(Path(a.inputs).read_text())
        if inputs.get('schema') != 'control-external-frame-pair-inputs-v1':
            raise ValueError('Unsupported pair input schema')
        pins = {arm: checked_file(inputs[arm], Path(a.inputs).resolve().parent) for arm in ('baseline', 'candidate')}
        reports = {arm: strict_json(Path(desc['path']).read_text()) for arm, desc in pins.items()}
        out = compare(**reports)
        for desc in [envelope_pin] + list(pins.values()):
            if pin(desc['path']) != desc:
                out['issues'].append({'code': 'pair_input_changed', 'path': desc['path']})
                out['status'] = 'INCOMPLETE'
        out['input_pins'] = dict(envelope=envelope_pin, **pins)
    except (ValueError, OSError, TypeError, KeyError) as error:
        out = {'schema': 'control-external-frame-pair-v1', 'status': 'INCOMPLETE', 'performance_acceptance': False,
               'issues': [{'code': 'pair_load_failure', 'error': str(error)}]}
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open('x') as f:
        json.dump(out, f, indent=2, allow_nan=False); f.write('\n')
    print(json.dumps({'report': pin(output), 'status': out['status'], 'performance_acceptance': False}))
    return 0 if out['status'] == 'DESCRIPTIVE_COMPLETE' else 2


if __name__ == '__main__':
    raise SystemExit(main())
