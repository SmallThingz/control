"""One root-selected normal CM floating launch, with fresh placement context pins."""
import hashlib, json, re, time, types
from pathlib import Path

BASE = Path('/data/local/.tmp/control-cm-provider-e4-20261124')
CORE_SHA = '391daf7b958db9395e1244c1dab8cd0b0de19207e70e3c63617280140ed4f7c2'
ATTEMPT = 'cm-provider-e4-direct-launch-03'
BACKGROUND = 'c4caaab com.brave.browser/org.chromium.chrome.browser.ChromeTabbedActivity'
COMPONENT = 'com.brave.browser/org.chromium.chrome.browser.ChromeTabbedActivity'
RECT = [64, 735, 1284, 2687]
USABLE = [62, 165, 1158, 2651]
CM_REGION = [825, 151, 1234, 670]
BOOT = '38dbc44a-275f-4a97-8b1f-1a597938efaa'

path = BASE/'code/launch_owned_cm_391daf7b.py'
raw = path.read_bytes()
assert hashlib.sha256(raw).hexdigest() == CORE_SHA
core = types.ModuleType('root_cm_direct'); core.__file__ = str(path)
exec(compile(raw, str(path), 'exec'), core.__dict__)

def top_context(lines):
    result = []
    for line in lines:
        if not re.match(r'^\s*\d+: name=', line) or ', id=' not in line:
            continue
        if not re.search(r'\bdisplayId=0,', line) or re.search(r'\bNOT_VISIBLE\b', line):
            continue
        name = core.unique(r'^\s*\d+: name=(.*?), id=', line, 'manual_window_name')
        row = dict(name=name,
            config=core.unique(r'\binputConfig=(.*?), miuiFlags=', line, 'manual_input_config'),
            alpha=core.unique(r'\balpha=([^,]+),', line, 'manual_alpha'),
            frame=core.unique(r'\bframe=(\[-?\d+,-?\d+\]\[-?\d+,-?\d+\])', line, 'manual_frame'),
            touch_region=core.unique(r'\btouchableRegion=(.*?), ownerPid=', line, 'manual_touch_region'),
            uid=core.unique(r'\bownerUid=(\d+),', line, 'manual_uid'))
        result.append(row)
        if name == BACKGROUND:
            return result
    raise core.Hold('manual_background_missing')

reference_bytes = (BASE/'cm-manual-context-04/result.json').read_bytes()
core.need(hashlib.sha256(reference_bytes).hexdigest() == '236b8c79e0d14e936ab7f18d2d4ff4a6ddeca19f5fae3af0bafcc21ca0d90d12', 'manual_reference_hash_changed')
reference = json.loads(reference_bytes)
expected = top_context(reference['input']['selected'])
core.need(any(r['name'].startswith('9e34517 dev.codextracked.mobile/') and
              r['frame']=='[877,151][1182,639]' and
              r['touch_region']=='[825,151][1234,670]' for r in expected), 'manual_cm_reference_changed')
core.need(reference['size']['selected']==['Physical size: 1220x2712'] and
          reference['density']['selected']==['Physical density: 480','Override density: 464'] and
          reference['ime']['selected']==['mInputShown=false'], 'manual_reference_profile')

Original = core.Runtime
class Guarded(Original):
    def __init__(self, helper):
        super().__init__(helper)
        self.collections = 0
    def collect(self):
        value = super().collect()
        if self.collections < 2:
            core.need(value['focus']['component']==COMPONENT and value['focus']['window']=='c4caaab'
                      and value['focus']['token']=='185134003' and value['focus']['task']=='8333'
                      and value['focus']['rotation']==0, 'manual_focused_background_changed')
            core.need(self.command('/system/bin/wm','size').splitlines()==['Physical size: 1220x2712'] and
                      self.command('/system/bin/wm','density').splitlines()==['Physical density: 480','Override density: 464'], 'manual_display_changed')
            current = top_context(self.command('/system/bin/dumpsys','input').splitlines())
            core.need(current==expected, 'manual_front_window_context_changed')
        self.collections += 1
        return value

core.Runtime = Guarded
arguments = ['--attempt',ATTEMPT,'--self-sha256',CORE_SHA,
    '--helper','/data/local/tmp/control-qa-active-recovery-20261124/control-floating-launch-v2.jar',
    '--boot-id',BOOT,'--focus-component',COMPONENT,'--rotation','0',
    '--rect',*map(str,RECT),'--admitted-until',str(time.time()+90)]
exit_code = core.main(arguments)
out = BASE/ATTEMPT
if exit_code == 0:
    owned = json.loads((out/'owned-task.json').read_text())
    frame = owned['input']['frame']
    inside = USABLE[0] <= frame[0] < frame[2] <= USABLE[2] and USABLE[1] <= frame[1] < frame[3] <= USABLE[3]
    overlaps_cm = max(frame[0],CM_REGION[0]) < min(frame[2],CM_REGION[2]) and max(frame[1],CM_REGION[1]) < min(frame[3],CM_REGION[3])
    physical = dict(actual_input_frame=frame, usable=USABLE, preserved_cm_touch_region=CM_REGION,
                    inside_usable=inside, overlaps_existing_cm=overlaps_cm,
                    visual_fit_accepted=False, normal_ui_input_performed=False)
    core.save(out,'root-physical-placement.json',physical)
    print(json.dumps(physical),flush=True)
    core.need(inside and not overlaps_cm, 'root_actual_physical_placement_requires_reconciliation')
raise SystemExit(exit_code)
