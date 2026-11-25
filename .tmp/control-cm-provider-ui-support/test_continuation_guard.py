"""Focused synthetic continuation controls. No Android/device/runtime claims."""
from pathlib import Path
import copy
import json
import types
import unittest

HERE = Path(__file__).parent
g = types.ModuleType('continuation_guard')
exec(compile((HERE/'continuation_guard.py').read_bytes(), 'continuation_guard.py', 'exec'), g.__dict__)
CORE = (HERE.parent/'control-cm-provider-e4/wide-helper-01/launch_owned_cm_wide.py').read_bytes()


class Continuation(unittest.TestCase):
    def setUp(self):
        self.component = g.COMPONENT
        self.ar = 'ActivityRecord{85140973 u0 '+self.component+' t8851}'
        self.raw = dict(
            activities='ACTIVITY MANAGER ACTIVITIES\nDisplay #0\n'
            '  * Task{2210470 #8851 A=10716:'+g.QA+' U=0 visible=true visibleRequested=true mode=freeform}\n'
            '    * Hist #0: '+self.ar+'\n'
            '      mOverrideConfig={mBounds=Rect(273, 0 - 1493, 1829) mWindowingMode=freeform}\n'
            '      rootOfTask=true\n'
            '      launchedFromUid=0 launchedFromPackage=com.android.shell launchedFromFeature=null userId=0\n'
            '      state=RESUMED mVisibleRequested=true flg=0x18000000\n'
            'ActivityTaskSupervisor state:\n  SleepTokens=[]\n',
            displays='  Display: mDisplayId=0 (organized)\n'
            '    mCurrentFocus=Window{977d42c u0 '+self.component+'}\n'
            '    mFocusedApp='+self.ar+'\n    mDisplayRotation=ROTATION_90\n',
            input='  0: name=977d42c '+self.component+', id=134462, displayId=0, '
            'inputConfig=TRUSTED_OVERLAY, miuiFlags=0, alpha=1.000000, frame=[742,151][1199,456], '
            'ownerPid=17791, ownerUid=10716, applicationInfo.name='+self.ar+'\n',
            ime='mInputShown=false\n')
        self.snapshot=dict(boot_id='test-boot',qa=dict(uid=10716,apk_sha256='9'*64,
            processes=[dict(pid=17791,exited_during_sample=False)]))
        nonce='a'*32;bounds=[0,0,1952,1220]
        self.launch=dict(argv=['/system/bin/app_process','/system/bin','ControlFloatingLaunch','launch',nonce,*map(str,bounds)],
            exit_code=0,stderr='',stdout=json.dumps(dict(mode='launch',uid=0,nonce=nonce,
            bounds=' '.join(map(str,bounds)),display=0,windowing_mode=5,start_result=0)))
        self.dispatch=dict(tasks={'8831':{},'8843':{}},activities={'old-hidden':{},'other-user':{}})
        self.binding=dict(schema=g.SCHEMA,core_sha256=g.CORE_SHA,boot_id='test-boot',
            qa_sha256='9'*64,qa_uid=10716,task=8851,task_token='2210470',activity='85140973',
            launch_terminal_sha256=g.digest(self.launch),dispatch_sha256=g.digest(self.dispatch))

    def observe(self):
        return g.observe(CORE,self.raw,self.snapshot,self.binding,self.launch,self.dispatch)

    def test_new_baseline_without_old8831_or_foreign_equality(self):
        p=self.observe()
        self.assertEqual(p['task'],8851)
        self.assertFalse(p['original_preservation_reclassified'])
        self.assertFalse(p['input_point_authorized'])
        self.assertEqual(p['logical_bounds'],[273,0,1493,1829])

    def test_original_guard_still_fails_same_missing8831_fixture(self):
        c=types.ModuleType('original_core');exec(compile(CORE,'original91ad','exec'),c.__dict__)
        with self.assertRaisesRegex(c.Hold,'protected_task_missing'):c.task_inventory(self.raw['activities'])

    def test_input_sink_suffix_not_main_window(self):
        self.raw['input'] += self.raw['input'].replace('0: name=977d42c '+self.component+', id=',
            '1: name=sink '+self.component+' ActivityRecordInputSink, id=')
        self.assertEqual(self.observe()['input']['pid'],17791)

    def test_duplicate_exact_main_row_holds(self):
        self.raw['input']+=self.raw['input']
        with self.assertRaisesRegex(ValueError,'owned_main_window_ambiguous'):self.observe()

    def test_mini_not_focusable_holds(self):
        self.raw['input']=self.raw['input'].replace('inputConfig=TRUSTED_OVERLAY','inputConfig=NOT_FOCUSABLE|TRUSTED_OVERLAY')
        with self.assertRaisesRegex(Exception,'input_conflict'):self.observe()

    def test_user_hidden_holds(self):
        self.raw['activities']=self.raw['activities'].replace('visible=true','visible=false')
        with self.assertRaisesRegex(ValueError,'owned_task_not_visible'):self.observe()

    def test_other_current_focus_holds(self):
        self.raw['displays']=self.raw['displays'].replace(self.component,'other.app/other.app.Home').replace('85140973','abcdef')
        with self.assertRaisesRegex(ValueError,'owned_window_not_focused'):self.observe()

    def test_apk_uid_boot_and_pid_drift_each_hold(self):
        original=copy.deepcopy(self.snapshot)
        for path,value in [('apk','8'*64),('uid',999),('boot','different'),('pid',17792)]:
            with self.subTest(path=path):
                self.snapshot=copy.deepcopy(original)
                if path=='apk':self.snapshot['qa']['apk_sha256']=value
                if path=='uid':self.snapshot['qa']['uid']=value
                if path=='boot':self.snapshot['boot_id']=value
                if path=='pid':self.snapshot['qa']['processes'][0]['pid']=value
                with self.assertRaises(ValueError):self.observe()

    def test_task_token_root_caller_and_preexisting_owner_hold(self):
        self.binding['task_token']='different'
        with self.assertRaisesRegex(ValueError,'owned_task_identity'):self.observe()
        self.binding['task_token']='2210470'
        self.raw['activities']=self.raw['activities'].replace('launchedFromUid=0','launchedFromUid=2000')
        with self.assertRaisesRegex(ValueError,'owned_root_not_current'):self.observe()
        self.dispatch['tasks']['8851']={};self.binding['dispatch_sha256']=g.digest(self.dispatch)
        with self.assertRaisesRegex(ValueError,'not_original_new_owner'):self.observe()

    def test_launch_receipt_and_argv_change_hold(self):
        self.launch['exit_code']=1
        with self.assertRaisesRegex(ValueError,'launch_provenance_changed'):self.observe()
        self.binding['launch_terminal_sha256']=g.digest(self.launch)
        with self.assertRaisesRegex(Exception,'helper_exit_or_stderr'):self.observe()
        self.launch['exit_code']=0;self.launch['argv'][3]='probe';self.binding['launch_terminal_sha256']=g.digest(self.launch)
        with self.assertRaisesRegex(ValueError,'launch_argv_changed'):self.observe()

    def test_future_task_and_current_rotation_are_explicit_not_old_focus_pins(self):
        for key in ('activities','displays','input'):
            self.raw[key]=self.raw[key].replace('8851','9001').replace('85140973','abcdef01').replace('2210470','aaaa1111')
        self.raw['displays']=self.raw['displays'].replace('ROTATION_90','ROTATION_0')
        self.binding.update(task=9001,activity='abcdef01',task_token='aaaa1111')
        self.assertEqual(self.observe()['focus']['rotation'],0)

    def test_ime_and_translucent_window_hold(self):
        self.raw['ime']='mInputShown=true'
        with self.assertRaisesRegex(ValueError,'ime_input_conflict'):self.observe()
        self.raw['ime']='mInputShown=false';self.raw['input']=self.raw['input'].replace('alpha=1.000000','alpha=0.5')
        with self.assertRaisesRegex(ValueError,'owned_window_alpha'):self.observe()

    def test_actual_point_review_required_and_bound_to_same_snapshot(self):
        self.raw['displays']=self.raw['displays'].replace('ROTATION_90','ROTATION_0')
        self.raw['input']='  Display: 0\n    logicalSize=1220x2712\n        transform (IDENTITY)\n            1.0000  0.0000  0.0000\n            0.0000  1.0000  0.0000\n            0.0000  0.0000  1.0000\n    Windows:\n'+self.raw['input']
        p=self.observe();review=dict(input_sha256=p['input_sha256'],window='977d42c',point=[800,200],unobscured=True,visual_evidence_sha256='c'*64)
        self.assertEqual(g.input_point(p,800,200,review)['argv'][-2:],['800','200'])
        for change in ({'unobscured':False},{'input_sha256':'d'*64},{'point':[801,200]},{'window':'other'}):
            with self.assertRaisesRegex(ValueError,'obscuration'):g.input_point(p,800,200,dict(review,**change))
        with self.assertRaisesRegex(ValueError,'outside'):g.input_point(p,1199,200,review)
        for transform in (None,[1.,0.,20.,0.,1.,0.,0.,0.,1.],[.5,0.,0.,0.,.5,0.,0.,0.,1.]):
            with self.assertRaisesRegex(ValueError,'coordinate_transform'):g.input_point(dict(p,display0_transform=transform),800,200,review)

    def test_nonzero_rotation_does_not_emit_unmapped_natural_point(self):
        p=self.observe();review=dict(input_sha256=p['input_sha256'],window='977d42c',point=[800,200],unobscured=True,visual_evidence_sha256='c'*64)
        with self.assertRaisesRegex(ValueError,'coordinate_transform'):g.input_point(p,800,200,review)
        for rotation in (1,2,3):
            q=copy.deepcopy(p);q['focus']['rotation']=rotation;q['display0_transform']=[1.,0.,0.,0.,1.,0.,0.,0.,1.]
            with self.assertRaisesRegex(ValueError,'coordinate_transform'):g.input_point(q,800,200,review)

    def test_display0_cannot_consume_following_display_matrix(self):
        identity='        transform (IDENTITY)\n            1.0000  0.0000  0.0000\n            0.0000  1.0000  0.0000\n            0.0000  0.0000  1.0000\n    Windows:\n'
        self.assertIsNone(g.display0_transform('  Display: 0\n    logicalSize=1220x2712\n  Display: 1\n'+identity))
        self.assertIsNone(g.display0_transform('  Display: 0\n'+identity+'  Display: 0\n'+identity))
        self.assertIsNone(g.display0_transform('  Display: 0\n'+identity.replace('    Windows:\n','')))
        self.assertEqual(g.display0_transform('  Display: 0\n'+identity+'  Display: 1\n'+identity),[1.,0.,0.,0.,1.,0.,0.,0.,1.])

    def test_core_drift_and_protected_task_reuse_hold(self):
        with self.assertRaisesRegex(ValueError,'core_hash'):g.observe(CORE+b'\n',self.raw,self.snapshot,self.binding,self.launch,self.dispatch)
        self.binding['task']=8831
        with self.assertRaisesRegex(ValueError,'protected_task'):self.observe()


if __name__ == '__main__':
    unittest.main(verbosity=2)
