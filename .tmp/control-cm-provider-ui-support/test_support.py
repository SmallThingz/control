"""Bounded offline synthetic controls; no Android/parser/device claims."""
from pathlib import Path
import copy
import socket
import types
import unittest
import xml.etree.ElementTree as ET

HERE = Path(__file__).parent


def load(name):
    p = HERE / (name + '.py')
    m = types.ModuleType(name)
    exec(compile(p.read_bytes(), str(p), 'exec'), m.__dict__)
    return m


g = load('semantic_guard')
commands = load('phase_commands')


def node(label='', clickable='false', bounds='[0,0][1000,2000]', **attrs):
    return ET.Element('node', dict(package=g.QA, text=label, **{'content-desc': '',
        'class': 'android.view.View', 'bounds': bounds, 'clickable': clickable,
        'enabled': 'true', 'password': 'false'}, **attrs))


class Guards(unittest.TestCase):
    def setUp(self):
        self.binding = dict(schema='control-cm-owned-ui-binding-v1',
            core_sha256='391daf7b958db9395e1244c1dab8cd0b0de19207e70e3c63617280140ed4f7c2',
            qa_task=9000, qa_activity='ab1', protected_8831={'unchanged': True},
            focus=dict(window='bc2', token='ab1', task='9000', user=0, component=g.QA_COMPONENT, rotation=0),
            input=dict(uid=10716, pid=12345, frame=[50,400,900,1700]))
        self.p = dict(focus=self.binding['focus'], input=self.binding['input'],
            conflicts=dict(qa_instrumentation=False, foreground_or_qa_recording=False, ime_input_shown=False),
            tasks={'9000':dict(display=0,user=0,mode='freeform',visible=True,requested=True)},
            activities={'ab1':dict(task='9000',component=g.QA_COMPONENT,root=True,root_caller=True)})
        self.xml = ET.Element('hierarchy', {'rotation':'0'})
        self.root = node();self.xml.append(self.root)
        self.target = node('Settings','true','[100,500][300,600]');self.root.append(self.target)

    def plan(self, label='Settings', **kw):
        return g.plan_tap(ET.tostring(self.xml),self.binding,self.p,copy.deepcopy(self.p),label,**kw)

    def held(self, code, callback):
        with self.assertRaisesRegex(ValueError, code):callback()

    def test_observed_frame_coordinates(self):
        self.assertEqual(self.plan()['argv'], ['/system/bin/input','-d','0','tap','200','550'])

    def test_duplicate_label(self):
        self.root.append(copy.deepcopy(self.target));self.held('ambiguous',self.plan)

    def test_disabled_target(self):
        self.target.set('enabled','false');self.held('disabled',self.plan)

    def test_disabled_ancestor(self):
        self.root.set('enabled','false');self.held('disabled',self.plan)

    def test_password_node(self):
        self.target.set('password','true');self.held('private',self.plan)

    def test_no_invented_transform(self):
        self.target.set('bounds','[100,100][300,200]');self.held('input_frame',self.plan)

    def test_wrong_package(self):
        self.root.set('package','dev.codextracked.mobile');self.held('root_package',self.plan)

    def test_changed_rotation(self):
        self.xml.set('rotation','1');self.held('rotation',self.plan)

    def test_changed_focus(self):
        after=copy.deepcopy(self.p);after['focus']['window']='new'
        self.held('context_changed',lambda:g.plan_tap(ET.tostring(self.xml),self.binding,self.p,after,'Settings'))

    def test_parent_requires_explicit_choice(self):
        self.target.set('clickable','false');parent=node('', 'true','[90,490][310,610]')
        self.root.remove(self.target);parent.append(self.target);self.root.append(parent)
        self.held('not_clickable',self.plan)
        self.assertEqual(self.plan(allow_parent=True)['bounds'],[90,490,310,610])

    def test_parent_with_second_control(self):
        self.target.set('clickable','false');parent=node('', 'true','[90,490][500,650]')
        self.root.remove(self.target);parent.append(self.target);parent.append(node('Other','true','[320,500][490,600]'));self.root.append(parent)
        self.held('descendant_ambiguity',lambda:self.plan(allow_parent=True))

    def clipped_parent(self, bottom):
        self.root.remove(self.target)
        self.target.set('clickable', 'false')
        self.target.set('bounds', '[100,500][200,540]')
        clip = node('', 'false', '[100,500][400,' + str(bottom) + ']')
        parent = node('', 'true', '[100,500][400,700]')
        parent.append(self.target);clip.append(parent);self.root.append(clip)

    def test_parent_center_outside_clipping_ancestor(self):
        self.clipped_parent(550)
        self.held('tap_outside_ancestor', lambda:self.plan(allow_parent=True))

    def test_parent_center_on_clip_edge_then_inside(self):
        self.clipped_parent(600)
        self.held('tap_outside_ancestor', lambda:self.plan(allow_parent=True))
        self.root[0].set('bounds', '[100,500][400,601]')
        self.assertEqual(self.plan(allow_parent=True)['argv'][-2:], ['250','600'])

    def test_start_requires_actual_operator_prerequisites(self):
        self.target.set('text','Start');self.held('prerequisites',lambda:self.plan('Start'))
        self.binding['start_prerequisites']=dict(normal_settings_applied=True,android_only=True,notification_normal_choice=True)
        self.assertFalse(self.plan('Start')['executed'])

    def test_control_disclosure_required(self):
        self.target.set('text','Accept');self.held('disclosure',lambda:self.plan('Accept'))

    def test_control_complete_long_disclosure(self):
        self.target.set('text','Reject')
        for s in ('Enable integration?',g.PROVIDER,g.LONG):self.root.append(node(s))
        self.assertEqual(self.plan('Reject')['label'],'Reject')

    def test_immediate_input_conflict(self):
        self.p['conflicts']['ime_input_shown']=True;self.held('capture_conflict',self.plan)

    def test_unrelated_recorder_not_new_gate(self):
        self.p['conflicts']['unrelated_active_recorders']=2;self.assertFalse(self.plan()['executed'])

    def test_invalid_and_entity_xml(self):
        for xml in (b'<hierarchy>',b'<!DOCTYPE hierarchy><hierarchy/>'):
            self.held('xml_',lambda:g.plan_tap(xml,self.binding,self.p,self.p,'Settings'))

    def test_context_blocks_protected_task_and_identity_drift(self):
        core=types.SimpleNamespace(projection=lambda raw: self.p,protected=lambda p,u:{'unchanged':True})
        ids={'qa':{'uid':10716,'sha256':g.APP}}
        self.assertIs(g.context(core,{},self.binding,ids),self.p)
        for change,code in (({'qa_task':8831},'protected'),({'protected_8831':{}},'protected')):
            binding=dict(self.binding,**change);self.held(code,lambda:g.context(core,{},binding,ids))
        self.held('qa_identity',lambda:g.context(core,{},self.binding,{'qa':{'uid':1,'sha256':g.APP}}))

    def test_exact_phase_bindings(self):
        for scenario in ('positive','control-decline','provider-decline'):
            a=commands.phase_argv(scenario,'baseline','fresh01')
            self.assertIn(g.APP,a);self.assertIn('long',a);self.assertIn(str(commands.BASE/'code/feature_flow.py'),a)
            self.assertEqual(a,commands.phase_argv(scenario,'baseline','fresh01'))

    def test_no_negative_tool_call_phase(self):
        self.held('phase',lambda:commands.phase_argv('control-decline','call-status','fresh01'))

    def test_no_journal_traversal(self):
        self.held('attempt',lambda:commands.phase_argv('positive','baseline','../old'))


if __name__ == '__main__':
    socket.socket=lambda *a,**k: (_ for _ in ()).throw(AssertionError('network_forbidden'))
    unittest.main(verbosity=2)
