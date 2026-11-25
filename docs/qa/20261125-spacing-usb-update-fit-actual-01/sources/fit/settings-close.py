"""Root-only normal F1 Settings/view/close continuation. Import performs no I/O.

Root supplies the pinned modules and its retained before/guard/owned records.
No launch, instrumentation, automatic retry, or visual-fit assertion.
"""
from pathlib import Path
import ast
import hashlib
import json
import os
import re

APP = 'b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4'
OBSERVER = '06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c'
DRIVER = 'e3b19d93c26c6c56a82ee1d933b5e040431faaba2745ef6a9d38630787668c89'
RECT = [40, 300, 1040, 1900]


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def hash_bytes(raw):
    return hashlib.sha256(raw).hexdigest()


def classify_input_rows(rows, component):
    """Retain app rows; recognize only Android's non-channel system input sink."""
    sinks = [r for r in rows if ' ActivityRecordInputSink ' in r]
    require(len(sinks) <= 1, 'multiple_system_input_sinks')
    for row in sinks:
        require(re.match(r'^\s*\d+: name=[0-9a-f]+ ActivityRecordInputSink ' + re.escape(component) + r',', row) is not None, 'sink_name')
        for name, value in [('displayId', '0'), ('ownerUid', '1000'), ('globalScale', '0'), ('dispatchingTimeout', '0ms'), ('token', '0x0')]:
            require(re.findall(r'(?<![.\w])' + name + r'=([^, ]+)', row) == [value], 'sink_' + name)
        require(re.findall(r'\binputConfig=([^,]+)', row) == ['NO_INPUT_CHANNEL | NOT_FOCUSABLE'], 'sink_flags')
        frame = re.findall(r'\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', row)
        require(len(frame) == 1 and frame[0][:2] == frame[0][2:], 'sink_nonempty_frame')
    return [r for r in rows if r not in sinks]


def post_launch_structural(m, raw, before, uid):
    """Derive only the historical structural-Task-header correction, in memory."""
    source = Path(m.__file__).read_bytes()
    require(hash_bytes(source) == '6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71', 'reader_source')
    tree = ast.parse(source)
    nodes = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == 'post_launch']
    require(len(nodes) == 1, 'post_launch_definition')
    original = ast.get_source_segment(source.decode(), nodes[0])
    old = "heads = [s for s in raw['activities'].splitlines() if re.search(r'\\bTask\\{[^\\n}]*#' + str(task) + r'\\b', s)]"
    new = "heads = [s for s in raw['activities'].splitlines() if re.match(r'^[ \\t]*\\* Task\\{[^\\n}]*#' + str(task) + r'\\b', s)]"
    require(original.count(old) == 1, 'exact_header_derivation')
    corrected = original.replace(old, new)
    marker = "    need(len(rows) <= 1, 'post_qa_input_window_multiple')"
    require(corrected.count(marker) == 1, 'exact_input_row_derivation')
    corrected = corrected.replace(marker, "    rows = classify_input_rows(rows, COMPONENT)\n" + marker)
    namespace = dict(m.__dict__, classify_input_rows=classify_input_rows)
    exec(compile(corrected, '<6ef-post-launch-structural-header-only>', 'exec'), namespace)
    return namespace['post_launch'](raw, before, uid, set())


def pinned_context(e, root, expected):
    """Root supplies exact hashes of its three actual launch records."""
    require(set(expected) == {'before', 'guard', 'owned'}, 'context_keys')
    e.private_directory(root)
    result = {}
    for name, sha in expected.items():
        value, actual = e.load_private(root / (name + '.json'))
        require(actual == sha, 'root_record_hash_' + name)
        result[name] = value
    result['record_sha256'] = dict(expected)
    return result


def owned_guard(d, e, m, b, reader, ctx):
    for mod, sha in ((d, DRIVER), (e, d.ENGINE), (m, d.READER)):
        require(hash_bytes(Path(mod.__file__).read_bytes()) == sha, 'module_drift')
    require(d.APP == APP and d.OBSERVER == OBSERVER, 'f1_binding')
    before, owned = ctx['before'], ctx['owned']
    require(before['target']['uid'] == 11519 and before['target']['apk']['sha256'] == APP, 'original_target')
    require(before['observer']['uid'] == 11522 and before['observer']['apk']['sha256'] == OBSERVER, 'original_observer')
    transport = before['public']['device']['transport']
    require(b.selected == transport and reader.adb.selected == dict(transport, usb='usb:' + transport['usb']), 'transport_binding')
    public = e.public_sample(b)
    require(all(e.unchanged(before['public'], public).values()), 'public_state_changed')
    require(e.package_identity(b, m.QA) == before['target'], 'target_changed')
    e.QA = m.QA + '.test'
    try:
        observer = e.package_identity(b, e.QA)
    finally:
        e.QA = m.QA
    require(observer == before['observer'], 'observer_changed')
    ime = e.checked(b, ['/system/bin/settings', '--user', '0', 'get', 'secure', 'default_input_method']).strip()
    require(ime == before['ime'], 'selected_ime_changed')
    raw = m.collect(reader)
    current = post_launch_structural(m, raw, ctx['guard'], 11519)
    require(current['qa_root'] == owned['qa_root'] and current['current_focus'] == owned['current_focus'], 'owned_task_activity_window_changed')
    require(list(current['logical_bounds']) == RECT and list(current['physical_frame']) == RECT, 'bounds_changed')
    require(current['density_dpi'] == 421 and current['rotation_degrees'] == 0 and current['permission_prompt'] is None, 'geometry_or_prompt')
    m.quiet(raw['audio'], raw['ime'])
    m.keyguard(raw['policy'])
    require(not m.instrumentation(raw['processes'])['active_section_present'], 'instrumentation_active')
    external = sorted(r for r in m.activity_records(raw['activities']) if r[2].split('/')[0] != m.QA)
    require(hash_bytes(json.dumps(external).encode()) == before['external_activity_sha256'], 'external_activities_changed')
    return dict(owned=current, projection=m.qa_projection(raw), public=public, ime=ime)


def new_step(e, path, ctx, operation):
    e.no_symlinks(path)
    path.mkdir(mode=0o700, exist_ok=False)
    e.private_directory(path)
    e.save(path, 'context.json', dict(operation=operation, **ctx))


def command(e, b, state, name, argv):
    e.save(state, name + '.unknown.json', dict(argv=argv, outcome='unknown', retry_allowed=False))
    def output(key):
        fd = os.open(state / (name + '.' + key), os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        return os.fdopen(fd, 'wb', buffering=0)
    # Open before dispatch; partial streams survive malformed/reset transport.
    with output('stdout') as out, output('stderr') as err:
        result = b.shell(argv, sinks=(out.write, err.write))
        os.fsync(out.fileno())
        os.fsync(err.fileno())
    result['stdout'] = (state / (name + '.stdout')).read_bytes()
    result['stderr'] = (state / (name + '.stderr')).read_bytes()
    e.save(state, name + '.terminal.json', dict(exit_code=result['exit_code'], drained=True,
        stdout=dict(bytes=len(result['stdout']), sha256=hash_bytes(result['stdout'])),
        stderr=dict(bytes=len(result['stderr']), sha256=hash_bytes(result['stderr']))))
    require(result['exit_code'] == 0 and not result['stderr'], name + '_failed_or_stderr')
    return result['stdout']


def view(d, e, m, b, reader, ctx, state):
    """Unique new state path. Retains raw hierarchy and PNG; root judges fit."""
    new_step(e, state, ctx, 'view_only')
    e.save(state, 'before.json', owned_guard(d, e, m, b, reader, ctx))
    command(e, b, state, 'hierarchy', ['/system/bin/uiautomator', 'dump', '/dev/tty'])
    e.save(state, 'pre-png.json', owned_guard(d, e, m, b, reader, ctx))
    png = command(e, b, state, 'screen', ['/system/bin/screencap', '-p'])
    require(png[:8] == b'\x89PNG\r\n\x1a\n' and png[12:16] == b'IHDR', 'png_header')
    e.save(state, 'after.json', owned_guard(d, e, m, b, reader, ctx))
    e.save(state, 'view.json', dict(png='screen.stdout', manual_visual_fit=False, hierarchy_semantics_reviewed=False))


def settings_click(d, e, m, b, reader, ctx, state, x, y, home_png, home_sha256):
    """One root-selected Settings point from the exact viewed Home PNG."""
    require(type(x) is int and type(y) is int and 40 < x < 1040 and 300 < y < 1900, 'point_outside_owned_content')
    require(hash_bytes(home_png.read_bytes()) == home_sha256, 'viewed_home_png_changed')
    new_step(e, state, ctx, 'root_selected_settings_click')
    e.save(state, 'selection.json', dict(x=x, y=y, home_png=str(home_png), home_sha256=home_sha256, semantic_target='Settings', selected_by='root'))
    e.save(state, 'before.json', owned_guard(d, e, m, b, reader, ctx))
    command(e, b, state, 'input', ['/system/bin/input', '-d', '0', 'tap', str(x), str(y)])
    e.save(state, 'after.json', owned_guard(d, e, m, b, reader, ctx))


def close(d, e, m, b, reader, ctx, state):
    """One normal removal of the exact owned task; no force-stop or retry."""
    new_step(e, state, ctx, 'close_exact_owned_task')
    e.save(state, 'before.json', owned_guard(d, e, m, b, reader, ctx))
    task = ctx['owned']['qa_root']['task']
    require(type(task) is int and task > 0, 'task_id')
    command(e, b, state, 'remove', ['/system/bin/am', 'stack', 'remove', str(task)])
    e.save(state, 'post-projection.json', m.qa_projection(m.collect(reader)))
    # STOPPING or any unresolved state holds; root may later collect separately.
    after = d.observe(e, m, ctx['before']['public']['device']['transport'])
    e.save(state, 'after.json', after)
    before = ctx['before']
    require(all(e.unchanged(before['public'], after['public']).values()), 'closure_public_change')
    require(all(before[k] == after[k] for k in ('target', 'observer', 'focus', 'ime', 'external_activity_sha256')), 'closure_state_change')
    e.save(state, 'closed.json', dict(status='owned_task_closed_and_samples_restored', task=task, private_data_preservation_claimed=False, visual_fit_claimed=False))
