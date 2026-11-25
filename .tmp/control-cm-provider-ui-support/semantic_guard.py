"""Offline CM hierarchy-to-tap planner. No capture, input, storage or network I/O.

Use an explicitly pinned approved core and a separately admitted owned-window binding.
This never establishes a task/window identity from XML or grants UI approval.
"""
import hashlib
import json
import re
import xml.etree.ElementTree as ET

QA = 'app.smallthingz.control.uiqa.cloud'
FIXTURE = 'app.smallthingz.control.qa.mcpprovider'
APP = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
FIXTURE_APK = '8bbda04b1b4ac1e9616e6ddd11bb43eb6b4839a881abba88bc27374a69126cbc'
CERT = '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
QA_COMPONENT = QA + '/dev.aicore.app.phone.PhoneActivity'
CONSENT_COMPONENT = FIXTURE + '/' + FIXTURE + '.ConsentActivity'
PROVIDER = FIXTURE + '/' + FIXTURE + '.LongDescriptionProvider'
LONG = 'QA provider with Unicode bidi safe 多言語 😀 onetwo ' + 'é' * 227
QA_LABELS = {'Settings', 'Cloudflare', 'Apply changes', 'Android', 'Start', 'Accept', 'Reject'}
CONSENT_LABELS = {'Allow these two tools', 'Deny'}
CORE_HASHES = frozenset((
    '391daf7b958db9395e1244c1dab8cd0b0de19207e70e3c63617280140ed4f7c2',
    '91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10',
))


def need(ok, code):
    if not ok:
        raise ValueError(code)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def rect(value):
    need(isinstance(value, (list, tuple)) and len(value) == 4 and all(type(v) is int for v in value), 'rectangle_type')
    need(value[2] > value[0] and value[3] > value[1], 'rectangle_empty')
    return tuple(value)


def contains(outer, inner):
    return outer[0] <= inner[0] < inner[2] <= outer[2] and outer[1] <= inner[1] < inner[3] <= outer[3]


def context(core, raw, binding, identities):
    """Operator loads core from bytes checked against binding.core_sha256."""
    need(binding.get('schema') == 'control-cm-owned-ui-binding-v1', 'binding_schema')
    need(binding.get('core_sha256') in CORE_HASHES, 'core_binding')
    need(identities.get('qa') == {'uid': 10716, 'sha256': APP}, 'qa_identity')
    task = str(binding['qa_task'])
    need(task.isdigit() and task != '8831', 'protected_or_unknown_task')
    p = core.projection(raw)
    need(core.protected(p, 10716) == binding['protected_8831'], 'protected_task_changed')
    need(p['focus'] == binding['focus'] and p['input'] == binding['input'], 'focused_window_input_changed')
    need(str(p['focus']['task']) == task and p['focus']['user'] == 0, 'wrong_owned_task')
    head = p['tasks'][task]
    need(head['display'] == 0 and head['user'] == 0 and head['mode'] == 'freeform' and head['visible'] and head['requested'], 'task_visibility_or_display')
    root = p['activities'][binding['qa_activity']]
    need(root['task'] == task and root['component'] == QA_COMPONENT and root['root'] and root['root_caller'], 'qa_root_identity')
    component = p['focus']['component']
    if component == QA_COMPONENT:
        need(p['focus']['token'] == binding['qa_activity'] and p['input']['uid'] == 10716, 'qa_input_identity')
    else:
        need(component == CONSENT_COMPONENT and binding.get('consent_origin_reviewed') is True, 'unadmitted_consent_window')
        fixture = identities.get('fixture', {})
        need(fixture.get('sha256') == FIXTURE_APK and type(fixture.get('uid')) is int and fixture['uid'] != 10716, 'fixture_identity')
        need(p['input']['uid'] == fixture['uid'], 'consent_input_uid')
        token = p['focus']['token']
        starts = list(re.finditer(r'^\s*\* Hist\s+#\d+: ActivityRecord\{' + re.escape(token) + r'\b[^\n]*', raw['activities'], re.M))
        need(len(starts) == 1, 'consent_record_ambiguous')
        block = re.split(r'\n\s*\* (?:Hist|Task|RootTask)\b|\n\s*Display #', raw['activities'][starts[0].end():], maxsplit=1)[0]
        need(re.search(r'\blaunchedFromUid=10716 launchedFromPackage=' + re.escape(QA) + r'\b', block), 'consent_not_qa_origin')
    need(p['input']['pid'] > 0, 'input_pid_missing')
    rect(p['input']['frame'])
    return p


def tree(xml):
    need(isinstance(xml, bytes) and 0 < len(xml) <= 1048576, 'xml_size')
    need(b'<!DOCTYPE' not in xml.upper() and b'<!ENTITY' not in xml.upper(), 'xml_declaration')
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        raise ValueError('xml_incomplete_or_invalid') from None
    need(root.tag == 'hierarchy' and len(root) == 1 and root[0].tag == 'node', 'active_hierarchy_shape')
    nodes = list(root.iter('node'))
    need(len(nodes) <= 20000 and all(n.tag in ('hierarchy', 'node') for n in root.iter()), 'xml_nodes')
    return root, nodes, {child: parent for parent in root.iter() for child in parent}


def node_bounds(node):
    m = re.fullmatch(r'\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', node.get('bounds', ''))
    need(m is not None, 'node_bounds_unknown')
    return rect(tuple(map(int, m.groups())))


def plan_tap(xml, binding, before, after, label, required_text=(), allow_parent=False):
    """before/after are context() outputs bracketing this exact XML capture.

    This returns one normal-input argv, never executes it. Operator rechecks the
    owned guard immediately before dispatch and retains unknown/partial output.
    """
    need(before['focus'] == after['focus'] == binding['focus'] and before['input'] == after['input'] == binding['input'], 'capture_context_changed')
    for p in (before, after):
        need(all(p['conflicts'].get(k) is False for k in ('qa_instrumentation', 'foreground_or_qa_recording', 'ime_input_shown')), 'capture_conflict')
    package = binding['focus']['component'].split('/')[0]
    need(package in (QA, FIXTURE), 'package_scope')
    need(label in (QA_LABELS if package == QA else CONSENT_LABELS), 'action_not_in_scope')
    if label == 'Start':
        need(binding.get('start_prerequisites') == dict(normal_settings_applied=True,
             android_only=True, notification_normal_choice=True), 'normal_start_prerequisites_unreviewed')
    root, nodes, parents = tree(xml)
    need(root.get('rotation') == str(binding['focus']['rotation']), 'hierarchy_rotation_changed')
    need(root[0].get('package') == package, 'wrong_active_root_package')
    frame = rect(binding['input']['frame'])
    texts = [n.get(k, '') for n in nodes if n.get('package') == package for k in ('text', 'content-desc')]
    need(all(any(required in value for value in texts) for required in required_text), 'required_disclosure_missing')
    if label in ('Accept', 'Reject'):
        need('Enable integration?' in texts and any(PROVIDER in t for t in texts) and any(LONG in t for t in texts), 'control_disclosure_incomplete')
    if package == FIXTURE:
        details = QA + '\nPinned SHA-256: ' + CERT + '\nService: long\nScopes: fixture_status and fixture_echo. Read-only synthetic data; no network or device changes.'
        need('Allow Control QA to use this fixture?' in texts and details in texts, 'provider_disclosure_incomplete')
    matches = [n for n in nodes if n.get('package') == package and label in (n.get('text'), n.get('content-desc'))]
    need(len(matches) == 1, 'semantic_target_absent_or_ambiguous')
    label_node = matches[0]
    target = label_node
    while target.get('clickable') != 'true':
        need(allow_parent is True and parents.get(target) is not None and parents[target].tag == 'node', 'target_not_clickable')
        target = parents[target]
    # Never turn an unrelated large container into a button for a text child.
    need(not any(n is not target and n.get('clickable') == 'true' for n in target.iter('node')), 'clickable_descendant_ambiguity')
    current = label_node
    while current.tag == 'node':
        need(current.get('package') == package and current.get('enabled') == 'true' and current.get('password') == 'false'
             and current.get('visible-to-user') != 'false', 'disabled_private_or_foreign_ancestor')
        need(contains(node_bounds(current), node_bounds(label_node)), 'label_outside_ancestor')
        current = parents[current]
    bounds = node_bounds(target)
    need(contains(frame, bounds), 'target_outside_observed_input_frame')
    # Use screen coordinates exactly as emitted; never infer a logical/physical transform.
    x, y = (bounds[0] + bounds[2]) // 2, (bounds[1] + bounds[3]) // 2
    current = target
    while current.tag == 'node':
        left, top, right, bottom = node_bounds(current)
        need(left <= x < right and top <= y < bottom, 'tap_outside_ancestor')
        current = parents[current]
    return dict(schema='control-cm-semantic-tap-plan-v1', label=label, package=package,
        argv=['/system/bin/input', '-d', '0', 'tap', str(x), str(y)], bounds=list(bounds),
        xml_sha256=hashlib.sha256(xml).hexdigest(), binding_sha256=digest(binding),
        selected_node_class=target.get('class'), executed=False, visual_fit_accepted=False)
