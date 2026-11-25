from pathlib import Path
from collections import Counter, defaultdict
from decimal import Decimal
import json, hashlib
O=Path(__file__).parent
A=json.loads((O/'02-rows.json').read_text())
V=json.loads((O/'rows.json').read_text())
I=json.loads((O/'inputs.json').read_text())
S={s['id']:s for s in A['slices']}
AR=defaultdict(list)
for a in A['args']: AR[a['set']].append(a)
def val(s,key):
    rows=[a for a in AR[s['arg_set_id']] if a['key']==key]
    if len(rows)!=1:return None
    a=rows[0]
    return a['int'] if a['int'] is not None else a['str']
def key(s):
    return (s['upid'],val(s,'Layer name'),val(s,'Surface frame token'))
def states(lo,hi,utid):
    c=Counter();raw=[]
    for r in A['states']:
        if r['utid']!=utid: continue
        if r['dur']<0:
            if r['ts']<hi:raw.append({'row_id':r['id'],'unfinished':True,'ts':r['ts']})
            continue
        d=max(0,min(hi,r['ts']+r['dur'])-max(lo,r['ts']))
        if d:
            c[r['state']]+=d
            raw.append({'row_id':r['id'],'clipped_ns':d})
    known=sum(c.values())
    assert 0<=known<=hi-lo
    return {'start_ns':lo,'end_ns':hi,'duration_ns':hi-lo,'state_ns':dict(c),'uncovered_ns':hi-lo-known,'rows':raw}
expected=defaultdict(list);actual=[]
for s in A['slices']:
    if s['upid']==127 and s['type']=='android_expected_frame_timeline':expected[key(s)].append(s)
    if s['upid']==127 and s['type']=='android_actual_frame_timeline':actual.append(s)
actual.sort(key=lambda s:(s['ts'],s['id']))
frames=[]
for s in actual:
    k=key(s);es=expected.get(k,[]);matched=len(es)==1 and all(v is not None for v in k)
    frames.append({'actual':s,'args':AR[s['arg_set_id']],'expected_rows':es,
      'exact_single_expected':matched,
      'start_lateness_ns':s['ts']-es[0]['ts'] if matched else None,
      'end_minus_expected_end_ns':s['ts']+s['dur']-es[0]['ts']-es[0]['dur'] if matched and s['dur']>=0 else None})
(O/'app-frame-rows.json').write_text(json.dumps(frames,indent=2)+'\n')
rows=[]
chosen=[(22,129),(3001,3056),(11122,11220),(14164,14219)]
for i,(eventid,frameid) in zip(I,chosen):
    lo=int(Decimal(i['uptime_before'].split()[0])*10**9)
    hi=int(Decimal(i['uptime_after'].split()[0])*10**9)+10**7
    end=hi+500000000
    event,frame=S[eventid],S[frameid]
    assert lo<=event['ts']<hi and event['ts']+event['dur']<=frame['ts']<end
    token=int(frame['name'].split()[-1])
    ft=[r for r in frames if val(r['actual'],'Surface frame token')==token]
    assert len(ft)==1
    own=[s for s in actual if lo<=s['ts']<end]
    relevant=[s for s in A['slices'] if s['utid']==370 and frame['ts']<=s['ts'] and s['ts']+s['dur']<=frame['ts']+frame['dur'] and s['name'] in ('measure','layout','draw-VRI[PhoneActivity]','Record View#draw()')]
    rows.append({'name':i['name'],'input_bracket_ns':[lo,hi],'analytical_window_ns':[lo,end],
      'all_input_delivery_rows':[s for s in A['slices'] if s['utid']==370 and lo<=s['ts']<hi and s['name'].startswith('deliverInputEvent')],
      'selected_navigation_handler':event,'first_following_doframe':frame,
      'input_to_first_frame_start':states(event['ts'],frame['ts'],370),
      'handler_states':states(event['ts'],event['ts']+event['dur'],370),
      'post_handler_gap_states':states(event['ts']+event['dur'],frame['ts'],370),
      'doframe_states':states(frame['ts'],frame['ts']+frame['dur'],370),
      'first_doframe_children':relevant,
      'first_surface_frame':ft[0],
      'renderthread_first_frame':[{'slice':s,'states':states(s['ts'],s['ts']+s['dur'],412)} for s in A['slices'] if s['utid']==412 and s['name']=='DrawFrames '+str(token)],
      'main_window_states':states(lo,end,370),'render_window_states':states(lo,end,412),
      'actual_surface_ids':[s['id'] for s in own],
      'jank_types':dict(Counter(val(s,'Jank type') for s in own)),
      'present_types':dict(Counter(val(s,'Present type') for s in own))})
covered=[n for r in rows for n in r['actual_surface_ids']]
assert len(covered)==len(set(covered))
outside=[s['id'] for s in actual if s['id'] not in covered]
unknown=[s['id'] for s in A['slices'] if s['dur']<0]
B=O.parent.parent
trace=B/'native-cpu-753-normal-trace-v5-01/export/trace.pftrace'
processor=B.parent/'perfetto-v49/trace_processor_shell'
def desc(p):
    with p.open('rb') as f:sha=hashlib.file_digest(f,'sha256').hexdigest()
    return {'path':str(p),'bytes':p.stat().st_size,'sha256':sha}
td=desc(trace);pd=desc(processor)
assert td['sha256']=='2cf7ae6c604327f35c687b0a098b16a02d8c3d41e1c35e5b38a29403362c5d68'
assert pd['sha256']=='6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b'
out={'schema':'control-short-navigation-raw-analysis-v1','acceptance':False,'trace':td,'processor':pd,
 'target_source':'7530138778fd37429fe5d9f00834b32426edfd2e','target_apk_sha256':'d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f',
 'root_reported_boot_id':'0fb741cc-14ad-4b55-983b-835b55278692','trace_clock_id':6,'processes':V['process'],
 'rows_retained':{k:len(v) for k,v in A.items()},'input_windows':rows,
 'all_app_actual_frames':len(actual),'all_app_expected_frames':sum(map(len,expected.values())),
 'all_actual_exact_single_expected':sum(r['exact_single_expected'] for r in frames),
 'app_frames_outside_selected_windows':outside,'unfinished_selected_slices':unknown,
 'nonzero_error_or_loss_stats':[r for r in A['loss'] if r['value']],
 'limits':['Four ordinary inputs, not a paired comparison, performance acceptance or original workload replacement.',
 'Input bracket uses /proc/uptime 10ms truncation; after endpoint includes +10ms uncertainty. 500ms analysis extension is declared, not exact visual-completion timing.',
 'Input-to-following-frame relation is temporal; no input-to-surface causal token claim.',
 'Exact app PID/UID/birth match root receipt; machine_id null; boot identity is external root provenance, not a trace boot-ID field.',
 'Exact app-process FrameTimeline layer is retained; independent window-to-layer generation proof not supplied.',
 'All raw selected rows retained, including incomplete states/slices, duplicate arguments and frames outside windows. No nearest-token selection.',
 'S is sleeping, not proof of harmful blocking; R and R+ are separately retained; missing/unfinished state durations remain uncovered.',
 'Nested trace slices are inclusive and must not be summed as independent work.',
 'Trace names do not resolve Java render/provider callbacks; no marker-patch timing attribution.',
 'Configuration warnings no_flush/DISCARD remain; zero observed runtime loss counters is not completeness proof.', 'Native userspace sampling was active in this trace; overhead differs from prior ordinary-only captures.', 'First Settings outer doFrame has explicit nested resynchronization; outer exact Surface token retained without substituting the nested resync token.']}
(O/'summary.json').write_text(json.dumps(out,indent=2)+'\n')
print(json.dumps({'summary':desc(O/'summary.json'),'frames':desc(O/'app-frame-rows.json'),'all_frames':len(actual),'outside':outside,'unique_expected':out['all_actual_exact_single_expected'],'unfinished_slices':unknown,'brief':[{'name':r['name'],'critical':r['input_to_first_frame_start']['state_ns'],'critical_ns':r['input_to_first_frame_start']['duration_ns'],'frame_jank':r['jank_types'],'first_start_late_ns':r['first_surface_frame']['start_lateness_ns']} for r in rows]}))
