"""Host USB adapter. Network starts only in initialize(); no device work at import.

Reuses exact f6 smart-socket framing, 6ef metadata predicates and the source-derived
owned guard. Normal input is the sole mutating operation. No install/launch/close.
"""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shlex
import stat
import struct
import time
import types

# Filled from reviewed companion bytes before freeze. No ambient Python imports.
GUARDS_SHA = 'ecb48c0922e0db7e84e209f295a24ffac46f173d5f2ac6e201e588dc265f6d36'
VISUAL_SHA = '057bb3d1d6aebac3bbd26f3e62d95a1ac2f2dd3aad480d4f5e5a6e3fb11c19f1'
QA = 'app.smallthingz.control.uiqa.cloud'


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def companion(name, pin):
    path = Path(__file__).with_name(name+'.py')
    info=path.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.geteuid() or info.st_nlink != 1 or info.st_mode & 0o022:
        raise ValueError('companion_file_'+name)
    raw = path.read_bytes()
    if digest(raw) != pin:
        raise ValueError('companion_hash_'+name)
    mod = types.ModuleType(name); mod.__file__ = str(path)
    exec(compile(raw,str(path),'exec'),mod.__dict__)
    return mod


def host_references(profile, reader):
    g,v=companion('guards',GUARDS_SHA),companion('visual',VISUAL_SHA)
    refs,images={},{}
    for state,item in profile['visual'].items():
        raw=reader.private_input(Path(item['reference_path']),item['reference_sha256'])
        refs[state]=v.crop(raw,profile['geometry']['screenshot_size'],profile['geometry']['rect'])
        images[state]=raw
    if refs['home']==refs['settings']:
        raise ValueError('visual_states_same_pixels')
    return g,v,refs,images


def uptime_bounds(raw):
    match = re.fullmatch(rb'([0-9]+)\.([0-9]{1,9}) [0-9]+\.[0-9]+\n?', raw)
    if not match:
        raise ValueError('uptime_format')
    digits = len(match[2]); quantum = 10**(9-digits)
    lower = int(match[1])*10**9 + int(match[2])*quantum
    return dict(lower_ns=lower, upper_ns=lower+quantum)


def process_identity(stat_raw, status_raw, pid, uid):
    # comm may contain spaces or ')'; only the numeric PID and fields after its
    # LAST ')' are parsed. No comm label is used for ownership.
    end = stat_raw.rfind(')')
    if not stat_raw.startswith(str(pid)+' (') or end < 0:
        raise ValueError('process_stat_pid')
    fields = stat_raw[end+1:].split()
    if len(fields) < 20 or not fields[19].isdigit():
        raise ValueError('process_start_ticks')
    uids = re.findall(r'^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*$', status_raw, re.M)
    if uids != [(str(uid),)*4]:
        raise ValueError('process_uid')
    return int(fields[19])


def drain_shell(stream, out, err, framing, need):
    """f6 shell-v2 invariants, retaining partial payloads AND framing bytes.

    Unlike an exact-length payload read, each received chunk reaches its sink
    before the next recv; a truncated payload therefore remains available.
    """
    def framed(n):
        data = bytearray()
        while len(data) < n:
            chunk = stream.recv(n-len(data))
            need(chunk, 'shell_framing_truncated')
            framing.write(chunk); data.extend(chunk)
        return bytes(data)
    code = None
    while True:
        first = stream.recv(1)
        if not first:
            need(code is not None, 'shell_exit_unknown')
            return code
        framing.write(first)
        header = first + framed(4)
        kind, count = struct.unpack('<BI', header)
        need(code is None, 'shell_packet_after_exit')
        if kind == 3:
            need(count == 1, 'shell_exit_length')
            code = framed(1)[0]
        else:
            need(kind in (1,2), 'unexpected_shell_packet')
            sink = out if kind == 1 else err
            while count:
                chunk = stream.recv(min(count,65536))
                need(chunk, 'shell_payload_truncated')
                sink.write(chunk); count -= len(chunk)


class USB:
    def __init__(self, profile, store, engine, reader, error_type):
        self.p, self.store, self.e, self.m, self.error_type = profile, store, engine, reader, error_type
        self.b = None
        self.pending = []
        self.count = 0
        self.unknown_command = False
        self.input_submission_possible = False
        self.refs = {}
        self.last_clock = None
        self.prepared = None

    def need(self, ok, code):
        if not ok:
            raise self.error_type(code)

    def take_evidence(self):
        value, self.pending = self.pending, []
        return value

    def _descriptor(self, name):
        raw = (self.store.path/name).read_bytes()
        return dict(path=name,sha256=digest(raw),bytes=len(raw))

    def _command(self, argv, fresh=None):
        self.count += 1
        name = f'command-{self.count:05d}'
        self.pending.append(self.store.save(name+'.intent.json',dict(argv=argv,outcome='unknown',retry_allowed=False)))
        out = self.store.output(name+'.stdout'); err = self.store.output(name+'.stderr')
        framing = self.store.output(name+'.framing')
        self.unknown_command = True
        result = None
        try:
            # Same f6 transport selection and request/EOF protocol. Final non-I/O
            # callback is after selection, immediately before the input request.
            self.need(self.b.inventory() == self.b.selected, 'usb_transport_changed')
            with self.b.connect() as stream:
                class Handshake:
                    def sendall(self, data): return stream.sendall(data)
                    def recv(self, size):
                        data=stream.recv(size);framing.write(data);return data
                channel=Handshake()
                self.e.request(channel,'host:transport-id:'+str(self.b.selected['transport_id']))
                if fresh is not None:
                    fresh()
                    self.input_submission_possible = True
                self.e.request(channel,'shell,v2,raw:'+shlex.join(argv))
                stream.sendall(struct.pack('<BI',4,0))
                code = drain_shell(stream,out,err,framing,self.need)
                result = dict(exit_code=code)
            self.unknown_command = False
        except BaseException:
            if fresh is not None and not self.input_submission_possible:
                self.unknown_command = False
            raise
        finally:
            for f in (out,err,framing):
                f.flush(); os.fsync(f.fileno()); f.close()
            self.pending.extend(self._descriptor(name+'.'+s) for s in ('stdout','stderr','framing'))
        stdout = (self.store.path/(name+'.stdout')).read_bytes()
        stderr = (self.store.path/(name+'.stderr')).read_bytes()
        self.pending.append(self.store.save(name+'.terminal.json',dict(exit_code=result['exit_code'],drained=True,stdout=self._descriptor(name+'.stdout'),stderr=self._descriptor(name+'.stderr'))))
        return dict(exit_code=result['exit_code'],stdout=stdout,stderr=stderr,drained=True)

    def read(self, argv):
        row = self._command(argv)
        self.need(type(row['exit_code']) is int and row['exit_code'] == 0 and not row['stderr'], 'read_failed_or_stderr')
        return row['stdout']

    def text(self, argv):
        value = self.read(argv).decode('utf-8')
        self.need(not re.search(r'Permission Denial|Permission denied|DUMP TIMEOUT|Unknown command',value,re.I), 'read_denied_or_incomplete')
        return value

    def initialize(self):
        self.g,self.v,self.refs,images = host_references(self.p,self.m)
        self.g.need = self.g.require = self.need
        for state,raw in images.items():
            self.pending.append(self.store.save('reference-'+state+'.png',raw))
        self.unknown_command = True
        self.b = self.e.Adb()
        self.need(self.b.selected == self.p['transport'], 'exact_transport')
        self.unknown_command = False

    def sample_clock(self):
        value = uptime_bounds(self.read(['/system/bin/cat','/proc/uptime']))
        self.need(value['upper_ns'] >= self.p['identity']['process_start_boottime_ns']['lower_ns'], 'clock_before_process_birth')
        if self.last_clock is not None:
            self.need(value['lower_ns'] >= self.last_clock['lower_ns'], 'device_clock_backwards')
        self.last_clock = value
        return value

    def guard(self):
        p, i = self.p, self.p['identity']
        self.need(os.geteuid() == p['caller']['host_uid'], 'host_caller_changed')
        self.need(self.b.selected == p['transport'], 'transport_binding')
        # A logger proxy preserves every raw PM/APK read from exact f6 helpers.
        owner = self
        class Logged:
            selected = owner.b.selected
            def shell(self, argv, **kwargs):
                owner.need(kwargs in ({}, {'script': False}), 'unexpected_metadata_script')
                return owner._command(argv)
        live_device = self.e.identity(Logged())
        self.need(live_device['boot_id'] == i['boot_id'] and live_device['transport'] == p['transport'], 'boot_or_caller_changed')
        self.need(self.text(['/system/bin/id','-Z']).strip() == p['caller']['selinux_context'], 'caller_context_changed')
        package = self.e.package_identity(Logged(),QA)
        self.need(package['uid'] == i['uid'] and package['apk']['sha256'] == i['apk_sha256'], 'app_identity_changed')
        self.need(self.text(['/system/bin/pidof',QA]).split() == [str(i['pid'])], 'qa_pid_changed_or_multiple')
        start = process_identity(self.text(['/system/bin/cat',f"/proc/{i['pid']}/stat"]), self.text(['/system/bin/cat',f"/proc/{i['pid']}/status"]),i['pid'],i['uid'])
        self.need(start == i['process_start_ticks'], 'process_birth_changed')
        ticks = self.text(['/system/bin/getconf','CLK_TCK']).strip()
        self.need(ticks == str(i['clock_ticks_per_second']), 'tick_rate_changed')
        raw = {key:self.text(['/system/bin/dumpsys',*command.split()]) for key,command in self.m.OBSERVATIONS}
        self.m.quiet(raw['audio'],raw['ime']); self.m.keyguard(raw['policy'])
        self.need(not self.m.instrumentation(raw['processes'])['active_section_present'], 'instrumentation_active')
        # The exact parser is restricted to display0, with full input-window Z-order.
        selected = dict(raw,displays=self.m.display_zero(raw['displays']))
        state = self.g.parse_state(selected,i,self.need)
        self.need(state['focus_window'] == i['window'], 'window_token_changed')
        self.need(all(state[k] == i[k] for k in ('task','activity','uid','pid')), 'owned_identity_changed')
        self.pending.append(self.store.save(f'guard-{self.count:05d}.json',dict(state=state,device=live_device,package=package,process_start_ticks=start)))

    def visual(self, state):
        raw = self.read(['/system/bin/screencap','-p'])
        pixel = self.v.crop(raw,self.p['geometry']['screenshot_size'],self.p['geometry']['rect'])
        self.need(pixel == self.refs[state], 'visual_state_mismatch_'+state)
        self.pending.append(self.store.save(f'visual-{self.count:05d}.json',dict(state=state,matched=True,rgb_sha256=pixel,reference_sha256=self.p['visual'][state]['reference_sha256'])))

    def prepare_input(self, tid, point):
        self.need(self.prepared is None, 'input_already_prepared')
        self.prepared = ['/system/bin/input','-d','0','tap',*map(str,point)]
        self.input_submission_possible = False

    def input(self, fresh):
        self.need(self.prepared is not None, 'input_not_prepared')
        argv, self.prepared = self.prepared, None
        result = self._command(argv,fresh)
        return dict(exit_code=result['exit_code'],drained=result['drained'],stdout_bytes=len(result['stdout']),stderr_bytes=len(result['stderr']))
