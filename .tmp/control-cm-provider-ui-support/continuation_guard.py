"""Pure current-task continuation checks; no device, launch, resize or close I/O.

The caller supplies a newly authorized binding, fresh raw metadata/snapshot and
the original launch receipts. Prior failed preservation is never reclassified.
An input point additionally needs the operator's actual obscuration review of
that same input snapshot. This module does not fabricate a visual observation.
"""
import hashlib
import json
import re
import types

CORE_SHA = '91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10'
QA = 'app.smallthingz.control.uiqa.cloud'
COMPONENT = QA + '/dev.aicore.app.phone.PhoneActivity'
SCHEMA = 'control-cm-current-owned-continuation-v1'


def need(ok, code):
    if not ok:
        raise ValueError(code)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def core_from_bytes(data):
    need(hashlib.sha256(data).hexdigest() == CORE_SHA, 'core_hash')
    old = "need(tasks and activities and PROTECTED_TASK in tasks, 'protected_task_missing')"
    text = data.decode()
    need(text.count(old) == 1, 'inventory_derivation')
    text = text.replace(old, "need(tasks and activities, 'continuation_inventory_empty')")
    module = types.ModuleType('cm_current_owned_continuation')
    module.__file__ = '<pinned91ad-current-inventory>'
    exec(compile(text, module.__file__, 'exec'), module.__dict__)
    return module


def display0_transform(raw_input):
    """Recognize only the retained Display0 header shape; unknown stays None."""
    displays = list(re.finditer(r'^[ \t]*Display: (\d+)[ \t]*$', raw_input, re.M))
    selected = [i for i, header in enumerate(displays) if header[1] == '0']
    if len(selected) != 1:
        return None
    index = selected[0]
    end = displays[index + 1].start() if index + 1 < len(displays) else len(raw_input)
    block = raw_input[displays[index].end():end]
    windows = list(re.finditer(r'^    Windows:[ \t]*$', block, re.M))
    if len(windows) != 1:
        return None
    header = block[:windows[0].start()]
    # AOSP Transform::dump returns before matrix rows for IDENTITY.
    # Admit only the exact observed short ROT_0 header within this complete block.
    if re.fullmatch(r'\n    logicalSize=[1-9]\d*x[1-9]\d*\n'
                    r'        transform \(ROT_0\) \(IDENTITY\)\n', header):
        return [1., 0., 0., 0., 1., 0., 0., 0., 1.]
    number = r'[-+]?(?:\d+(?:\.\d*)?|\.\d+)'
    row = r'[ \t]+(' + number + r')[ \t]+(' + number + r')[ \t]+(' + number + r')[ \t]*\n'
    matrices = re.findall(r'^        transform[^\n]*\n' + row * 3, header, re.M)
    if len(matrices) != 1:
        return None
    return list(map(float, matrices[0]))


def observe(core_bytes, raw, snapshot, binding, launch_terminal, dispatch_admission):
    """Use fresh activities/displays/input/ime plus rt.snapshot(), never cached focus.

    binding contains schema, core_sha256, boot_id, qa_sha256, qa_uid,
    task, task_token, activity, launch_terminal_sha256 and dispatch_sha256.
    The last two are digest(parsed JSON) associations, not raw-file hashes.
    No absent old-task or unrelated user-task equality is imposed.
    """
    c = core_from_bytes(core_bytes)
    need(binding.get('schema') == SCHEMA and binding.get('core_sha256') == CORE_SHA, 'binding_schema')
    task = str(binding['task'])
    need(task.isdigit() and task != '8831', 'unowned_or_protected_task')
    need(re.fullmatch(r'[0-9a-f]{64}', binding['qa_sha256']) is not None, 'apk_binding')
    need(binding['qa_uid'] == 10716, 'cm_qa_uid')
    need(snapshot['boot_id'] == binding['boot_id'], 'boot_changed')
    need(snapshot['qa']['uid'] == binding['qa_uid'] and
         snapshot['qa']['apk_sha256'] == binding['qa_sha256'], 'qa_identity_changed')
    need(digest(launch_terminal) == binding['launch_terminal_sha256'] and
         digest(dispatch_admission) == binding['dispatch_sha256'], 'launch_provenance_changed')
    receipt = json.loads(launch_terminal['stdout'])
    bounds = list(map(int, receipt['bounds'].split()))
    need(len(bounds) == 4 and re.fullmatch(r'[0-9a-f]{32}', receipt['nonce']), 'launch_receipt_shape')
    c.helper_result(launch_terminal, 'launch', receipt['nonce'], bounds)
    need(launch_terminal['argv'] == ['/system/bin/app_process', '/system/bin', 'ControlFloatingLaunch',
         'launch', receipt['nonce'], *map(str, bounds)], 'launch_argv_changed')
    now = c.task_inventory(raw['activities'])
    need(task in now['tasks'] and binding['activity'] in now['activities'], 'owned_task_absent')
    need(task not in dispatch_admission['tasks'] and
         binding['activity'] not in dispatch_admission['activities'], 'not_original_new_owner')
    a = now['activities'][binding['activity']]
    head = now['tasks'][task]
    need(head['token'] == binding['task_token'] and head['user'] == 0 and head['display'] == 0 and
         head['mode'] == 'freeform' and head['affinity'] == ['10716:' + QA], 'owned_task_identity')
    need(head['visible'] and head['requested'], 'owned_task_not_visible')
    need(a['token'] == binding['activity'] and a['task'] == task and a['component'] == COMPONENT and
         a['user'] == 0 and a['index'] == 0 and a['root'] and a['root_caller'] and a['flags'] and
         a['freeform'] and a['requested'] and a['resumed'], 'owned_root_not_current')
    current_focus = c.focus(raw['displays'])
    need(all(current_focus[k] == a[k] for k in ('token', 'user', 'component', 'task')), 'owned_window_not_focused')
    # Match the COMPLETE main-window name. ActivityRecordInputSink is not it.
    wanted = current_focus['window'] + ' ' + COMPONENT
    rows = re.findall(r'^\s*\d+: name=([^\n]*)$', raw['input'], re.M)
    matches = [r for r in rows if r.split(', id=', 1)[0] == wanted]
    need(len(matches) == 1, 'owned_main_window_ambiguous')
    inp = c.input_owner(raw['input'], current_focus)
    need(inp['uid'] == binding['qa_uid'] and inp['pid'] > 0 and any(
         p['pid'] == inp['pid'] and not p.get('exited_during_sample')
         for p in snapshot['qa']['processes']), 'owned_input_process_changed')
    need(re.findall(r'\bmInputShown=(true|false)\b', c.checked_text(raw['ime'])) == ['false'], 'ime_input_conflict')
    need(float(c.unique(r'\balpha=([^,]+),', matches[0], 'owned_alpha')) == 1.0, 'owned_window_alpha')
    return dict(schema=SCHEMA, binding_sha256=digest(binding), task=int(task), task_token=head['token'],
        activity=a['token'], component=COMPONENT, uid=inp['uid'], focus=current_focus, input=inp,
        logical_bounds=a['bounds'], input_sha256=hashlib.sha256(raw['input'].encode()).hexdigest(),
        display0_transform=display0_transform(raw['input']),
        snapshot_sha256=digest(snapshot), original_preservation_reclassified=False,
        input_point_authorized=False, visual_fit_accepted=False)


def input_point(current, x, y, obscuration_review):
    """Review must be an actual operator observation, not a default true field.

    The caller freshly reruns observe immediately before dispatch. This function
    returns one ordinary input plan; it never sends input or changes focus.
    """
    need(current.get('schema') == SCHEMA and type(x) is int and type(y) is int, 'input_point_shape')
    # InputDispatcher frames may be natural-space while input tap is display-space.
    # Do not emit unmapped points. Rotated/translated/scaled/unknown paths stay held.
    need(current['focus']['rotation'] == 0 and
         current.get('display0_transform') == [1., 0., 0., 0., 1., 0., 0., 0., 1.],
         'coordinate_transform_unqualified')
    left, top, right, bottom = current['input']['frame']
    need(left <= x < right and top <= y < bottom, 'point_outside_owned_frame')
    need(obscuration_review.get('input_sha256') == current['input_sha256'] and
         obscuration_review.get('window') == current['focus']['window'] and
         obscuration_review.get('point') == [x, y] and
         obscuration_review.get('unobscured') is True and
         re.fullmatch(r'[0-9a-f]{64}', obscuration_review.get('visual_evidence_sha256', '')),
         'current_point_obscuration_unreviewed')
    return dict(argv=['/system/bin/input', '-d', '0', 'tap', str(x), str(y)], executed=False,
        current_sha256=digest(current), obscuration_review_sha256=digest(obscuration_review))
