import base64
import copy
import hashlib
import json
import unittest
from receipt_gate import verify, SELECTION, MODE, CONTRACT


class ReceiptControls(unittest.TestCase):
    def fixture(self):
        identity = dict(qa_selection=SELECTION, qa_mode=MODE, qa_contract=CONTRACT,
                        verified_app_sha256='a'*64, verified_test_sha256='b'*64,
                        operator_source_revision='c'*40, operator_library_revision='d'*40,
                        physical_floating_reference=json.dumps(dict(version='external-floating-fresh-v3',nonce='1'*32,reference_sha256='e'*64,content_width_px=1000,content_height_px=782,density_dpi=421,rotation=0,display_id=0)))
        final = dict(identity, browser_preview_nonce='1'*32, browser_task_id=73, physical_cleanup_complete=True,
            physical_launch_contract_complete=True, physical_ime_selection_unchanged=True, browser_owner_complete=True,
            browser_ready_seen=True, browser_cleanup_started=True, browser_close_returned=True,
            browser_preview_steps_complete=True, browser_owned=1, browser_created=1, browser_destroyed=1,
            browser_close_requests=1, browser_poisoned=False, browser_rejected=0, browser_unowned_debt=0,
            browser_preview_visual_qualification=False, browser_preview_keyboard_delivery=False,
            browser_preview_image_count=3, browser_preview_url='https://example.com/')
        rows=[]
        def row(phase, **kw):
            rows.append(dict(identity, qa_phase=phase, qa_sequence=len(rows)+1, browser_preview_nonce='1'*32, **kw))
        row('physical_artifacts_verified')
        row('physical_float_launch_armed')
        observed = dict(physical_owned_task_id=73, physical_observed_task_id=73,
            physical_observed_width_px=1000, physical_observed_height_px=782, physical_observed_density_dpi=421,
            physical_observed_rotation=0, physical_observed_display_id=0, physical_observed_display_valid=True,
            physical_observed_poisoned=False, physical_observed_window_flags=0,
            physical_observed_logical_bounds='40 300 1040 1082', physical_observed_multi_window=True,
            physical_observed_pip=False)
        row('physical_float_window_observed', **observed, physical_validation_stage='pre_create', physical_observed_modes_initialized=False)
        row('physical_float_window_observed', **observed, physical_validation_stage='post_create', physical_observed_modes_initialized=True)
        row('physical_float_before_visible', **observed)
        row('browser_preview_copy_requested', browser_preview_image='page.png', browser_preview_task=73, browser_preview_window_rect='0 0 10 10')
        row('browser_preview_page_ready', browser_preview_url='https://example.com/', browser_preview_secure_public_state=True,
            browser_preview_visual_callback=True, browser_preview_renderer_width=10, browser_preview_renderer_height=10)
        row('browser_preview_bitmap_observed', browser_preview_bitmap_branch=True, browser_preview_fallback=False,
            browser_preview_bitmap_width=256, browser_preview_bitmap_height=200)
        row('browser_preview_copy_requested', browser_preview_image='overview.png', browser_preview_task=73, browser_preview_window_rect='0 0 10 10')
        # Exact bytes are a synthetic transport fixture, not an assertion of screenshot decode/visual quality.
        for name in ('page.png','preview.png','overview.png'):
            data=b'\x89PNG\r\n\x1a\nsynthetic-'+name.encode(); sha=hashlib.sha256(data).hexdigest()
            row('browser_image_begin', browser_preview_image=name, browser_image_bytes=len(data), browser_image_sha256=sha,browser_image_encoding='png-base64-chunks-v1')
            row('browser_image_chunk', browser_preview_image=name,browser_image_index=0,browser_image_base64=base64.b64encode(data).decode())
            row('browser_image_end', browser_preview_image=name,browser_image_chunks=1,browser_image_bytes=len(data),browser_image_sha256=sha,browser_image_complete=True)
        row('browser_preview_case_result', browser_preview_steps_complete=True)
        return rows,final,identity
    def run_case(self, parts, **kw):
        flags=dict(terminal_success=True,stdout_eof=True,stderr_eof=True,junit_one_pass=True);flags.update(kw)
        return verify(*parts,**flags)
    def test_complete_transport_keeps_visual_false(self):
        out=self.run_case(self.fixture());self.assertEqual(set(out['images']),{'page.png','preview.png','overview.png'});self.assertFalse(out['visual_qualification'])
    def test_each_missing_terminal_eof_junit_rejects(self):
        for key in ('terminal_success','stdout_eof','stderr_eof','junit_one_pass'):
            with self.subTest(key=key),self.assertRaises(ValueError):self.run_case(self.fixture(),**{key:False})
    def test_late_negative_even_without_envelope(self):
        p=self.fixture();p[0].append({'qa_phase':'physical_browser_preview_failed'})
        with self.assertRaises(ValueError):self.run_case(p)
    def test_unknown_phase_rejects(self):
        p=self.fixture();p[0][-1]['qa_phase']='unrecognized'
        with self.assertRaises(ValueError):self.run_case(p)
    def test_debt_and_missing_debt_reject(self):
        for val in (1,None):
            p=self.fixture();p[1]['browser_unowned_debt']=val
            with self.assertRaises(ValueError):self.run_case(p)
    def test_legacy_identity_rejects(self):
        p=self.fixture();p[2]['qa_mode']='major-ui-regression'
        with self.assertRaises(ValueError):self.run_case(p)
    def test_mixed_row_identity_rejects(self):
        p=self.fixture();p[0][2]['verified_test_sha256']='e'*64
        with self.assertRaises(ValueError):self.run_case(p)
    def test_duplicate_sequence_rejects(self):
        p=self.fixture();p[0][2]['qa_sequence']=p[0][1]['qa_sequence']
        with self.assertRaises(ValueError):self.run_case(p)
    def test_wrong_nonce_rejects(self):
        p=self.fixture();p[0][5]['browser_preview_nonce']='2'*32
        with self.assertRaises(ValueError):self.run_case(p)
    def test_false_page_positive_rejects(self):
        p=self.fixture();next(r for r in p[0] if r['qa_phase']=='browser_preview_page_ready')['browser_preview_secure_public_state']=False
        with self.assertRaises(ValueError):self.run_case(p)
    def test_fallback_rejects(self):
        p=self.fixture();next(r for r in p[0] if r['qa_phase']=='browser_preview_bitmap_observed')['browser_preview_fallback']=True
        with self.assertRaises(ValueError):self.run_case(p)
    def test_missing_image_end_rejects(self):
        p=self.fixture();del p[0][-2]
        with self.assertRaises(ValueError):self.run_case(p)
    def test_corrupt_bytes_rejects(self):
        p=self.fixture();next(r for r in p[0] if r['qa_phase']=='browser_image_chunk')['browser_image_base64']=base64.b64encode(b'wrong').decode()
        with self.assertRaises(ValueError):self.run_case(p)
    def test_duplicate_chunk_rejects(self):
        p=self.fixture();p[0].insert(11,copy.deepcopy(p[0][10]))
        with self.assertRaises(ValueError):self.run_case(p)
    def test_arbitrary_file_rejects(self):
        p=self.fixture();next(r for r in p[0] if r['qa_phase']=='browser_image_begin')['browser_preview_image']='../private'
        with self.assertRaises(ValueError):self.run_case(p)
    def test_visual_claim_not_adopted(self):
        p=self.fixture();p[1]['browser_preview_visual_qualification']=True
        with self.assertRaises(ValueError):self.run_case(p)
    def test_reference_nonce_splice_rejected(self):
        p=self.fixture();ref=json.loads(p[2]['physical_floating_reference']);ref['nonce']='2'*32
        raw=json.dumps(ref);p[2]['physical_floating_reference']=raw;p[1]['physical_floating_reference']=raw
        for row in p[0]:row['physical_floating_reference']=raw
        with self.assertRaises(ValueError):self.run_case(p)
    def test_string_and_bool_counts_rejected(self):
        for val in ('1',True,2):
            p=self.fixture();p[1]['browser_close_requests']=val
            with self.assertRaises(ValueError):self.run_case(p)

if __name__=='__main__':unittest.main(verbosity=2)
