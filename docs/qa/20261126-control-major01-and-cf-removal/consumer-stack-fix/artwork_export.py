"""Offline, fixed-file diagnostic transport. Never grants campaign acceptance.

Only invocation-owned launcher files from the frozen launcher-artwork-base64-v1
wire are accepted. No network, Android operations, path arguments or old lookup.
"""
import base64
import hashlib
import json
import os
from pathlib import Path
import re

VERSION = 'launcher-artwork-base64-v1'
PHASES = frozenset('major_ui_artwork_' + s for s in (
    'file_begin', 'file_chunk', 'file_end', 'file_unavailable', 'observation_end'))
FILES = tuple(n + '.' + ext for n in ('actual', 'expected', 'canonical')
              for ext in ('native-pixels', 'argb', 'png')) + ('metadata.json',)
COMMON = frozenset(('artwork_wire_version', 'artwork_observations', 'artwork_observation',
                    'artwork_observation_id', 'artwork_capture_complete', 'artwork_samples_unchanged'))
EXTRA = {
 'file_begin': {'artwork_file', 'artwork_encoding', 'artwork_bytes', 'artwork_sha256'},
 'file_chunk': {'artwork_file', 'artwork_chunk_index', 'artwork_chunk_bytes', 'artwork_base64'},
 'file_end': {'artwork_file', 'artwork_bytes', 'artwork_sha256', 'artwork_chunks', 'artwork_file_complete'},
 'file_unavailable': {'artwork_file', 'artwork_file_complete', 'artwork_error_stage', 'artwork_error_class'},
 'observation_end': {'artwork_expected_files', 'artwork_exported_files', 'artwork_transfer_complete'},
}
RESTORATION = frozenset(('major_ui_theme_restoration', 'major_ui_theme_restoration_required'))

class Invalid(ValueError):
    pass

def need(ok, reason):
    if not ok:
        raise Invalid(reason)

def digest(raw):
    return hashlib.sha256(raw).hexdigest()

def number(v, key, high, low=0):
    s = v.get(key)
    need(type(s) is str and re.fullmatch('0|[1-9][0-9]*', s) is not None, key + '_integer')
    n = int(s)
    need(low <= n <= high, key + '_bounds')
    return n

def boolean(v, key):
    need(v.get(key) in ('true', 'false'), key + '_boolean')
    return v[key] == 'true'

def cap(name):
    return 65536 if name == 'metadata.json' else 73728 if name.endswith('.native-pixels') else 36864 if name.endswith('.argb') else 131072

def unique_json(raw):
    def pairs(items):
        out = {}
        for k, v in items:
            need(k not in out, 'duplicate_metadata_key')
            out[k] = v
        return out
    return json.loads(raw, object_pairs_hook=pairs, parse_constant=lambda _: (_ for _ in ()).throw(Invalid('metadata_nonfinite')))

def metadata_check(files, binding):
    """Structural/native-length and independent hash join, not a pixel oracle.

Native bytes may be premultiplied with padding; ARGB is unpremultiplied. No
invented conversion or equality between these two representations is used.
"""
    m = unique_json(files['metadata.json'])
    need(type(m) is dict and m.get('schema') == 'control-launcher-render-artifacts-v1', 'metadata_schema')
    need(m.get('observation') == 'after_failed_exact_oracle_before_recycle_drawable_bounds_restored'
         and m.get('historical_render_state_captured') is False, 'metadata_observation')
    need(type(m.get('task_id')) is int and m['task_id'] == binding['owned_task_id'], 'metadata_task')
    need(m.get('artifact_collection_complete') is True and m.get('samples_unchanged_after_export') is True, 'metadata_mutation_or_incomplete')
    need(m.get('native_byte_order') in ('LITTLE_ENDIAN', 'BIG_ENDIAN'), 'metadata_byte_order')
    rows = m.get('files'); samples = m.get('samples')
    need(type(rows) is list and len(rows) == 9 and [r.get('name') for r in rows if type(r) is dict] == list(FILES[:-1]), 'metadata_file_order')
    for row in rows:
        raw = files[row['name']]
        need(type(row.get('bytes')) is int and row['bytes'] == len(raw) and row.get('sha256') == digest(raw), 'metadata_file_digest')
    need(type(samples) is list and len(samples) == 3 and [s.get('name') for s in samples if type(s) is dict] == ['actual','expected','canonical'], 'metadata_samples')
    for s in samples:
        n = s['name']; native = files[n+'.native-pixels']; argb = files[n+'.argb']; png = files[n+'.png']
        need(type(s.get('width')) is int and type(s.get('height')) is int and s['width'] == s['height'] == 96 and s.get('config') == 'ARGB_8888', 'sample_geometry')
        stride = s.get('row_bytes'); count = s.get('byte_count')
        need(type(stride) is int and 384 <= stride <= 768 and stride % 4 == 0
             and type(count) is int and count == stride * 96 == len(native), 'native_stride_or_length')
        need(len(argb) == 36864, 'argb_length')
        need(len(png) >= 33 and png[:8] == b'\x89PNG\r\n\x1a\n' and png[8:16] == b'\x00\x00\x00\rIHDR'
             and int.from_bytes(png[16:20],'big') == int.from_bytes(png[20:24],'big') == 96, 'png_dimensions')
        need(type(s.get('generation_before')) is int and type(s.get('generation_after')) is int
             and s['generation_before'] == s['generation_after'] and s.get('unchanged_after_export') is True, 'sample_mutated')
        need(s.get('native_before_sha256') == s.get('native_after_sha256') == digest(native)
             and s.get('argb_sha256') == digest(argb), 'sample_hashes')
        need(type(s.get('premultiplied')) is bool and type(s.get('has_alpha')) is bool, 'sample_representation')
    return {'metadata_and_nonmutation_verified': True, 'native_argb_relation': 'independent_exact_hashes_and_dimensions; no invented premultiplication conversion', 'pixel_oracle_pass': False}

class Decoder:
    def __init__(self, identity, binding):
        self.identity, self.binding = identity, binding
        self.total = None; self.ids = set(); self.observations = []; self.current = None
        self.active = None; self.index = 0; self.bytes = 0; self.chunks = 0; self.started = False

    def feed(self, row, restored):
        need(restored, 'artwork_before_restoration')
        need(row.get('physical_recreation_cleanup_started') == 'true', 'artwork_before_cleanup_attempt')
        need(row.get('physical_recreation_task_id') == str(self.binding['owned_task_id']), 'artwork_owner')
        phase = row['qa_phase']; kind = phase.removeprefix('major_ui_artwork_')
        need(phase in PHASES, 'artwork_phase')
        need({k for k in row if k.startswith('artwork_')} == COMMON | EXTRA[kind], 'artwork_field_set')
        need(row.get('artwork_wire_version') == VERSION, 'artwork_version')
        total = number(row, 'artwork_observations', 2, 1); obs = number(row, 'artwork_observation', total, 1)
        capture = boolean(row, 'artwork_capture_complete'); unchanged = boolean(row,'artwork_samples_unchanged')
        oid = row.get('artwork_observation_id')
        need(type(oid) is str and re.fullmatch(r'control-launcher-render-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}', oid), 'artwork_observation_id')
        if self.total is None: self.total = total
        need(total == self.total, 'observation_total_changed')
        if self.current is None:
            need(obs == len(self.observations)+1 and oid not in self.ids, 'observation_order_or_duplicate')
            self.current = dict(index=obs, id=oid, capture_complete=capture, samples_unchanged=unchanged, files={}, unavailable=[])
            self.ids.add(oid); self.index = 0
        c = self.current
        need((obs, oid, capture, unchanged) == (c['index'],c['id'],c['capture_complete'],c['samples_unchanged']), 'observation_common_changed')
        self.started = True
        if kind == 'observation_end':
            need(self.active is None and self.index == 10, 'observation_end_early')
            need(number(row,'artwork_expected_files',10) == 10 and number(row,'artwork_exported_files',10) == len(c['files']), 'observation_file_counts')
            complete = len(c['files']) == 10
            need(boolean(row,'artwork_transfer_complete') == complete, 'observation_complete_claim')
            c['transfer_complete'] = complete
            c['sample_qualification'] = {'metadata_and_nonmutation_verified': False, 'pixel_oracle_pass': False}
            if complete and capture and unchanged:
                c['sample_qualification'] = metadata_check(c['files'], self.binding)
            self.observations.append(c); self.current = None
            return
        need(self.index < 10 and row.get('artwork_file') == FILES[self.index], 'file_order_or_name')
        name = FILES[self.index]
        if kind == 'file_begin':
            need(self.active is None and row.get('artwork_encoding') == 'base64-chunks-v1', 'file_begin')
            length = number(row,'artwork_bytes',cap(name))
            if capture:
                need(length > 0 and (not name.endswith('.argb') or length == 36864), 'complete_capture_file_length')
            need(re.fullmatch('[0-9a-f]{64}',row.get('artwork_sha256','')), 'file_sha')
            need(self.bytes + length <= 1581056, 'total_bytes')
            self.bytes += length
            self.active = dict(length=length, sha=row['artwork_sha256'], parts=[], received=0)
        elif kind == 'file_chunk':
            a = self.active; need(a is not None, 'chunk_without_begin')
            need(number(row,'artwork_chunk_index',195) == len(a['parts']), 'chunk_order')
            n = number(row,'artwork_chunk_bytes',8192,1)
            need(n == min(8192,a['length']-a['received']), 'chunk_size')
            value = row.get('artwork_base64'); need(type(value) is str and len(value) <= 10924, 'base64_bound')
            raw = base64.b64decode(value, validate=True)
            need(len(raw) == n and base64.b64encode(raw).decode('ascii') == value, 'base64_canonical')
            self.chunks += 1; need(self.chunks <= 196,'total_chunks')
            a['parts'].append(raw); a['received'] += n
        elif kind == 'file_end':
            a = self.active; need(a is not None, 'end_without_begin')
            raw = b''.join(a['parts'])
            need(number(row,'artwork_bytes',cap(name)) == a['length'] == len(raw)
                 and row.get('artwork_sha256') == a['sha'] == digest(raw), 'file_length_or_digest')
            need(number(row,'artwork_chunks',196) == len(a['parts']) == (len(raw)+8191)//8192
                 and row.get('artwork_file_complete') == 'true', 'file_end_counts')
            c['files'][name] = raw; self.active = None; self.index += 1
        elif kind == 'file_unavailable':
            stage = row.get('artwork_error_stage')
            need(row.get('artwork_file_complete') == 'false' and stage in ('read','begin','chunk','end'), 'unavailable_shape')
            need(self.active is not None or stage in ('read','begin'), 'unavailable_without_begin')
            need(self.active is None or stage in ('begin','chunk','end'), 'unavailable_stage')
            need(re.fullmatch(r'[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*',row.get('artwork_error_class','')), 'unavailable_class')
            c['unavailable'].append({'file':name,'stage':stage,'exception_class':row['artwork_error_class'],
                                     'partial_bytes':b''.join(self.active['parts']) if self.active else b''})
            self.active = None; self.index += 1

    def finish(self):
        need(self.active is None and self.current is None, 'artwork_incomplete_stream')
        need(self.total is None or len(self.observations) == self.total, 'observations_missing')
        return self.observations

def inspect(stdout, stderr, terminal, binding, evaluator):
    """Evaluate diagnostic integrity independently of campaign success, without actions.

Failed JUnit/restoration remains visible in the unmodified campaign evaluator.
Any invalid framing/identity/loss invalidates decoded transport as well.
"""
    result = dict(schema='launcher-artwork-offline-v1', transport_valid=False,
                  campaign_acceptance=False, pixel_oracle_pass=False, present=False)
    try:
        need(len(stdout) <= 8*1024*1024, 'stdout_bound')
        identity = evaluator.expected_identity(binding)
        need(type(terminal) is dict and terminal.get('signal','missing') is None
             and type(terminal.get('exit_code')) is int and terminal['exit_code'] == 0, 'terminal_unknown_or_failed')
        for name, raw in [('stdout',stdout),('stderr',stderr)]:
            need(terminal.get(name+'_closed') is True and terminal.get(name+'_eof_observed') is True, name+'_eof')
            need(type(terminal.get(name+'_lost_bytes')) is int and terminal[name+'_lost_bytes'] == 0, name+'_loss')
            need(type(terminal.get(name+'_bytes')) is int and terminal[name+'_bytes'] == len(raw)
                 and terminal.get(name+'_sha256') == digest(raw), name+'_receipt')
        need(stderr == b'', 'stderr_nonempty')
        parsed = evaluator.frames(stdout)
        need(parsed[-1][0] == 'result' and parsed[-1][2] in ('-1','0'), 'unknown_instrument_terminal')
        d = Decoder(identity,binding); seqs = set(); restored = False; junit_ended = False; junit_started = False
        for kind, row, code in parsed:
            phase = row.get('qa_phase')
            if kind == 'result':
                need(phase is None and all(row.get(k)==v for k,v in identity.items()), 'final_identity')
                need(junit_started and junit_ended and row.get('physical_owned_task_id') == str(binding['owned_task_id'])
                     and row.get('physical_recreation_task_id') == str(binding['owned_task_id']), 'final_junit_or_task')
                continue
            if phase is None:
                need(not any(k.startswith(('artwork_','qa_','physical_')) for k in row), 'unphased_protocol')
                need(all(row.get(k)==v for k,v in {'class':evaluator.CLASS,'test':evaluator.METHOD,'current':'1','numtests':'1'}.items()), 'junit_selection')
                need(code in ('1','0','-1','-2','-3','-4'), 'junit_code')
                if code == '1':
                    need(not junit_started and not junit_ended, 'duplicate_junit_start')
                    junit_started = True
                else:
                    need(junit_started and not junit_ended, 'junit_end_order')
                    junit_ended = True
                continue
            need(phase in evaluator.NORMAL | evaluator.NEGATIVE | PHASES, 'unknown_phase')
            if phase not in evaluator.NEGATIVE:
                need(code == '0' and all(row.get(k)==v for k,v in identity.items()), 'phase_identity_or_code')
                need(not any(k in row for k in ('class','test','current','numtests','stream')), 'mixed_phase')
                seq = row.get('qa_sequence',''); need(re.fullmatch('[1-9][0-9]*',seq) and seq not in seqs,'phase_sequence')
                seqs.add(seq)
                for k in ('qa_uptime_ms','qa_elapsed_ms','qa_wall_ms'):
                    number(row,k,2**63-1)
                need(row.get('physical_display') == '0', 'phase_display')
            elif 'qa_sequence' in row:
                seq = row['qa_sequence']; need(re.fullmatch('[1-9][0-9]*',seq) and seq not in seqs, 'negative_sequence')
                seqs.add(seq)
            if phase in RESTORATION:
                need(not restored and not d.started and not junit_ended, 'restoration_order')
                need(all(row.get(k)==v for k,v in identity.items()), 'restoration_identity')
                restored = True
            if phase in PHASES:
                need(junit_started and not junit_ended, 'artwork_outside_junit')
                d.feed(row, restored)
            elif d.started:
                need(phase in evaluator.NEGATIVE, 'normal_phase_after_artwork')
            else:
                need(not any(k.startswith('artwork_') for k in row), 'artwork_fields_wrong_phase')
        observations = d.finish()
        result.update(transport_valid=True, present=d.started, observations=observations,
                      transfer_complete=bool(observations) and all(o['transfer_complete'] for o in observations))
    except (ValueError, TypeError, KeyError, OverflowError) as e:
        result['reason'] = str(e)
    return result

def public_result(report):
    """Raw payload stays in bounded private files, never JSON stdout/status."""
    result = {k:v for k,v in report.items() if k != 'observations'}
    result['observations'] = []
    for o in report.get('observations',[]):
        r = {k:v for k,v in o.items() if k not in ('files','unavailable')}
        r['files'] = [{'name':k,'bytes':len(v),'sha256':digest(v)} for k,v in o['files'].items()]
        r['unavailable'] = [{k:v for k,v in u.items() if k != 'partial_bytes'} | {'partial_bytes':len(u['partial_bytes'])} for u in o['unavailable']]
        result['observations'].append(r)
    return result

def persist(report, destination):
    """Only after full terminal/EOF verification; exclusive fixed numeric directories.

No producer path is opened locally. A write error preserves partial new output.
"""
    need(report.get('transport_valid') is True, 'invalid_transport_not_exported')
    p = Path(destination)
    need(p.is_absolute() and not any(x.is_symlink() for x in (p,*p.parents)), 'output_symlink')
    p.mkdir(mode=0o700,exist_ok=False)
    def write(path, raw):
        fd = os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
        try:
            remaining = memoryview(raw)
            while remaining:
                n = os.write(fd,remaining); need(type(n) is int and n>0,'write_progress'); remaining=remaining[n:]
            os.fsync(fd)
        finally: os.close(fd)
    for o in report.get('observations',[]):
        q = p/('observation-%02d'%o['index']); q.mkdir(mode=0o700)
        for name, raw in o['files'].items():
            need(name in FILES,'output_name');write(q/name,raw)
        if o['unavailable']:
            partial = q/'incomplete';partial.mkdir(mode=0o700)
            for u in o['unavailable']:
                need(u['file'] in FILES,'partial_name');write(partial/u['file'],u['partial_bytes'])
    write(p/'receipt.json',(json.dumps(public_result(report),indent=2,sort_keys=True)+'\n').encode())
    return public_result(report)
