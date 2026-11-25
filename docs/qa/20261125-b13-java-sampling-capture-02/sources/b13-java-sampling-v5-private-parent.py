"""Root-operated b13 ART sampling. Import has no I/O. No UI, retry, or capture cap."""
import argparse
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import time
import types

APP = 'b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4'
QA = 'app.smallthingz.control.uiqa.cloud'
SOURCE = 'e99027b893339fa7bf0bca0d1e8f4221b2294be9'
LIBRARY = 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'
PINS = dict(engine='f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6',
            reader='6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71',
            driver='e3b19d93c26c6c56a82ee1d933b5e040431faaba2745ef6a9d38630787668c89',
            helper='2957340d5ffec708ee7b03da0914cfe09eb1a94565792fc97d964af39ddb23d5')
AUDIT = 'e02822cffb2262f0f7e355de9b18897604718195e56ea699e9d3bfc38bc91677'
HANDOFF = '6ca2101e562c775d96421d6fe223a358ae9c3d9938b76532949dd6dad2512d68'
MAPPING = '0a087099b9c58c6109a6721193a2e6603d72dd43d6ae9c795c5b1997f5190f0d'
PROCESSOR = '6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b'
NAVIGATION = '5552d09d052fe99fd1f43ee9ef1355c20caee78393ca485919f850618f3f8edf'
AMS = ['/system/bin/dumpsys', 'activity', 'processes']  # Never add a package filter.


def need(value, reason):
    if not value:
        raise ValueError(reason)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def descriptor(path):
    with Path(path).open('rb') as f:
        h = hashlib.file_digest(f, 'sha256').hexdigest()
    return dict(path=str(path), bytes=Path(path).stat().st_size, sha256=h)


def pinned(path, sha):
    p = Path(path)
    need(p.is_absolute() and '..' not in p.parts and not any(x.is_symlink() for x in (p, *p.parents)), 'host_path')
    need(descriptor(p)['sha256'] == sha, 'host_hash:' + str(p))
    return p


def module(path, sha):
    p = pinned(path, sha)
    m = types.ModuleType(p.stem)
    m.__file__ = str(p)
    exec(compile(p.read_bytes(), str(p), 'exec'), m.__dict__)
    return m


def profiler(raw):
    """AOSP36 unfiltered dump: absent conditional block is meaningful only at EOF."""
    text = raw.decode('utf-8', errors='strict')
    lines = text.splitlines()
    need(lines and lines[0] == 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)', 'ams_header')
    need(sum(x.startswith('ACTIVITY MANAGER RUNNING PROCESSES') for x in lines) == 1, 'ams_duplicate_header')
    need(re.fullmatch(r'  mForceBackgroundCheck=(true|false)', lines[-1]) is not None, 'ams_incomplete_end')
    need(sum('mForceBackgroundCheck=' in x for x in lines) == 1, 'ams_duplicate_end')
    need(not re.search(r'(?im)^\s*(Permission Denial:|Error:|Exception|DUMP TIMEOUT|DUMP SERVICE TIMEOUT)', text), 'ams_error')
    need('  Active instrumentation:' not in lines, 'instrumentation_active')
    fields = [x for x in lines if re.search(r'mProfileApp|mProfileProc|mProfileFile|mProfileFd|mSamplingInterval|mAutoStopProfiler|mStreamingOutput|mClockType|mProfilerOutputVersion|mProfileType', x)]
    if not fields:
        return None
    need(len(fields) == 4, 'profiler_ambiguous_or_unknown_schema')
    a = re.fullmatch(r'  mProfileApp=(\S+) mProfileProc=ProcessRecord\{([0-9a-f]+) ([1-9][0-9]*):([^/ ]+)/([^} ]+)\}', fields[0])
    f = re.fullmatch(r'  mProfileFile=(\S+) mProfileFd=(.+)', fields[1])
    need(a is not None and f is not None, 'profiler_identity_schema')
    need(fields[2] == '  mSamplingInterval=1000 mAutoStopProfiler=false mStreamingOutput=true mClockType=16 mProfilerOutputVersion=1'
         and fields[3] == '  mProfileType=0', 'profiler_settings_foreign')
    return dict(app=a[1], record=a[2], pid=int(a[3]), process=a[4], user_tag=a[5], file=f[1], fd=f[2])


def owned_profiler(value, binding):
    p = binding['process']
    need(value is not None and value['app'] == value['process'] == QA
         and value['pid'] == p['pid'] and value['user_tag'] == 'u0a1519'
         and value['file'] == binding['remote_dir'] + '/methods.trace', 'not_exact_owned_profiler')


def process_identity(stat, status, cmdline, expected):
    text = stat.decode('utf-8')
    need(text.startswith(str(expected['pid']) + ' (') and ')' in text, 'process_pid')
    fields = text[text.rfind(')') + 2:].split()
    need(len(fields) >= 20 and fields[19].isdigit() and int(fields[19]) == expected['start_ticks'], 'process_birth')
    uids = re.findall(rb'^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*$', status, re.M)
    need(uids == [(b'11519',) * 4], 'process_uids')
    need(cmdline.endswith(b'\0') and cmdline.rstrip(b'\0') == QA.encode()
         and digest(cmdline) == expected['cmdline_sha256'], 'process_cmdline')


def art_header(raw):
    need(len(raw) >= 18 and raw[:4] == b'SLOW', 'art_header_missing_or_unknown')
    encoded, offset, start = struct.unpack_from('<HHQ', raw, 4)
    version = encoded ^ 0xf0
    need(version in (1, 2, 3) and offset >= 18 and start > 0, 'art_streaming_header')
    size = {1: 9, 2: 10}.get(version, struct.unpack_from('<H', raw, 16)[0])
    need(size == (9 if version == 1 else 10), 'art_wall_record_size')
    return dict(streaming=True, wire_version=version, record_size=size, header_offset=offset,
                start_us=start, full_completion=False, clock_alignment_to_boottime=False)


def prepare(binding):
    need(binding['schema'] == 'control-b13-java-sampling-v1', 'binding_schema')
    need(binding.get('process') is not None and binding.get('context_sha256') is not None, 'fresh_binding_pending')
    p = binding['process']
    need(set(p) == {'pid', 'uid', 'start_ticks', 'cmdline_sha256'} and type(p['pid']) is int
         and p['pid'] > 1 and p['uid'] == 11519 and type(p['start_ticks']) is int and p['start_ticks'] > 0
         and isinstance(p['cmdline_sha256'], str) and re.fullmatch(r'[0-9a-f]{64}', p['cmdline_sha256']), 'process_binding')
    need(re.fullmatch(r'/data/local/tmp/control-b13-java-[0-9a-f]{32}', binding['remote_dir']), 'exclusive_remote_namespace')
    audit = json.loads(pinned(binding['audit'], AUDIT).read_bytes())
    handoff = json.loads(pinned(binding['handoff'], HANDOFF).read_bytes())
    apk = audit['apks'][0]
    need(len(audit['apks']) == 1 and apk['sha256'] == APP and apk['bytes'] == 34568537
         and apk['package'] == QA and apk['shell_profileable'] is True and apk['debuggable'] is False
         and apk['certificate_sha256'] == '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654', 'audit_identity')
    need(handoff['source_commit'] == SOURCE and handoff['library_commit'] == LIBRARY
         and handoff['signed_apk']['sha256'] == APP and handoff['mapping']['sha256'] == MAPPING, 'producer_identity')
    need(descriptor(pinned(binding['mapping'], MAPPING))['bytes'] == 18434910, 'mapping_size')
    pinned(binding['navigation_source'], NAVIGATION)
    pinned(binding['processor'], PROCESSOR)
    for key, sha in PINS.items():
        pinned(binding['modules'][key], sha)


class Capture:
    def __init__(self, binding, root, receipt, engine, adb, guard):
        self.b, self.root, self.e, self.a, self.guard = binding, root, engine, adb, guard
        self.o = root / receipt
        engine.no_symlinks(self.o)
        self.o.mkdir(mode=0o700)
        engine.private_directory(self.o)
        self.remote = binding['remote_dir'] + '/methods.trace'

    def save(self, name, value):
        self.e.save(self.o, name, value)

    def run(self, name, argv, allowed=(0,), read=True):
        paths = {k: self.o / (name + '.' + k) for k in ('stdout', 'stderr')}
        result = dict(terminal=False, drained=False, exit_code=None)
        # Files exist before write-ahead dispatch; partial streams survive exceptions.
        with paths['stdout'].open('xb', buffering=0) as out, paths['stderr'].open('xb', buffering=0) as err:
            self.save(name + '.dispatch.json', dict(argv=argv, outcome='unknown', retry_allowed=False, host_wall_ns=time.time_ns()))
            try:
                r = self.a.shell(argv, sinks=(out.write, err.write))
                result.update(terminal=True, drained=True, exit_code=r['exit_code'])
            except BaseException as exc:
                result['exception'] = repr(exc)
                raise
            finally:
                for f in (out, err):
                    os.fsync(f.fileno())
                result.update({k: descriptor(p) for k, p in paths.items()})
                self.save(name + '.result.json', result)
        need(result['exit_code'] in allowed and result['stderr']['bytes'] == 0, name + '_failed')
        return paths['stdout'].read_bytes() if read else paths['stdout']

    def process(self, prefix):
        p = self.b['process']
        pid = str(p['pid'])
        need(self.run(prefix + '-pidof', ['/system/bin/pidof', QA]).split() == [pid.encode()], 'app_pid_changed')
        stat = self.run(prefix + '-stat', ['/system/bin/cat', '/proc/' + pid + '/stat'])
        status = self.run(prefix + '-status', ['/system/bin/cat', '/proc/' + pid + '/status'])
        cmdline = self.run(prefix + '-cmdline', ['/system/bin/cat', '/proc/' + pid + '/cmdline'])
        process_identity(stat, status, cmdline, p)
        again = self.run(prefix + '-stat-final', ['/system/bin/cat', '/proc/' + pid + '/stat'])
        process_identity(again, status, cmdline, p)

    def ams(self, name):
        return profiler(self.run(name, AMS))

    def identity(self):
        value = self.e.identity(self.a)
        need(value == self.b['device'], 'device_boot_transport_changed')
        self.save('device.json', value)

    def directory(self, name):
        raw = self.run(name, ['/system/bin/stat', '-c', '%F:%u:%a:%i', self.b['remote_dir']]).decode().strip()
        need(re.fullmatch(r'directory:2000:700:[1-9][0-9]*', raw), 'remote_private_directory')
        return raw

    def file(self, name, *, private_parent_770=False):
        raw = self.run(name, ['/system/bin/stat', '-c', '%F:%u:%a:%h:%i:%s', self.remote]).decode().strip()
        m = re.fullmatch(r'regular(?: empty)? file:2000:([0-7]+):1:([1-9][0-9]*):([0-9]+)', raw)
        need(m is not None, 'remote_file_owner_links_mode')
        mode_allowed = not int(m[1], 8) & 0o022
        if m[1] == '770' and private_parent_770:
            parent, _ = self.e.load_private(self.root / 'directory.json')
            need(self.directory(name + '-parent') == parent['identity'], 'directory_replaced')
            mode_allowed = True
        need(mode_allowed, 'remote_file_owner_links_mode')
        return raw

    def start(self):
        self.save('guard.json', self.guard())  # Full existing owned-task guard, outside input interval.
        self.process('before')
        need(self.ams('ams-before') is None, 'competing_profiler')
        self.e.save(self.root, 'start.intent.json', dict(binding=self.b, remote=self.remote, outcome='unknown', retry_allowed=False))
        self.run('mkdir', ['/system/bin/mkdir', '-m', '700', self.b['remote_dir']])
        directory = self.directory('directory')
        self.e.save(self.root, 'directory.json', dict(identity=directory))
        self.run('output-absent', ['/system/bin/test', '!', '-e', self.remote])
        need(self.ams('ams-dispatch') is None, 'competing_profiler')
        self.process('dispatch')
        argv = ['/system/bin/am', 'profile', 'start', '--user', '0', '--sampling', '1000', '--streaming',
                '--clock-type', 'wall', '--profiler-output-version', '1', str(self.b['process']['pid']), self.remote]
        self.e.save(self.root, 'profile-start.intent.json', dict(binding=self.b, argv=argv, outcome='unknown', retry_allowed=False))
        self.run('start', argv)
        self.save('result.json', dict(command_acknowledged=True, runtime_acknowledged=False, next='status; never repeat start'))

    def owned_attempt(self):
        intent, _ = self.e.load_private(self.root / 'profile-start.intent.json')
        need(intent['binding'] == self.b and intent['argv'][-1] == self.remote, 'start_intent_binding')
        directory, _ = self.e.load_private(self.root / 'directory.json')
        need(self.directory('directory') == directory['identity'], 'directory_replaced')

    def status(self):
        self.owned_attempt()
        self.process('current')
        owner = self.ams('ams')
        if owner is None:
            self.save('result.json', dict(ams_active=False, runtime_acknowledged=False, completion=False))
            return
        owned_profiler(owner, self.b)
        self.file('file', private_parent_770=True)
        raw = self.run('header', ['/system/bin/head', '-c', '18', self.remote])
        header = art_header(raw)
        self.save('result.json', dict(ams_active=True, ams_owner=owner, art_header=header,
                                    runtime_acknowledged=True, completion=False))

    def stop(self):
        self.owned_attempt()
        self.process('before')
        owned_profiler(self.ams('ams-before'), self.b)
        self.process('dispatch')
        # No full UI guard here: stopping only our profiler must remain possible if focus changes.
        argv = ['/system/bin/am', 'profile', 'stop', '--user', '0', str(self.b['process']['pid'])]
        self.e.save(self.root, 'stop.intent.json', dict(binding=self.b, argv=argv, outcome='unknown', retry_allowed=False))
        self.run('stop', argv)
        self.save('result.json', dict(command_acknowledged=True, completion=False, next='export after read-only reconciliation'))

    def export(self):
        self.owned_attempt()
        intent, _ = self.e.load_private(self.root / 'stop.intent.json')
        need(intent['binding'] == self.b, 'stop_intent_binding')
        self.process('after')
        need(self.ams('ams-before') is None, 'profiler_still_active_or_replaced')
        before = self.file('file-before', private_parent_770=True)
        sha = self.run('sha-before', ['/system/bin/sha256sum', self.remote]).decode().strip()
        need(re.fullmatch(r'[0-9a-f]{64}  ' + re.escape(self.remote), sha), 'device_hash')
        path = self.run('trace', ['/system/bin/cat', self.remote], read=False)
        after = self.file('file-after', private_parent_770=True)
        sha_after = self.run('sha-after', ['/system/bin/sha256sum', self.remote]).decode().strip()
        need(before == after and sha == sha_after and descriptor(path)['sha256'] == sha.split()[0], 'trace_changed_or_transfer_mismatch')
        need(self.ams('ams-after') is None, 'profiler_reappeared')
        with path.open('rb') as stream:
            header = art_header(stream.read(18))
        self.save('result.json', dict(trace=descriptor(path), header=header, stop_effect_observed=True,
                                    binding_sha256=descriptor(self.root / 'binding.json')['sha256'],
                                    completion=False, next='host-only validate; retain unknown command outcome'))


def validate_trace(engine, binding, root, export_receipt, out):
    receipt, _ = engine.load_private(export_receipt)
    path = Path(receipt['trace']['path'])
    engine.no_symlinks(path)
    need(path.parent.parent == root and path.parent == export_receipt.parent and path.name == 'trace.stdout', 'export_scope')
    need(receipt['binding_sha256'] == descriptor(root / 'binding.json')['sha256'], 'export_attempt_binding')
    need(descriptor(path) == receipt['trace'] and receipt['stop_effect_observed'] is True, 'export_binding')
    with path.open('rb') as f:
        header = art_header(f.read(18))
    pinned(binding['processor'], PROCESSOR)
    query = "SELECT hex(json_object('slices',(SELECT count(*) FROM slice),'errors',(SELECT json_group_array(json_object('name',name,'value',value)) FROM stats WHERE value!=0 AND severity IN ('error','data_loss')))) AS payload"
    argv = [binding['processor'], '-Q', query, str(path)]
    engine.save(out, 'parser.dispatch.json', dict(argv=argv, outcome='unknown'))
    with (out / 'parser.stdout').open('xb') as stdout, (out / 'parser.stderr').open('xb') as stderr:
        r = subprocess.run(argv, stdout=stdout, stderr=stderr)
    engine.save(out, 'parser.result.json', dict(exit_code=r.returncode, stdout=descriptor(out / 'parser.stdout'), stderr=descriptor(out / 'parser.stderr')))
    need(r.returncode == 0, 'art_parser_failed_or_incomplete')
    rows = list(csv.DictReader(io.StringIO((out / 'parser.stdout').read_text())))
    need(len(rows) == 1 and set(rows[0]) == {'payload'}, 'art_parser_result')
    parsed = json.loads(bytes.fromhex(rows[0]['payload']))
    need(type(parsed['slices']) is int and parsed['slices'] > 0 and parsed['errors'] == [], 'art_empty_or_loss')
    need(descriptor(path) == receipt['trace'], 'host_trace_changed')
    engine.save(out, 'result.json', dict(header=header, parser=parsed, complete_art_stream=True,
                                       performance_acceptance=False, clock_alignment_to_boottime=False))


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument('phase', choices=('start', 'status', 'stop', 'export', 'validate'))
    ap.add_argument('--binding', type=Path, required=True)
    ap.add_argument('--reviewed-source-sha256', required=True)
    ap.add_argument('--receipt', required=True)
    ap.add_argument('--export-receipt', type=Path)
    args = ap.parse_args(argv)
    need(args.reviewed_source_sha256 == digest(Path(__file__).read_bytes()), 'source_review_required')
    need(re.fullmatch(r'[a-z][a-z0-9-]*', args.receipt), 'receipt_name')
    os.umask(0o077)
    b = json.loads(args.binding.read_bytes())
    prepare(b)
    e = module(b['modules']['engine'], PINS['engine'])
    root = Path(b['state_dir'])
    e.no_symlinks(root)
    if not root.exists():
        root.mkdir(mode=0o700)
        e.save(root, 'binding.json', b)
    e.private_directory(root)
    need(e.load_private(root / 'binding.json')[0] == b, 'attempt_binding_changed')
    if args.phase == 'validate':
        out = root / args.receipt
        out.mkdir(mode=0o700)
        validate_trace(e, b, root, args.export_receipt, out)
        return 0
    mods = {k: module(b['modules'][k], PINS[k]) for k in ('reader', 'driver', 'helper')}
    m, d, h = (mods[k] for k in ('reader', 'driver', 'helper'))
    ctx = h.pinned_context(e, Path(b['context_dir']), b['context_sha256'])
    need(ctx['before']['public']['device'] == b['device'], 'context_device')
    a = e.Adb()
    need(a.selected == b['device']['transport'], 'transport_instance')
    def guard():
        ra = m.Adb()
        ra.admit()
        return h.owned_guard(d, e, m, a, m.Reader(ra), ctx)
    c = Capture(b, root, args.receipt, e, a, guard)
    try:
        c.identity()
        getattr(c, args.phase)()
        return 0
    except BaseException as exc:
        c.save('held.json', dict(error=repr(exc), retry_allowed=False, automatic_cleanup=False))
        raise


if __name__ == '__main__':
    raise SystemExit(main())
