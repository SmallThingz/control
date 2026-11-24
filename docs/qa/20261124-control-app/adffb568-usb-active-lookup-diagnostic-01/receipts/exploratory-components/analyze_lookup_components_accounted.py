"""Read the existing USB export in place; descriptive components only, no verdict."""
import bisect
import collections
import hashlib
import json
import math
from pathlib import Path

ROOT = Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-lookup-diagnostic-01/export-inspection-01/control-perf-export-kqld3xdm')
EXPECTED = {
    'records.jsonl': '42bf3a6f887c73f6f7332dfb2f43fa8d95218480e29feaacf8066932d178de8d',
    'summary.json': '77e17c8bc9210d7d8de055713107f706fd82da591ffec69ac3ffc45d3a608b23',
    'workload.json': '7f6b6ce5c0482f2b131e6a7ddde87986235200b2ce1003a3dc8357c368681b58',
    'retrieval.json': '408ba17e84ee86ed4f2123c415a38905b0c72828b49b891642a738c33009f4bf',
}
raw = {n: (ROOT / n).read_bytes() for n in EXPECTED}
assert all(hashlib.sha256(raw[n]).hexdigest() == h for n, h in EXPECTED.items())
rows = [json.loads(line) for line in raw['records.jsonl'].splitlines()]
summary = json.loads(raw['summary.json'])
metrics = ['unknown_delay_ns', 'input_handling_ns', 'animation_ns',
           'layout_measure_ns', 'draw_ns', 'sync_ns', 'command_issue_ns',
           'swap_buffers_ns', 'gpu_ns', 'total_duration_ns', 'deadline_ns']
stages = metrics[:9]

def distribution(values):
    if not values:
        return {'n': 0}
    ordered = sorted(values)
    def q(p):
        return ordered[max(0, math.ceil(p * len(ordered)) - 1)] / 1e6
    return dict(n=len(values), min_ms=ordered[0]/1e6, p50_ms=q(.5),
                p95_ms=q(.95), p99_ms=q(.99), max_ms=ordered[-1]/1e6)

def over(frame):
    m = frame['metrics']
    return m['total_duration_ns'] - m['deadline_ns']

def frames_stats(frames):
    missed = [f for f in frames if over(f) > 0]
    return dict(frames=len(frames), missed=len(missed),
                overrun=distribution([over(f) for f in frames]),
                unknown_delay=distribution([f['metrics']['unknown_delay_ns'] for f in frames]),
                gpu=distribution([f['metrics']['gpu_ns'] for f in frames]))

out = {
    'schema': 'control-usb-frame-components-diagnostic-v1',
    'source_root': str(ROOT),
    'inputs': {n: dict(sha256=EXPECTED[n], bytes=len(raw[n])) for n in EXPECTED},
    'method': {
        'quantiles': 'nearest rank ceil(p*n)-1, same as unchanged analyzer',
        'frame_population': 'all frames retained; first_draw_frame nonzero separately counted; active distributions use first_draw_frame==0',
        'event_correlation': 'run-local interval at intended_vsync + unknown_delay (HandleInputStart per reviewed API); action<=t<draw then draw<=t<next_action; not causal ownership',
        'snapshot_overlap': 'positive intersection of [intended_vsync, intended_vsync+unknown_delay) and [sample_start_ns,sample_end_ns)',
        'components': 'durations may overlap; not summed into total; p95 components are different frames',
        'limitations': ['FrameMetrics does not distinguish running/blocking/descheduling within unknown delay',
                        'action/draw_state are observer main-thread markers, not presentation',
                        'same-process instrumentation and PSS overhead are included; no attribution to app alone',
                        'no performance acceptance, trace or device action'],
    },
    'counts': dict(collections.Counter(r['type'] for r in rows)),
    'runs': [],
}
for run in summary['runs']:
    rid = run['id']
    all_frames = [r for r in rows if r['type'] == 'frame' and r['run_id'] == rid]
    frames = [f for f in all_frames if f['metrics']['first_draw_frame'] == 0]
    missed = [f for f in frames if over(f) > 0]
    item = dict(id=rid, label=run['label'], all_frames=len(all_frames),
                first_draw_frames=len(all_frames)-len(frames), **frames_stats(frames),
                wall_seconds=(run['end_ns']-run['start_ns'])/1e9,
                process_cpu_ms=run['cpu_end_ms']-run['cpu_start_ms'])
    item['components'] = {k: dict(all=distribution([f['metrics'][k] for f in frames]),
                                 missed=distribution([f['metrics'][k] for f in missed]))
                          for k in metrics}
    item['vsync_minus_intended'] = distribution([f['metrics']['vsync_ns']-f['metrics']['intended_vsync_ns'] for f in frames])
    item['callback_minus_intended'] = distribution([f['at_ns']-f['metrics']['intended_vsync_ns'] for f in frames])
    item['missed_unknown_delay_gt_half_total'] = sum(f['metrics']['unknown_delay_ns']*2 > f['metrics']['total_duration_ns'] for f in missed)
    item['missed_gpu_gt_deadline'] = sum(f['metrics']['gpu_ns'] > f['metrics']['deadline_ns'] for f in missed)
    item['missed_largest_reported_component'] = dict(collections.Counter(max(stages, key=lambda k: f['metrics'][k]) for f in missed))
    item['deadline_top_frequencies'] = collections.Counter(f['metrics']['deadline_ns'] for f in frames).most_common(5)
    events = sorted([r for r in rows if r['type']=='event' and r['run_id']==rid], key=lambda r:r['at_ns'])
    actions = [e for e in events if e['label'].endswith('.action')]
    ends = {e['label'][:-11]: e['at_ns'] for e in events if e['label'].endswith('.draw_state')}
    assert len(ends) == sum(e['label'].endswith('.draw_state') for e in events)
    windows = []
    latency = collections.defaultdict(list)
    for action in actions:
        base = action['label'][:-7]
        assert base in ends and ends[base] >= action['at_ns']
        family = base.rsplit('.',1)[0]
        windows.append((action['at_ns'],ends[base],family,base))
        latency[family].append(ends[base]-action['at_ns'])
    assert all(a[1] <= b[0] for a,b in zip(windows,windows[1:]))
    item['action_to_draw_state'] = {k: distribution(v) for k,v in latency.items()}
    snapshots = [r for r in rows if r['type']=='snapshot' and r['run_id']==rid]
    item['snapshot_duration'] = distribution([r['sample_end_ns']-r['sample_start_ns'] for r in snapshots])
    starts = [w[0] for w in windows]
    groups = collections.defaultdict(list)
    overlaps = []
    tags = {}
    for f in frames:
        m = f['metrics']; t0 = m['intended_vsync_ns']; t1 = t0+m['unknown_delay_ns']
        i = bisect.bisect_right(starts,t1)-1
        if i < 0:
            tag = 'before_first_action'; marker = None
        else:
            start,end,family,base = windows[i]
            tag = ('action_to_draw.' if t1 < end else 'after_draw.')+family
            marker = base
        groups[tag].append(f)
        overlap = [s['label'] for s in snapshots if max(t0,s['sample_start_ns']) < min(t1,s['sample_end_ns'])]
        if overlap: overlaps.append(f)
        tags[id(f)] = dict(interval=tag,preceding_action=marker,snapshot_unknown_overlap=overlap)
    assert sum(len(v) for v in groups.values()) == len(frames)
    item['handle_input_start_intervals'] = {k: frames_stats(v) for k,v in sorted(groups.items())}
    item['unknown_delay_overlaps_snapshot'] = frames_stats(overlaps)
    item['top_overrun_frames'] = [
        dict(vsync_id=f['metrics']['vsync_id'], overrun_ms=over(f)/1e6,
             intended_relative_run_ms=(f['metrics']['intended_vsync_ns']-run['start_ns'])/1e6,
             metrics_ms={k:f['metrics'][k]/1e6 for k in metrics},
             **tags[id(f)]) for f in sorted(frames,key=over,reverse=True)[:5]]
    out['runs'].append(item)
# Preserve every raw frame, including records outside declared workload blocks.
declared_ids = {r['id'] for r in summary['runs']}
outside = [r for r in rows if r['type']=='frame' and r['run_id'] not in declared_ids]
out['outside_declared_runs'] = outside
out['global_frame_accounting'] = dict(
    declared_run_frames=sum(r['all_frames'] for r in out['runs']),
    outside_declared_runs=len(outside), raw_frames=out['counts']['frame'],
    original_all_frames_in_runs_assertion=sum(r['all_frames'] for r in out['runs']) == out['counts']['frame'])
assert sum(r['all_frames'] for r in out['runs']) + len(outside) == out['counts']['frame'] == 2793
assert all(hashlib.sha256((ROOT/n).read_bytes()).hexdigest()==h for n,h in EXPECTED.items())
out['inputs_unchanged_after_analysis'] = True
print(json.dumps(out,sort_keys=True,indent=2,allow_nan=False))
