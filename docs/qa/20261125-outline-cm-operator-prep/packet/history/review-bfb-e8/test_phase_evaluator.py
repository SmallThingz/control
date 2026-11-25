"""Focused host-only new API/whole-stream controls; no device/suite rerun."""
import copy
import io
import json
import socket
import subprocess
import unittest
from unittest.mock import patch

import outline_phase_evaluator as p
import operator_endpoints as endpoints


def frame(kind, fields, code):
    prefix = 'INSTRUMENTATION_STATUS: ' if kind == 'status' else 'INSTRUMENTATION_RESULT: '
    suffix = 'INSTRUMENTATION_STATUS_CODE: ' if kind == 'status' else 'INSTRUMENTATION_CODE: '
    return ''.join(prefix + k + '=' + str(v) + '\n' for k, v in fields.items()) + suffix + str(code) + '\n'


def fixture():
    # Deliberately synthetic hashes/IDs; no real artifact or phone acceptance.
    a = p.api()
    b = dict(test_revision=p.SOURCE, production_revision=p.PRODUCTION, fixture_sha256='a'*64,
             helper_sha256='b'*64, nonce='c'*32, reference_sha256='d'*64,
             fit_evidence_sha256='e'*64, task_id=42, fixture_uid=10743, left=64, top=350)
    args = p.arguments(b)
    record = p.admission_record(b, 'proceed', 42, b['fit_evidence_sha256'], launch_state='known_owned')
    common = dict(outline_contract=p.VERSION, outline_package=p.PACKAGE, outline_runner=p.RUNNER,
                  outline_selection=args['class'], outline_uid='10743', outline_nonce=b['nonce'],
                  outline_fixture_sha256=b['fixture_sha256'], outline_test_revision=p.SOURCE,
                  outline_production_revision=p.PRODUCTION, outline_reference_sha256=b['reference_sha256'])
    post = dict(outline_admission_sha256=p.sha(record), outline_fit_evidence_sha256=b['fit_evidence_sha256'])
    inode = dict(outline_admission_path='/data/user/0/'+p.PACKAGE+'/files/outline-floating-'+b['nonce']+'/admission.txt',
                 outline_admission_uid='10743', outline_admission_parent_dev='1', outline_admission_parent_ino='2',
                 outline_admission_dev='1', outline_admission_ino='3')
    names = ['outline_artifacts_verified', 'outline_launch_armed', 'outline_host_before_visible',
             'outline_host_waiting_fit', 'outline_fit_admitted']
    names += [n for _ in range(8) for n in ('outline_fixture_begin', 'outline_fixture_closed')]
    names += ['outline_cleanup_requested', 'outline_cleanup_terminal']
    phases = []
    for i, n in enumerate(names):
        f = dict(common, outline_phase=n, outline_sequence=str(i+1), outline_elapsed_ns=str((i+1)*100))
        if i >= 4:
            f.update(post)
        if i in (0, 1, 3, 4):
            f.update(inode)
        if i in (2, 3, 4):
            f.update(outline_task_id='42', outline_bounds='64 350 1624 1570', outline_density_dpi='464',
                     outline_display_id='0', outline_rotation='0', outline_multi_window='true',
                     outline_pip='false', outline_focused='false',
                     outline_external_mode_scale_fit_verified_by_runner='false')
        if 5 <= i <= 20:
            nfixture = (i-5)//2+1
            f.update(outline_fixtures_started=str(nfixture),
                     outline_fixtures_closed=str(nfixture-1 if i%2 else nfixture),
                     outline_fixture_active='true' if i%2 else 'false')
        phases.append(f)
    final = dict(common, **post, outline_task_id='42', outline_cleanup_snapshot_elapsed_ns='2250',
                 stream='\n\nTime: 1.0\n\nOK (5 tests)\n\n')
    final.update({k: str(v).lower() for k, v in a['normal_cleanup_required_values'].items()})
    phases[-1].update(final)  # Expected repeated stream summary in cleanup STATUS and final RESULT.
    terminal = dict(exit_code=0, signal=None, stdout_closed=True, stderr_closed=True,
                    stdout_lost_bytes=0, stderr_lost_bytes=0)
    helpers = {}
    for mode in ('probe', 'launch', 'admit'):
        val = dict(schema=p.VERSION, mode=mode, uid=0, nonce=b['nonce'])
        if mode != 'admit':
            val.update(bounds='64 350 1624 1570', display=0, windowing_mode=5,
                       target_package=p.PACKAGE, target_activity=a['activity'], launch_method='reviewed Method')
            val.update({'launched':False} if mode == 'probe' else {'start_result':0})
        else:
            val.update(decision='proceed', task_id=42, fixture_sha256=b['fixture_sha256'],
                       reference_sha256=b['reference_sha256'], evidence_sha256=b['fit_evidence_sha256'],
                       admission_path=inode['outline_admission_path'], admission_sha256=p.sha(record),
                       bytes=len(record), fixture_uid=10743, parent_dev=1, parent_ino=2, file_dev=1, file_ino=3)
        helpers[mode] = dict(terminal, stdout=json.dumps(val), stderr='', helper_sha256=b['helper_sha256'])
    return dict(binding=b, phases=phases, final=final, terminal=terminal, helpers=helpers, admission_bytes=record)


def stdout(f):
    # Real shape: artifacts precede JUnit; first test waits for the one floating host.
    methods = p.api()['methods']
    pieces = [frame('status', f['phases'][0], 0)]
    cursor = 1
    for i, method in enumerate(methods, 1):
        fields = dict(class_=p.api()['test_class'], current=str(i), id='AndroidJUnitRunner',
                      numtests='5', stream='\n'+p.api()['test_class']+':' if i==1 else '', test=method)
        fields['class'] = fields.pop('class_')
        pieces.append(frame('status', fields, 1))
        if i == 1:
            pieces += [frame('status', x, 0) for x in f['phases'][1:5]]
            cursor = 5
        count = (1, 1, 1, 1, 4)[i-1]
        pieces += [frame('status', x, 0) for x in f['phases'][cursor:cursor+count*2]]
        cursor += count*2
        fields['stream'] = '.'
        pieces.append(frame('status', fields, 0))
    pieces += [frame('status', x, 0) for x in f['phases'][21:]]
    pieces.append(frame('result', f['final'], -1))
    return ''.join(pieces).encode()


class EvaluatorControls(unittest.TestCase):
    def setUp(self):
        self.f = fixture()

    def check(self, raw=None, stderr=b''):
        f = self.f
        return p.evaluate(stdout(f) if raw is None else raw, stderr, f['terminal'], f['binding'],
                          f['helpers'], f['admission_bytes'])

    def test_complete_expected_duplicate_summary(self):
        raw = stdout(self.f)
        self.assertEqual(raw.count(b'OK (5 tests)'), 2)
        self.assertFalse(p.validate_stdout(io.BytesIO(raw), 0)['passed'])
        r = self.check(raw)
        self.assertTrue(r['passed'], r)
        self.assertEqual(r['junit']['ok_5_count'], 1)
        self.assertFalse(r['external_endpoint_accepted'])

    def test_late_phase_after_snapshot_and_after_instrument_terminal(self):
        raw = stdout(self.f)
        late = frame('status', dict(self.f['phases'][-1], outline_phase='outline_late_owned_cleanup_required'), 0).encode()
        marker = b'INSTRUMENTATION_RESULT: '
        pos = raw.index(marker)
        for changed in (raw[:pos]+late+raw[pos:], raw+late):
            r = self.check(changed)
            self.assertFalse(r['passed'])
            self.assertEqual(r['negative_phases'], ['outline_late_owned_cleanup_required'])

    def test_each_negative_phase_rejected(self):
        for phase in p.NEGATIVE:
            with self.subTest(phase=phase):
                self.f = fixture();self.f['phases'][5]['outline_phase'] = phase
                self.assertFalse(self.check()['passed'])

    def test_all_cleanup_fields_enforced_in_status_and_final(self):
        for target in ('phases', 'final'):
            for key, value in p.api()['normal_cleanup_required_values'].items():
                with self.subTest(target=target,key=key):
                    self.f = fixture();f=self.f['phases'][-1] if target=='phases' else self.f['final']
                    f[key] = 'false' if value is True else 'true' if value is False else str(value+1)
                    self.assertFalse(self.check()['passed'])

    def test_cleanup_failure_even_after_good_snapshot(self):
        self.f['final']['outline_cleanup_failure'] = 'IOException'
        self.assertFalse(self.check()['passed'])

    def test_snapshot_timestamp_missing_changed_or_outside_phase_interval(self):
        for stamp in ('', '2199', '2301', '-1', '2250.0'):
            self.f=fixture()
            for f in (self.f['phases'][-1],self.f['final']):f['outline_cleanup_snapshot_elapsed_ns']=stamp
            self.assertFalse(self.check()['passed'])
        self.f=fixture();self.f['final']['outline_cleanup_snapshot_elapsed_ns']='2251'
        self.assertFalse(self.check()['passed'])

    def test_partial_no_terminal_duplicate_terminal_trailing_data_hold(self):
        raw=stdout(self.f)
        for changed in (raw[:-1], raw.rsplit(b'INSTRUMENTATION_CODE:',1)[0], raw+b'INSTRUMENTATION_CODE: -1\n', raw+b'unexpected\n'):
            self.assertFalse(self.check(changed)['passed'])

    def test_known_exit_and_full_stdout_stderr_eof_required(self):
        for field,value in [('exit_code',None),('exit_code',1),('signal',9),('stdout_closed',False),
                            ('stderr_closed',False),('stdout_lost_bytes',1),('stderr_lost_bytes',1)]:
            self.f=fixture();self.f['terminal'][field]=value
            self.assertFalse(self.check()['passed'])
        self.f=fixture();self.assertFalse(self.check(stderr=b'error')['passed'])

    def test_helper_unknown_or_wrong_identity_holds(self):
        for mode in ('probe','launch','admit'):
            self.f=fixture();self.f['helpers'][mode]['exit_code']=None
            self.assertFalse(self.check()['passed'])
            self.f=fixture();self.f['helpers'][mode]['helper_sha256']='f'*64
            self.assertFalse(self.check()['passed'])

    def test_admission_actual_bytes_and_inode_join(self):
        self.f['admission_bytes'] += b'\n'
        self.assertFalse(self.check()['passed'])
        self.f=fixture();r=json.loads(self.f['helpers']['admit']['stdout']);r['file_ino']=4
        self.f['helpers']['admit']['stdout']=json.dumps(r)
        self.assertFalse(self.check()['passed'])

    def test_phase_sequence_clock_identity_and_unknown_phase_hold(self):
        for key,value in [('outline_sequence','1'),('outline_elapsed_ns','99'),('outline_uid','10744'),
                           ('outline_test_revision','407908b086c27481bb450b0013787035001e5367'),('outline_phase','unknown')]:
            self.f=fixture();self.f['phases'][8][key]=value
            self.assertFalse(self.check()['passed'])

    def test_fixture_overlap_extra_and_missing_pairs_hold(self):
        for key,value in [('outline_fixtures_started','9'),('outline_fixtures_closed','0'),('outline_fixture_active','true')]:
            self.f=fixture();self.f['phases'][8][key]=value
            self.assertFalse(self.check()['passed'])
        self.f=fixture();self.f['phases'].pop(7)
        self.assertFalse(self.check()['passed'])

    def test_duplicate_keys_and_mixed_junit_status_hold(self):
        raw=stdout(self.f);raw=raw.replace(b'INSTRUMENTATION_STATUS: outline_uid=10743\n',
            b'INSTRUMENTATION_STATUS: outline_uid=10743\nINSTRUMENTATION_STATUS: outline_uid=10743\n',1)
        self.assertFalse(self.check(raw)['passed'])
        self.f['phases'][0]['test']=p.api()['methods'][0]
        self.assertFalse(self.check()['passed'])

    def test_final_outline_fields_never_discard_summary(self):
        self.f['final']['stream']='\nOK (4 tests)\n'
        self.assertFalse(self.check()['passed'])

    def test_missing_duplicate_or_skipped_junit_method_hold(self):
        raw=stdout(self.f)
        for changed in (raw.replace(p.api()['methods'][-1].encode(),p.api()['methods'][0].encode()),
                        raw.replace(b'numtests=5',b'numtests=4'),
                        raw.replace(b'INSTRUMENTATION_STATUS_CODE: 1\n',b'INSTRUMENTATION_STATUS_CODE: -3\n',1)):
            self.assertFalse(self.check(changed)['passed'])

    def test_invalid_utf8_and_unframed_text_hold(self):
        self.assertFalse(self.check(stdout(self.f)+b'\xff\n')['passed'])
        self.assertFalse(self.check(b'OK (5 tests)\n'+stdout(self.f))['passed'])

    def test_exact_11_string_arguments_and_12_admit_tokens(self):
        b=self.f['binding'];a=p.arguments(b)
        self.assertEqual(len(a),11);self.assertTrue(all(type(v)is str for v in a.values()))
        self.assertEqual(p.instrumentation_argv(b)[-1],p.PACKAGE+'/'+p.RUNNER)
        inode=dict(uid=10743,parent_dev=1,parent_ino=2,file_dev=1,file_ino=3)
        argv=p.admit_argv(b,'proceed',42,b['fit_evidence_sha256'],inode,launch_state='known_owned')
        self.assertEqual(len(argv),12);self.assertEqual(argv[0],'admit');self.assertEqual(argv[8:],['1','2','1','3'])
        self.assertEqual(self.f['admission_bytes'].count(b'\n'),7)

    def test_abort_minus_one_only_proven_never_dispatched(self):
        b=self.f['binding']
        self.assertIn(b'\n-1\n',p.admission_record(b,'abort',-1,b['fit_evidence_sha256'],launch_state='not_dispatched'))
        for state in ('unknown','dispatched','pending','known_owned'):
            with self.assertRaises(p.Hold):p.admission_record(b,'abort',-1,b['fit_evidence_sha256'],launch_state=state)
        with self.assertRaises(p.Hold):p.admission_record(b,'proceed',42,b['fit_evidence_sha256'],launch_state='not_dispatched')

    def test_pending_artifact_and_stale_source_hold(self):
        for key,value in [('fixture_sha256',None),('test_revision','407908b086c27481bb450b0013787035001e5367')]:
            self.f=fixture();self.f['binding'][key]=value
            self.assertFalse(self.check()['passed'])

    def test_endpoint_boolean_no_longer_accepted(self):
        checks={k:True for k in ('size_samples_equal','density_samples_equal','font_scale_samples_equal',
            'focus_samples_equal','boot_samples_equal','fixture_activities_absent','fixture_windows_absent',
            'fixture_instrumentation_absent','qa_and_production_preserved','observed_after_instrumentation_eof')}
        r=self.check();self.assertTrue(endpoints.complete(r,checks))
        self.assertFalse(endpoints.complete(True,checks))
        for key in checks:
            copychecks=dict(checks);copychecks[key]=False
            self.assertFalse(endpoints.complete(r,copychecks))
        self.assertFalse(endpoints.complete(r,{k:1 for k in checks}))

    def test_phase_structure_without_junit_interleaving_holds(self):
        parsed=p.frames(stdout(self.f))
        phases=[f['raw'] for f in parsed if f['kind']=='status' and 'outline_phase' in f['fields']]
        junit=[f['raw'] for f in parsed if f['kind']=='status' and 'test' in f['fields']]
        # Both local subsequences still have exact counts and order; their cross-order is invalid.
        self.assertFalse(self.check((''.join(phases+junit)+parsed[-1]['raw']).encode())['passed'])

    def test_first_junit_cannot_precede_artifact_phase(self):
        parsed=p.frames(stdout(self.f))
        phases=[f['raw'] for f in parsed if f['kind']=='status' and 'outline_phase' in f['fields']]
        junit=[f['raw'] for f in parsed if f['kind']=='status' and 'test' in f['fields']]
        self.assertFalse(self.check((''.join(junit+phases)+parsed[-1]['raw']).encode())['passed'])

    def test_unknown_signal_or_boolean_loss_is_not_terminal_evidence(self):
        del self.f['terminal']['signal']
        self.assertFalse(self.check()['passed'])
        self.f=fixture();self.f['terminal']['stdout_lost_bytes']=False
        self.assertFalse(self.check()['passed'])

    def test_malformed_endpoint_junit_report_holds(self):
        r=self.check();r['junit']=[True]
        self.assertFalse(endpoints.complete(r,{}))

    def test_cleanup_summary_must_equal_final_summary_before_projection(self):
        self.f['phases'][-1]['stream']='\n\nTime: 1.0\n\nOK (4 tests)\n\n'
        self.assertFalse(self.check()['passed'])

    def test_fixture_cannot_cross_junit_method_boundary(self):
        raw=stdout(self.f)
        close=frame('status',self.f['phases'][6],0).encode()
        raw=raw.replace(close,b'',1)
        fs=p.frames(raw);parts=[];started=0
        for f in fs:
            parts.append(f['raw'])
            if f['kind']=='status' and f['code']=='1' and 'test' in f['fields']:
                started+=1
                if started==2:parts.append(close.decode())
        self.assertFalse(self.check(''.join(parts).encode())['passed'])

    def test_global_eight_is_not_per_method_coverage(self):
        # Relocate a complete second-method pair into method one. Global pairs/order remain valid.
        raw=stdout(self.f)
        pair=(frame('status',self.f['phases'][7],0)+frame('status',self.f['phases'][8],0)).encode()
        raw=raw.replace(pair,b'',1)
        fs=p.frames(raw);parts=[];moved=False
        for f in fs:
            if f['kind']=='status' and f['code']=='0' and 'test' in f['fields'] and not moved:
                parts.append(pair.decode());moved=True
            parts.append(f['raw'])
        self.assertFalse(self.check(''.join(parts).encode())['passed'])


if __name__ == '__main__':
    with patch.object(socket,'socket',side_effect=AssertionError('network forbidden')), \
         patch.object(subprocess,'Popen',side_effect=AssertionError('subprocess forbidden')):
        unittest.main(verbosity=2)
