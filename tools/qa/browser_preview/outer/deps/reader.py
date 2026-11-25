#!/usr/bin/env python3
"""One normal USB QA floating launch through an EXISTING ADB smart socket.

Root reviews and executes after the separate fresh-install receipt. No ADB CLI,
server start, root, install, settings write, resize, input, cleanup or retry.
No timeout/deadline/resource cap. Unknown launch outcomes require reconciliation.
"""
import argparse
import datetime
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shlex
import socket
import stat
import struct
import subprocess
import sys

sys.dont_write_bytecode = True
SERVER = ('127.0.0.1', 5037)
SERIAL = 'MZONCYTO5DW8Y9S8'
USB = 'usb:3-2'
QA = 'app.smallthingz.control.uiqa.cloud'
PROD = 'app.smallthingz.control'
COMPONENT = QA + '/dev.aicore.app.phone.PhoneActivity'
APP = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
APP_BYTES = 34564441
SOURCE = 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
INSTALL_RECEIPT_SHA = 'c8d9dd44b724bad2d249790ac892b7b33cbf8ac2cb79961a4f1b561973583efe'
INSTALL_BOOT = '0fb741cc-14ad-4b55-983b-835b55278692'
SOCKET_SOURCE_SHA = 'd73bc691d363cfad1010f7cfc992a2439d3ebdd5cb419452cb2efafebf84cbb2'
LAUNCH = ('/system/bin/am start -W --user 0 --display 0 --windowingMode 5 '
          '-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ' + COMPONENT)
COMPONENT_RE = r'[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+'
PROCESSES_HEADER = 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)'
PORTS = {8765, 8766, 18765, 18766}


class Hold(Exception):
    """Fixed diagnostic code only; never embed device output."""


def need(value, code):
    if not value:
        raise Hold(code)


def utc():
    return datetime.datetime.now(datetime.timezone.utc).isoformat()


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def canonical(component):
    need(re.fullmatch(COMPONENT_RE, component), 'component_unrecognized')
    package, activity = component.split('/')
    return package + '/' + (package + activity if activity.startswith('.') else activity)


def only(pattern, text, code):
    rows = re.findall(pattern, text, re.M)
    need(len(rows) == 1, code)
    return rows[0]


def directory(path):
    path = Path(path)
    need(path.is_absolute() and '..' not in path.parts, 'absolute_safe_path_required')
    fd = os.open('/', os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        for part in path.parts[1:]:
            child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = child
        return fd
    except BaseException:
        os.close(fd)
        raise


def private_directory(fd):
    info = os.fstat(fd)
    need(info.st_uid == os.geteuid() and stat.S_IMODE(info.st_mode) == 0o700,
         'owned_0700_directory_required')


def private_input(path, expected):
    need(re.fullmatch('[0-9a-f]{64}', expected), 'sha256_required')
    parent = directory(path.parent)
    try:
        private_directory(parent)
        fd = os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
        with os.fdopen(fd, 'rb') as stream:
            before = os.fstat(stream.fileno())
            need(stat.S_ISREG(before.st_mode) and before.st_uid == os.geteuid()
                 and before.st_nlink == 1 and stat.S_IMODE(before.st_mode) in (0o400, 0o600),
                 'owned_private_receipt_required')
            raw = stream.read()
            after = os.fstat(stream.fileno())
            need((before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) ==
                 (after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns), 'receipt_changed')
    finally:
        os.close(parent)
    need(digest(raw) == expected, 'install_receipt_hash_mismatch')
    return raw


class Attempt:
    def __init__(self, path):
        need('.tmp' in path.parts and 'tmp' not in path.parts
             and re.fullmatch('floating-launch-[A-Za-z0-9_-]+', path.name), 'private_new_attempt_path')
        parent = directory(path.parent)
        try:
            private_directory(parent)
            os.mkdir(path.name, 0o700, dir_fd=parent)
            os.fsync(parent)
            self.fd = os.open(path.name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
            private_directory(self.fd)
        finally:
            os.close(parent)
        self.path = path

    def output(self, name):
        need(re.fullmatch('[A-Za-z0-9_.-]+', name), 'artifact_name')
        fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=self.fd)
        os.fsync(self.fd)
        return os.fdopen(fd, 'wb', buffering=0)

    def save(self, name, value):
        raw = value if isinstance(value, bytes) else (json.dumps(value, indent=2) + '\n').encode()
        with self.output(name) as stream:
            stream.write(raw)
            os.fsync(stream.fileno())
        return {'bytes': len(raw), 'sha256': digest(raw)}

    def files(self):
        result = {}
        for name in sorted(os.listdir(self.fd)):
            fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=self.fd)
            with os.fdopen(fd, 'rb') as stream:
                info = os.fstat(stream.fileno())
                need(stat.S_ISREG(info.st_mode) and info.st_uid == os.geteuid()
                     and stat.S_IMODE(info.st_mode) == 0o600 and info.st_nlink == 1, 'artifact_not_private')
                h = hashlib.sha256()
                for data in iter(lambda: stream.read(65536), b''):
                    h.update(data)
            result[name] = {'bytes': info.st_size, 'sha256': h.hexdigest(), 'mode': '0600'}
        return result


# Adapted from the pinned existing smart-socket source; never import its top-level probes.
def readn(sock, count):
    result = bytearray()
    while len(result) < count:
        data = sock.recv(min(count - len(result), 65536))
        need(data, 'adb_channel_closed_before_completion')
        result.extend(data)
    return bytes(result)


def request(sock, service):
    raw = service.encode('ascii')
    sock.sendall(f'{len(raw):04x}'.encode('ascii') + raw)
    status = readn(sock, 4)
    if status == b'FAIL':
        readn(sock, int(readn(sock, 4), 16))  # Diagnostic is not emitted.
        raise Hold('adb_request_failed')
    need(status == b'OKAY', 'adb_status_unknown')


def frames(sock, out, err):
    code = None
    while True:
        first = sock.recv(1)
        if not first:
            need(code is not None, 'shell_exit_unknown')
            return code  # Terminal packet AND clean EOF, not terminal alone.
        kind = first[0]
        size = struct.unpack('<I', readn(sock, 4))[0]
        need(code is None, 'shell_packet_after_exit')
        if kind == 3:
            need(size == 1, 'shell_v2_exit_packet_invalid')
            code = readn(sock, 1)[0]
        else:
            need(kind in (1, 2), 'shell_v2_packet_unknown')
            while size:
                data = readn(sock, min(size, 65536))
                (out if kind == 1 else err).write(data)
                size -= len(data)


class Adb:
    def __init__(self):
        self.selected = None

    def admit(self):
        need(self.selected is None, 'transport_already_admitted')
        self.selected = self.inventory()
        return self.selected

    def connect(self):
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock.settimeout(None)
        try:
            sock.connect(SERVER)
            return sock
        except BaseException:
            sock.close()
            raise

    def host(self, service):
        with self.connect() as sock:
            request(sock, service)
            return readn(sock, int(readn(sock, 4), 16)).decode('utf-8')

    def inventory(self):
        raw = self.host('host:devices-l')
        rows = [line for line in raw.splitlines() if line.split() and line.split()[0] == SERIAL]
        need(len(rows) == 1, 'exact_usb_serial_missing_or_ambiguous')
        fields = rows[0].split()
        need(fields[1] == 'device' and USB in fields, 'exact_authorized_usb_transport_unavailable')
        transport = only(r'\btransport_id:(\d+)\b', rows[0], 'transport_id_missing')
        return {'serial': SERIAL, 'usb': USB, 'transport_id': int(transport)}

    def shell(self, command, out=None, err=None, before_dispatch=None):
        stdout, stderr = (io.BytesIO() if out is None else out), (io.BytesIO() if err is None else err)
        need(self.selected is not None, 'transport_not_admitted')
        need(self.inventory() == self.selected, 'usb_transport_changed')
        with self.connect() as sock:
            request(sock, 'host:transport-id:' + str(self.selected['transport_id']))
            if before_dispatch is not None:
                before_dispatch()
            request(sock, 'shell,v2,raw:' + command)
            sock.sendall(struct.pack('<BI', 4, 0))  # Explicit stdin EOF, no PTY.
            code = frames(sock, stdout, stderr)
        return {'exit_code': code, 'stdout': stdout.getvalue() if out is None else None,
                'stderr': stderr.getvalue() if err is None else None}


class Reader:
    def __init__(self, adb):
        self.adb = adb
        self.observations = []

    def query(self, command, allowed=(0,), optional=False):
        result = self.adb.shell(command)
        self.observations.append({'command': command, 'utc': utc(), 'exit_code': result['exit_code'],
                                  'stdout_bytes': len(result['stdout']), 'stdout_sha256': digest(result['stdout']),
                                  'stderr': result['stderr'].decode('utf-8', errors='replace')})
        valid = result['exit_code'] in allowed and not result['stderr']
        if not valid:
            need(optional, 'device_read_failed_or_stderr')
            return None
        text = result['stdout'].decode('utf-8')
        need(not re.search(r'Unknown command|Permission Denial|Permission denied|DUMP TIMEOUT|not found', text, re.I),
             'device_read_unknown_denied_or_incomplete')
        return text


def uid_map(text):
    result = {}
    for line in text.splitlines():
        match = re.fullmatch(r'package:([A-Za-z0-9_.]+) uid:(\d+)', line.strip())
        need(match is not None and match[1] not in result, 'user0_package_inventory_unrecognized')
        result[match[1]] = int(match[2])
    need(QA in result and PROD in result and 10000 <= result[QA] < 100000
         and result[QA] != result[PROD], 'qa_production_uid_not_distinct_user0')
    need([p for p, uid in result.items() if uid == result[QA]] == [QA], 'qa_uid_shared')
    return result


def package_sample(reader, package, uid):
    path = only(r'^package:(/data/app/[^\s]+/base\.apk)\s*$',
                reader.query('/system/bin/pm path --user 0 ' + package), 'one_public_base_apk_required')
    sha = reader.query('/system/bin/sha256sum ' + shlex.quote(path)).split()
    need(len(sha) == 2 and sha[1] == path and re.fullmatch('[0-9a-f]{64}', sha[0]), 'apk_digest_unrecognized')
    size = reader.query('/system/bin/stat -c %s ' + shlex.quote(path)).strip()
    need(size.isdigit(), 'apk_size_unrecognized')
    raw = reader.query('/system/bin/dumpsys package ' + package)
    version = int(only(r'\bversionCode=(\d+)\b', raw, 'package_version_unrecognized'))
    state = only(r'^\s*User 0:([^\n]+)$', raw, 'package_user0_state_unrecognized')
    need('installed=true' in state and 'hidden=false' in state, 'package_user0_unavailable')
    stopped = only(r'\bstopped=(true|false)\b', state, 'package_stopped_unknown') == 'true'
    pids = reader.query('/system/bin/pidof ' + package, allowed=(0, 1)).split()
    need(all(p.isdigit() for p in pids), 'public_pids_unrecognized')
    return {'package': package, 'uid': uid, 'apk_sha256': sha[0], 'apk_bytes': int(size),
            'version_code': version, 'stopped': stopped, 'pids': sorted(map(int, pids))}


def public_sample(reader):
    packages = uid_map(reader.query('/system/bin/cmd package list packages -U --user 0'))
    qa = package_sample(reader, QA, packages[QA])
    need(qa['apk_sha256'] == APP and qa['apk_bytes'] == APP_BYTES and qa['version_code'] == 36,
         'installed_qa_identity_mismatch')
    prod = package_sample(reader, PROD, packages[PROD])
    listeners = []
    for source in ('tcp', 'tcp6'):
        raw = reader.query('/system/bin/cat /proc/net/' + source, optional=True)
        if raw is None:
            listeners.append({'source': source, 'available': False})
            continue
        rows = []
        for line in raw.splitlines()[1:]:
            fields = line.split()
            need(len(fields) >= 10, 'tcp_public_metadata_unrecognized')
            address, port = fields[1].split(':')
            port = int(port, 16)
            if port in PORTS and fields[3] == '0A':
                rows.append({'port': port, 'uid': int(fields[7]), 'inode': int(fields[9]),
                             'ipv4_loopback': source == 'tcp' and address == '0100007F'})
        listeners.append({'source': source, 'available': True, 'rows': sorted(rows, key=lambda r: (r['port'], r['uid'], r['inode']))})
    return {'utc': utc(), 'qa': qa, 'production': prod, 'listeners': listeners,
            'limits': 'Public package/APK/PID/listener point samples only; no private files, process command lines, HTTP, continuous isolation or PID start-time proof.'}


def instrumentation(text):
    lines = text.rstrip('\n\r').splitlines()
    need(lines and lines[0] == PROCESSES_HEADER
         and re.fullmatch(r'  mForceBackgroundCheck=(true|false)', lines[-1]) is not None,
         'complete_process_dump_required')
    need(not re.search(r'Unknown command|Permission Denial|Permission denied|DUMP TIMEOUT', text, re.I),
         'process_dump_denied_or_incomplete')
    heads = [i for i, line in enumerate(lines) if line == '  Active instrumentation:']
    need(len(heads) <= 1, 'instrumentation_section_ambiguous')
    retained = []
    if heads:
        for line in lines[heads[0] + 1:]:
            if line.strip() and len(line) - len(line.lstrip()) <= 2:
                break
            if re.match(r'^\s+(?:Instrumentation #|mClass=|mFinished=|mTargetInfo=|mTargetProcesses=)', line):
                retained.append(line.strip().split(' mArguments=', 1)[0])
            if re.match(r'^\s*mUiAutomationConnection=', line):
                retained.append('mUiAutomationConnection_present=' + str(not line.strip().endswith('=null')).lower())
        need(any(line.startswith('Instrumentation #') for line in retained), 'instrumentation_section_unrecognized')
    else:
        need(not re.search(r'Instrumentation #|ActiveInstrumentation\{|^\s*Active instrumentation', text, re.M),
             'instrumentation_heading_unrecognized')
    return {'complete': True, 'active_section_present': bool(heads), 'allowed_fields': retained}


def focus(text):
    token, user, component = only(r'^\s*mCurrentFocus=Window\{([0-9a-f]+) u(\d+) (' + COMPONENT_RE + r')\}\s*$',
                                  text, 'concrete_current_focus_required')
    record, app_user, app_component, task = only(
        r'^\s*mFocusedApp=ActivityRecord\{([0-9a-f]+) u(\d+) (' + COMPONENT_RE + r') t(\d+)[^}]*\}\s*$',
        text, 'concrete_focused_activity_required')
    need(user == app_user == '0' and canonical(component) == canonical(app_component), 'focused_activity_window_disagree')
    return {'window': token, 'activity': record, 'component': canonical(component), 'task': int(task), 'user': 0}


def display_zero(text):
    sections = re.split(r'(?=^[ \t]*Display: mDisplayId=\d+)', text, flags=re.M)[1:]
    chosen = [s for s in sections if re.match(r'\s*Display: mDisplayId=0\b', s)]
    need(len(chosen) == 1, 'display0_dump_unrecognized')
    return chosen[0]


def keyguard(text):
    marker = only(r'^([ \t]*KeyguardServiceDelegate)[ \t]*$', text, 'keyguard_state_unrecognized')
    lines = text[text.index(marker) + len(marker):].splitlines()
    block = []
    indent = len(marker) - len(marker.lstrip())
    for line in lines:
        if line.strip() and len(line) - len(line.lstrip()) <= indent:
            break
        block.append(line)
    block = '\n'.join(block)
    values = {key: only(r'^\s*' + key + r'=(true|false)\s*$', block, 'keyguard_' + key + '_unknown')
              for key in ('showing', 'inputRestricted', 'secure')}
    need(values['showing'] == values['inputRestricted'] == 'false', 'keyguard_showing_or_restricted')
    return values  # secure=true may mean a configured credential, not a shown lockscreen.


def quiet(audio, ime):
    need(re.findall(r'\bmInputShown=(true|false)\b', ime) == ['false'], 'ime_not_hidden')
    begin, end = 'RecordActivityMonitor dump time:', 'Events log: recording activity received'
    need(audio.count(begin) == audio.count(end) == 1 and audio.index(begin) < audio.index(end), 'recording_state_unknown')
    current = audio.split(begin, 1)[1].split(end, 1)[0]
    need('\n' in current and not any(line.strip() for line in current.splitlines()[1:]), 'recording_active')
    return {'recording_active': False, 'ime_input_shown': False}


def guard(raw, expected_focus):
    need(raw['activities'].startswith('ACTIVITY MANAGER ACTIVITIES')
         and raw['recents'].startswith('ACTIVITY MANAGER RECENT TASKS'), 'activity_task_inventory_unknown')
    exact_qa = re.compile(r'(?<![\w.])' + re.escape(QA) + r'(?![\w.])')
    need(not any(exact_qa.search(raw[key]) for key in ('activities', 'recents', 'windows', 'input')),
         'qa_task_activity_or_window_already_present')
    instruments = instrumentation(raw['processes'])
    need(not instruments['active_section_present'], 'active_instrumentation_present')
    focused = focus(display_zero(raw['displays']))
    need(focused['component'] == expected_focus, 'current_activity_not_admitted')
    locked = keyguard(raw['policy'])
    idle_fields = quiet(raw['audio'], raw['ime'])
    tasks = sorted(set(map(int, re.findall(r'\bTask\{[^\n}]*#(\d+)\b', raw['activities'] + raw['recents']))))
    return {'utc': utc(), 'focus': focused, 'existing_task_ids': tasks, 'keyguard': locked,
            'instrumentation': instruments, **idle_fields}


OBSERVATIONS = (
    ('activities', 'activity activities'), ('recents', 'activity recents'),
    ('windows', 'window windows'), ('input', 'input'), ('displays', 'window displays'),
    ('policy', 'window policy'), ('processes', 'activity processes'),
    ('audio', 'audio'), ('ime', 'input_method'))


def collect(reader):
    return {key: reader.query('/system/bin/dumpsys ' + command) for key, command in OBSERVATIONS}


def activity_records(text):
    pattern = r'ActivityRecord\{([0-9a-f]+) u(\d+) (' + COMPONENT_RE + r') t(-?\d+)[^}]*\}'
    return {(rid, int(user), canonical(component), int(task)) for rid, user, component, task in re.findall(pattern, text)}


def activity_block(text, record):
    match = list(re.finditer(r'^[ \t]*\* Hist\s+#\d+: ActivityRecord\{' + re.escape(record) + r'\b[^\n]*', text, re.M))
    need(len(match) == 1, 'activity_detail_missing_or_multiple')
    return re.split(r'\n[ \t]*\* (?:Hist|Task|RootTask)\b|\nDisplay #', text[match[0].start():], maxsplit=1)[0]


def qa_projection(raw):
    """Keep exact QA records/windows/input, never the unfiltered process dump."""
    result = {'qa_reference_lines': [s.strip() for s in raw.get('recents', '').splitlines() if QA in s]}
    result['qa_activity_details'] = []
    for rid, user, component, task in sorted(activity_records(raw.get('activities', ''))):
        if component.split('/')[0] == QA:
            try:
                result['qa_activity_details'].append(activity_block(raw['activities'], rid))
            except Hold:
                result['qa_activity_details'].append({'record': rid, 'user': user, 'component': component, 'task': task, 'detail_unavailable': True})
    result['qa_task_headers'] = [s.strip() for s in raw.get('activities', '').splitlines() if 'Task{' in s and QA in s]
    sections = re.split(r'(?=^[ \t]*Window #\d+ Window\{)', raw.get('windows', ''), flags=re.M)[1:]
    result['qa_windows'] = [s for s in sections if QA in s.splitlines()[0]]
    result['qa_input'] = [s.strip() for s in raw.get('input', '').splitlines() if re.match(r'\s*\d+: name=', s) and QA in s]
    result['display_focus_configuration'] = [s.strip() for s in raw.get('displays', '').splitlines()
                                             if re.search(r'Display: mDisplayId=|mCurrentFocus=|mFocusedApp=|mDisplayRotation=|mOverrideConfig=', s)]
    try:
        result['instrumentation'] = instrumentation(raw['processes'])
    except (Hold, KeyError) as error:
        result['instrumentation'] = {'unresolved': error_code(error)}
    return result


def post_launch(raw, before, qa_uid, system_prompt_packages):
    records = activity_records(raw['activities'])
    qa_records = [r for r in records if r[2].split('/')[0] == QA]
    need(len(qa_records) == 1, 'post_qa_activity_not_unique')
    rid, user, component, task = qa_records[0]
    need(user == 0 and component == COMPONENT and task not in before['existing_task_ids'], 'post_not_new_owned_qa_root')
    qa_heads = [s for s in (raw['activities'] + raw['recents']).splitlines() if 'Task{' in s and QA in s]
    need(qa_heads and all(re.search(r'\bTask\{[^\n}]*#' + str(task) + r'\b', s) for s in qa_heads),
         'post_qa_task_not_unique')
    heads = [s for s in raw['activities'].splitlines() if re.search(r'\bTask\{[^\n}]*#' + str(task) + r'\b', s)]
    need(heads and all('A=' + str(qa_uid) + ':' + QA in s and 'mode=freeform' in s
                      and 'visible=true' in s and 'visibleRequested=true' in s and re.search(r'\bU=0\b', s) for s in heads),
         'post_qa_not_visible_freeform')
    block = activity_block(raw['activities'], rid)
    need('rootOfTask=true' in block and 'launchedFromUid=2000 launchedFromPackage=com.android.shell' in block,
         'post_qa_root_provenance_unverified')
    need('mVisibleRequested=true' in block, 'post_qa_activity_hidden')
    root_position = raw['activities'].find(block)
    displays_before_root = re.findall(r'^\s*Display #(\d+)\b', raw['activities'][:root_position], re.M)
    need(displays_before_root and displays_before_root[-1] == '0', 'post_root_display_unverified')
    config = only(r'^\s*mOverrideConfig=(.+)$', block, 'post_logical_configuration_missing')
    bounds = tuple(map(int, only(r'mBounds=Rect\((-?\d+),\s*(-?\d+)\s*-\s*(-?\d+),\s*(-?\d+)\)', config, 'post_logical_bounds_missing')))
    density = int(only(r'\b(\d+)dpi\b', config, 'post_density_missing'))
    need(bounds[2] > bounds[0] and bounds[3] > bounds[1] and density > 0 and 'mWindowingMode=freeform' in config,
         'post_logical_geometry_invalid')
    display = display_zero(raw['displays'])
    rotation = only(r'\bmDisplayRotation=ROTATION_(0|90|180|270)\b', display, 'post_rotation_missing')
    current = focus(display)
    members = [r for r in records if r[3] == task]
    prompt = None
    others = [r for r in members if r[0] != rid]
    if current['component'] != COMPONENT:
        candidates = [r for r in records if r[0] == current['activity'] and r[2] == current['component']]
        need(len(candidates) == 1, 'post_foreign_focus_unclassified')
        candidate = candidates[0]
        prompt_block = activity_block(raw['activities'], candidate[0])
        package, activity = candidate[2].split('/')
        need(candidate[1] == 0 and package in system_prompt_packages and activity.endswith('.GrantPermissionsActivity')
             and ('launchedFromUid=' + str(qa_uid) + ' launchedFromPackage=' + QA) in prompt_block,
             'post_focused_prompt_provenance_unverified')
        need(all(r == candidate for r in others), 'post_unclassified_activity_in_qa_task')
        prompt = {'component': candidate[2], 'activity': candidate[0], 'task': candidate[3],
                  'same_qa_task': candidate[3] == task, 'launched_from_qa_uid': qa_uid,
                  'permission_content_verified': False, 'manual_prompt_review_required': True}
    else:
        need(not others, 'post_extra_activity_in_qa_task')
    windows = qa_projection(raw)['qa_windows']
    need(len(windows) <= 1, 'post_qa_window_multiple')
    window_visible = len(windows) == 1 and all(re.search(r'\b' + key + r'=true\b', windows[0])
                                               for key in ('mHasSurface', 'isOnScreen', 'isVisible'))
    rows = re.findall(r'^\s*\d+: name=[^\n]*' + re.escape(COMPONENT) + r'[^\n]*$', raw['input'], re.M)
    need(len(rows) <= 1, 'post_qa_input_window_multiple')
    frame = None
    if rows:
        row = rows[0]
        need(only(r'\bdisplayId=(\d+)', row, 'post_input_display_missing') == '0'
             and only(r'\bownerUid=(\d+)', row, 'post_input_owner_missing') == str(qa_uid), 'post_input_owner_or_display_changed')
        frame = tuple(map(int, only(r'\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', row, 'post_input_frame_missing')))
        need(frame[2] > frame[0] and frame[3] > frame[1], 'post_input_frame_invalid')
    input_visible = bool(rows) and not re.search(r'\bNOT_VISIBLE\b', rows[0])
    if prompt is None:
        need(window_visible and input_visible, 'post_qa_window_visibility_unverified')
    return {'classification': 'qa_launch_with_permission_prompt_observed' if prompt else 'qa_visible_freeform_observed',
            'qa_root': {'task': task, 'activity': rid, 'component': component, 'uid': qa_uid, 'launcher_uid': 2000,
                        'launcher_package': 'com.android.shell', 'display': 0},
            'logical_bounds': bounds, 'content_px': [bounds[2] - bounds[0], bounds[3] - bounds[1]],
            'density_dpi': density, 'rotation_degrees': int(rotation), 'physical_frame': frame,
            'current_focus': current, 'permission_prompt': prompt, 'qa_window_visible_observed': bool(window_visible),
            'qa_input_visible_observed': bool(input_visible), 'unobscured_fit_verified': False,
            'onboarding_complete': False, 'ui_test_pass_claimed': False}


def validate_install(raw):
    value = json.loads(raw)
    need(value.get('operation') == 'install' and value.get('status') == 'fresh_install_verified'
         and value.get('requires_root_reconciliation') is False, 'successful_fresh_install_receipt_required')
    need(value.get('artifact', {}).get('sha256') == APP and value['artifact'].get('bytes') == APP_BYTES,
         'install_receipt_artifact_mismatch')
    need(all(value.get('checks', {}).get(key) is True for key in
             ('device_identity_equal', 'production_public_samples_equal', 'qa_installed_user0')),
         'install_receipt_checks_incomplete')
    device = value['device']
    need(device.get('serial') == SERIAL and device.get('boot_id') == INSTALL_BOOT
         and device.get('sdk') == '36' and device.get('shell_uid') == '2000' and device.get('user') == '0',
         'install_receipt_device_mismatch')
    need(device.get('transport') == dict(serial=SERIAL, usb='3-2', transport_id=1),
         'install_receipt_transport_mismatch')
    return device


def error_code(error):
    return str(error) if isinstance(error, Hold) else type(error).__name__


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--attempt-dir', required=True, type=Path)
    parser.add_argument('--install-receipt', required=True, type=Path)
    parser.add_argument('--install-receipt-sha256', required=True)
    parser.add_argument('--expected-focus-component', required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--check-only', action='store_true', help='Read-only compatibility; never submits LAUNCH or screencap.')
    mode.add_argument('--authorize-one-launch', action='store_true', help='Authorizes exactly one normal launch after fresh guards.')
    args = parser.parse_args(argv)
    os.umask(0o077)
    attempt = None
    phase, launch_exit = 'not_submitted', None
    errors, outcome, before_public, after_public = [], None, None, None
    reader = Reader(Adb())
    try:
        expected = canonical(args.expected_focus_component)
        need(expected.split('/')[0] != QA, 'qa_focus_incompatible_with_fresh_launch')
        need(args.install_receipt_sha256 == INSTALL_RECEIPT_SHA, 'exact_reviewed_install_receipt_required')
        receipt = private_input(args.install_receipt, args.install_receipt_sha256)
        installed_device = validate_install(receipt)
        attempt = Attempt(args.attempt_dir)
        attempt.save('reviewed-install-receipt', receipt)
        attempt.save('invocation.json', {'utc': utc(), 'server': SERVER, 'serial': SERIAL, 'usb': USB,
                     'app_sha256': APP, 'source': SOURCE, 'library': LIBRARY,
                     'driver_sha256': digest(Path(__file__).read_bytes()), 'socket_source_sha256': SOCKET_SOURCE_SHA,
                     'install_receipt_sha256': args.install_receipt_sha256,
                     'receipt_semantics': 'Exact c8d9 producer install.final schema, artifact and device checks verified.',
                     'operation': 'check' if args.check_only else 'launch',
                     'expected_focus_component': expected, 'authorized_command': LAUNCH})
        listener = subprocess.run(['/usr/bin/ss', '-H', '-ltn', 'sport = :5037'], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        need(listener.returncode == 0 and not listener.stderr
             and any('127.0.0.1:5037' in line.split() for line in listener.stdout.decode().splitlines()), 'existing_adb_listener_unavailable')
        transport = reader.adb.admit()
        need(transport['transport_id'] == installed_device['transport']['transport_id'], 'install_transport_changed')
        def identity():
            need(reader.adb.inventory() == transport, 'usb_transport_changed')
            need(reader.query('/system/bin/getprop ro.serialno').strip() == SERIAL, 'device_serial_changed')
            need(reader.query('/system/bin/id -u').strip() == '2000', 'adb_shell_uid_not_2000')
            need(reader.query('/system/bin/am get-current-user').strip() == '0', 'current_android_user_not_zero')
            need(reader.query('/system/bin/getprop ro.build.version.sdk').strip() == '36', 'android_sdk_changed')
            need(reader.query('/system/bin/cat /proc/sys/kernel/random/boot_id').strip() == installed_device['boot_id'], 'device_boot_changed')
        identity()
        initial_raw = collect(reader)
        attempt.save('initial-projection.json', qa_projection(initial_raw))
        initial = guard(initial_raw, expected)
        attempt.save('guard-initial.json', initial)
        before_public = public_sample(reader)
        attempt.save('public-before.json', before_public)
        identity()
        final_raw = collect(reader)
        attempt.save('final-projection.json', qa_projection(final_raw))
        final = guard(final_raw, expected)
        need(final['focus'] == initial['focus'], 'focus_changed_during_preparation')
        attempt.save('guard-final.json', final)
        if args.check_only:
            phase = 'readonly_complete'
        else:
            # All subsequent launch bytes are fixed; no fallback, -S, flags mutation or retry.
            with attempt.output('launch.stdout') as out, attempt.output('launch.stderr') as err:
                def submitted():
                    nonlocal phase
                    attempt.save('launch-unknown.json', {'utc': utc(), 'command': LAUNCH, 'launch_outcome': 'unknown',
                        'meaning': 'Written durably immediately before shell service request. Absence of terminal receipt requires reconciliation, never retry.',
                        'guard_utc': final['utc'], 'focus_before': final['focus'], 'transport': transport})
                    phase = 'unknown'
                result = reader.adb.shell(LAUNCH, out, err, submitted)
                launch_exit = result['exit_code']
                os.fsync(out.fileno()); os.fsync(err.fileno())
                phase = 'known'
                attempt.save('launch-terminal.json', {'utc': utc(), 'exit_code': launch_exit, 'shell_v2_terminal_received': True, 'output_drained_through_eof': True})
    except BaseException as error:
        errors.append(error_code(error))
    if phase in ('known', 'unknown'):
        # Independent read-only captures: a failed post sample never triggers another launch.
        try:
            post_raw = collect(reader)
            attempt.save('after-projection.json', qa_projection(post_raw))
            prompt_packages = set()
            for _, _, component, _ in activity_records(post_raw['activities']):
                package, activity = component.split('/')
                if activity.endswith('.GrantPermissionsActivity'):
                    details = reader.query('/system/bin/dumpsys package ' + package)
                    flags = re.findall(r'^\s*(?:pkgFlags|flags)=\[([^\]]*)\]', details, re.M)
                    if any('SYSTEM' in value.split() for value in flags):
                        prompt_packages.add(package)
            outcome = post_launch(post_raw, final, before_public['qa']['uid'], prompt_packages)
            attempt.save('observed-outcome.json', outcome)
        except BaseException as error:
            errors.append('after_state_' + error_code(error))
        try:
            with attempt.output('first-window.png') as png, attempt.output('screencap.stderr') as err:
                attempt.save('screencap-unknown.json', {'utc': utc(), 'command': '/system/bin/screencap -p', 'outcome': 'unknown'})
                capture = reader.adb.shell('/system/bin/screencap -p', png, err)
                os.fsync(png.fileno()); os.fsync(err.fileno())
                attempt.save('screencap-terminal.json', {'utc': utc(), 'exit_code': capture['exit_code'], 'output_drained_through_eof': True})
                need(capture['exit_code'] == 0, 'screencap_failed')
            with (attempt.path/'first-window.png').open('rb') as png:
                header = png.read(24)
                need(header[:8] == b'\x89PNG\r\n\x1a\n' and header[12:16] == b'IHDR', 'screencap_png_header_missing')
                size = struct.unpack('>II', header[16:24])
            need(all(size) and (attempt.path/'screencap.stderr').stat().st_size == 0, 'screencap_incomplete_or_stderr')
            attempt.save('screenshot.json', {'pixels': size, 'manual_review_required': True, 'printed': False})
        except BaseException as error:
            errors.append('capture_' + error_code(error))
        try:
            identity()
            after_public = public_sample(reader)
            attempt.save('public-after.json', after_public)
        except BaseException as error:
            errors.append('after_public_' + error_code(error))
    comparisons = None
    if before_public is not None and after_public is not None:
        comparisons = {'production_public_equal': before_public['production'] == after_public['production'],
                       'listeners_equal': before_public['listeners'] == after_public['listeners'],
                       'listener_visibility_complete': all(row['available'] for row in before_public['listeners'] + after_public['listeners']),
                       'qa_uid_equal': before_public['qa']['uid'] == after_public['qa']['uid']}
        if not comparisons['production_public_equal'] or not comparisons['listeners_equal'] or not comparisons['qa_uid_equal']:
            errors.append('public_sample_changed_requires_review')
    if phase == 'known':
        try:
            stdout = (attempt.path/'launch.stdout').read_text()
            need(launch_exit == 0 and (attempt.path/'launch.stderr').stat().st_size == 0
                 and re.search(r'^Status: ok\s*$', stdout, re.M)
                 and re.search(r'^Complete\s*$', stdout, re.M)
                 and canonical(only(r'^Activity: (' + COMPONENT_RE + r')\s*$', stdout, 'am_activity_missing')) == COMPONENT
                 and not re.search(r'Error:|Warning:', stdout), 'am_result_not_confirmed')
        except BaseException as error:
            errors.append(error_code(error))
    status = 3 if phase == 'unknown' else 2 if phase == 'not_submitted' else 0 if phase == 'readonly_complete' else 1 if errors or outcome is None else 0
    summary = {'utc': utc(), 'exit_code': status, 'launch_submission': phase, 'launch_exit_code': launch_exit,
               'classification': outcome['classification'] if outcome else 'readonly_compatible_no_launch' if phase == 'readonly_complete' else 'hold_no_launch' if phase == 'not_submitted' else 'inconclusive',
               'errors': errors, 'public_comparisons': comparisons, 'ui_test_pass_claimed': False,
               'fully_unobscured_fit_verified': False, 'root_reconciliation_required': phase in ('known', 'unknown'),
               'limits': 'Source/mock preparation is separate from runtime. Snapshots and launch are non-atomic. Permission prompt content and physical fit require root review. No retry/repair/cleanup.'}
    if attempt is not None:
        try:
            attempt.save('read-observations.json', reader.observations)
            summary['artifacts'] = attempt.files()
            attempt.save('receipt.json', summary)
        except BaseException:
            status = 3
            summary.update(exit_code=3, evidence_retention_failed=True, root_reconciliation_required=True)
        finally:
            os.close(attempt.fd)
    # No screenshot, raw dump, launch stdout or private evidence payload is printed.
    print(json.dumps({k: summary[k] for k in ('exit_code', 'launch_submission', 'classification', 'errors', 'root_reconciliation_required')}))
    return status


if __name__ == '__main__':
    raise SystemExit(main())
