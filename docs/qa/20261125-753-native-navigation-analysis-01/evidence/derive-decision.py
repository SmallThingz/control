from pathlib import Path
import json,hashlib,ast,collections
O=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/native-cpu-753-normal-trace-v5-01/planck-native-analysis-01')
A=json.loads((O/'02-rows.json').read_text());summary=json.loads((O/'summary.json').read_text())
states_ast=next(n for n in ast.parse((O/'summarize_retained.py').read_text()).body if isinstance(n,ast.FunctionDef) and n.name=='states')
ns={'A':A,'Counter':collections.Counter};exec(compile(ast.Module(body=[states_ast],type_ignores=[]),'<unchanged_states>','exec'),ns);states=ns['states']
ms=lambda d:{k:v/1e6 for k,v in d.items()}
brief=[]
residual=[]
for r in summary['input_windows']:
 f=r['first_surface_frame'];event=r['selected_navigation_handler'];frame=r['first_following_doframe']
 brief.append({'name':r['name'],'handler_ms':event['dur']/1e6,'handler_states_ms':ms(r['handler_states']['state_ns']),'critical_ms':r['input_to_first_frame_start']['duration_ns']/1e6,'critical_states_ms':ms(r['input_to_first_frame_start']['state_ns']),'critical_unknown_ms':r['input_to_first_frame_start']['uncovered_ns']/1e6,'posthandler_ms':r['post_handler_gap_states']['duration_ns']/1e6,'posthandler_states_ms':ms(r['post_handler_gap_states']['state_ns']),'first_doframe_ms':frame['dur']/1e6,'doframe_states_ms':ms(r['doframe_states']['state_ns']),'first_measure_layout_ms':sum(s['dur'] for s in r['first_doframe_children'] if s['name'] in ('measure','layout'))/1e6,'first_draw_ms':sum(s['dur'] for s in r['first_doframe_children'] if s['name']=='draw-VRI[PhoneActivity]')/1e6,'first_start_late_ms':f['start_lateness_ns']/1e6,'first_end_overrun_ms':f['end_minus_expected_end_ns']/1e6,'window_jank':r['jank_types'],'frames':len(r['actual_surface_ids']),'main_window_states_ms':ms(r['main_window_states']['state_ns']),'main_uncovered_ms':r['main_window_states']['uncovered_ns']/1e6,'render_window_states_ms':ms(r['render_window_states']['state_ns']),'render_uncovered_ms':r['render_window_states']['uncovered_ns']/1e6,'first_rt':[{ 'slice':x['slice'],'states_ms':ms(x['states']['state_ns']),'unknown_ms':x['states']['uncovered_ns']/1e6} for x in r['renderthread_first_frame']]})
 lo,hi=r['analytical_window_ns']
 selected=[s for s in A['slices'] if s['utid'] in (370,412) and lo<=s['ts']<hi and (s['name'] in ['flush commands','syncFrameState','syncAndDrawFrame','nSyncAndDrawFrame','DrawFrame','DrawFrameTask','dequeueBuffer','queueBuffer'] or (s['utid']==370 and s['parent']==event['id']))]
 residual.append({'name':r['name'],'selected_rows':[{'slice':s,'states':states(s['ts'],s['ts']+s['dur'],s['utid'])} for s in selected if s['dur']>=0]})
out={'acceptance':False,'comparison':'753/7e with native sampler active; two observations per direction, not equivalent overhead to prior ordinary-only traces or isolated patch causality','summary_sha256':hashlib.sha256((O/'summary.json').read_bytes()).hexdigest(),'total_frames':summary['all_app_actual_frames'],'matched':summary['all_actual_exact_single_expected'],'outside':summary['app_frames_outside_selected_windows'],'unfinished':summary['unfinished_selected_slices'],'brief':brief}
(O/'decision-brief.json').write_text(json.dumps(out,indent=2)+'\n');(O/'residual-rows.json').write_text(json.dumps(residual,indent=2)+'\n')
print(json.dumps(out));print('RESIDUAL',json.dumps([{'name':r['name'],'rows':[{'id':x['slice']['id'],'name':x['slice']['name'],'ms':x['slice']['dur']/1e6,'states_ms':ms(x['states']['state_ns'])} for x in r['selected_rows']]} for r in residual]))
