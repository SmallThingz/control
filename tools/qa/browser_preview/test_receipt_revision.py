"""RP-01/RP-02 source-derived malformed transcript controls; no transport/device."""
import copy
import unittest
from test_receipt_gate import ReceiptControls

class RevisionControls(unittest.TestCase):
    def fixture(self):return ReceiptControls().fixture()
    def check(self,p):return ReceiptControls().run_case(p)
    def reject(self,p):
        for i,r in enumerate(p[0]):r['qa_sequence']=i+1
        with self.assertRaises(ValueError):self.check(p)
    def test_actual_progression_positive(self):self.assertTrue(self.check(self.fixture())['structural_case_complete'])
    def test_case_first(self):
        p=self.fixture();p[0].insert(0,p[0].pop());self.reject(p)
    def test_case_before_exports(self):
        p=self.fixture();p[0].insert(9,p[0].pop());self.reject(p)
    def test_case_with_active_stream(self):
        p=self.fixture();p[0].insert(11,p[0].pop());self.reject(p)
    def test_page_ready_before_page_copy(self):
        p=self.fixture();p[0][5],p[0][6]=p[0][6],p[0][5];self.reject(p)
    def test_overview_before_bitmap(self):
        p=self.fixture();p[0][7],p[0][8]=p[0][8],p[0][7];self.reject(p)
    def test_export_before_overview_copy(self):
        p=self.fixture();r=p[0].pop(8);p[0].insert(12,r);self.reject(p)
    def test_creation_missing(self):
        p=self.fixture();del p[0][1:5];self.reject(p)
    def test_creation_post_before_pre(self):
        p=self.fixture();p[0][2],p[0][3]=p[0][3],p[0][2];self.reject(p)
    def test_creation_repeated_after_case(self):
        p=self.fixture();p[0].append(copy.deepcopy(p[0][0]));self.reject(p)
    def test_window_wrong_task(self):
        p=self.fixture();p[0][3]['physical_owned_task_id']=74;self.reject(p)
    def test_empty_rect(self):
        p=self.fixture();p[0][5]['browser_preview_window_rect']='';self.reject(p)
    def test_bad_rect_shapes(self):
        for v in ('0 0 0 10','-1 0 9 10','0 0 1001 10','0 0 10 783','0 0 10.0 10','0 0 10 10 extra','0  0 10 10'):
            with self.subTest(rect=v):
                p=self.fixture();p[0][5]['browser_preview_window_rect']=v;self.reject(p)
    def test_page_rect_renderer_mismatch(self):
        p=self.fixture();p[0][5]['browser_preview_window_rect']='0 0 11 10';self.reject(p)
    def test_end_bool_chunk(self):
        p=self.fixture();p[0][11]['browser_image_chunks']=True;self.reject(p)
    def test_end_float_bytes(self):
        p=self.fixture();p[0][11]['browser_image_bytes']=float(p[0][11]['browser_image_bytes']);self.reject(p)
    def test_negative_task(self):
        p=self.fixture();p[1]['browser_task_id']=-1
        for r in p[0]:
            for k in ('browser_preview_task','physical_owned_task_id','physical_observed_task_id'):
                if k in r:r[k]=-1
        self.reject(p)
    def test_late_negative_still_rejects_without_envelope(self):
        p=self.fixture();p[0].append({'qa_phase':'late_owned_cleanup_required'});self.reject(p)

if __name__=='__main__':unittest.main(verbosity=2)
