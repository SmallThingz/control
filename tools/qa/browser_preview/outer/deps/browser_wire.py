"""Exact-case raw adapter only. Existing strict framing + typed receipt leaf, no device calls."""
import hashlib
import json
from pathlib import Path
import re
import types

SELECTION='dev.aicore.app.phone.qa.ControlPhysicalBrowserPreviewTest#publicExamplePageProducesVisibleTabBitmap'
CLASS,METHOD=SELECTION.split('#')
MODE='browser-public-preview'
CONTRACT='control-browser-public-preview-v1'
PACKAGE='app.smallthingz.control.uiqa.cloud'
LEAF_SHA='017fc467fbabfc7923cc521cf4c793f9ba96a7538ba449bd0b300668a4b572c6'  # Replaced with exact source hash in this source preparation, never artifact identity.
FRAMES_SHA='9f7a2eb032e4bef39766705c841bff334c5803f5c133184d3faaec4e9a5ea246'

def need(ok,why):
    if not ok:raise ValueError(why)

def sha(raw):return hashlib.sha256(raw).hexdigest()

def module(path,expected):
    raw=path.read_bytes();need(expected is not None and sha(raw)==expected,'source_dependency')
    m=types.ModuleType(path.stem);m.__file__=str(path);exec(compile(raw,str(path),'exec'),m.__dict__);return m

def expected_identity(binding):
    for path,expected in ((Path(__file__).parents[2]/'receipt_gate.py',LEAF_SHA),(Path(__file__).with_name('raw_frames.py'),FRAMES_SHA)):
        need(expected is not None and sha(path.read_bytes())==expected,'pre_dispatch_source_pin')
    for key,n in (('app_sha256',64),('test_sha256',64),('certificate_sha256',64),('source_revision',40),('library_revision',40)):
        need(type(binding.get(key)) is str and re.fullmatch('[0-9a-f]{'+str(n)+'}',binding[key]) is not None,'binding_'+key)
    need(binding['app_sha256']!=binding['test_sha256'],'different_pair')
    need(type(binding.get('target_uid')) is int and binding['target_uid']==11519,'target_uid')
    need(type(binding.get('owned_task_id')) is int and binding['owned_task_id']>0,'positive_owned_task')
    need(type(binding.get('admitted_existing_ime')) is str and re.fullmatch(r'[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+',binding['admitted_existing_ime']),'existing_ime')
    raw=binding.get('floating_reference');need(type(raw) is str and len(raw)<=4096,'floating')
    def pairs(items):
        out={}
        for k,v in items:need(k not in out,'duplicate_floating');out[k]=v
        return out
    f=json.loads(raw,object_pairs_hook=pairs)
    need(type(f) is dict and set(f)=={'version','nonce','reference_sha256','content_width_px','content_height_px','density_dpi','rotation','display_id'},'floating_fields')
    need(f['version']=='external-floating-fresh-v3','floating_version')
    for k,n in [('nonce',32),('reference_sha256',64)]:need(type(f[k]) is str and re.fullmatch('[0-9a-f]{'+str(n)+'}',f[k]),'floating_hex')
    for k in ['content_width_px','content_height_px','density_dpi','rotation','display_id']:need(type(f[k]) is int,'floating_integer')
    # This specific USB adapter retains the existing fixed helper. No CM/alternate geometry dispatch.
    need(tuple(f[k] for k in ['content_width_px','content_height_px','density_dpi','rotation','display_id'])==(1000,782,421,0,0),'usb_helper_profile')
    need(binding.get('geometry')=='1000x782@0','geometry_binding')
    return {'qa_contract':CONTRACT,'qa_selection':SELECTION,'qa_mode':MODE,'qa_target_package':PACKAGE,
        'qa_test_package':PACKAGE+'.test','qa_target_uid':str(binding['target_uid']),
        'verified_app_sha256':binding['app_sha256'],'verified_test_sha256':binding['test_sha256'],
        'verified_certificate_sha256':binding['certificate_sha256'],'operator_source_revision':binding['source_revision'],
        'operator_library_revision':binding['library_revision'],'controlqa_geometry':binding['geometry'],
        'admitted_existing_ime':binding['admitted_existing_ime'],'physical_window_contract':'external-floating-fresh-v3',
        'physical_floating_reference':raw,'physical_launch_scope':'external_new_task_fresh_instrumentation_process'}

INTS=set('''qa_sequence qa_uptime_ms qa_elapsed_ms qa_wall_ms physical_display physical_owned_task_id
physical_observed_task_id physical_observed_width_px physical_observed_height_px physical_observed_density_dpi
physical_observed_config_width_dp physical_observed_config_height_dp physical_observed_rotation physical_observed_display_id
physical_observed_window_flags browser_owned browser_task_id browser_created browser_destroyed browser_close_requests
browser_rejected browser_unowned_debt browser_preview_renderer_width browser_preview_renderer_height browser_preview_bitmap_width
browser_preview_bitmap_height browser_preview_task browser_preview_image_count browser_image_bytes browser_image_index browser_image_chunks'''.split())
BOOLS=set('''physical_observed_display_valid physical_observed_poisoned physical_observed_multi_window physical_observed_pip
physical_observed_numeric_windowing_mode_available physical_visual_scale_independently_verified physical_observed_modes_initialized
browser_ready_seen browser_cleanup_started browser_poisoned browser_close_returned browser_owner_complete
browser_preview_steps_complete browser_preview_visual_qualification browser_preview_keyboard_delivery browser_preview_secure_public_state
browser_preview_visual_callback browser_preview_bitmap_branch browser_preview_fallback browser_image_complete
physical_cleanup_complete physical_launch_contract_complete physical_ime_selection_unchanged'''.split())

def typed(v):
    out=dict(v)
    for k in INTS & v.keys():
        need(re.fullmatch(r'-?(?:0|[1-9][0-9]*)',v[k]) is not None,'integer_'+k);out[k]=int(v[k])
    for k in BOOLS & v.keys():
        need(v[k] in ('true','false'),'boolean_'+k);out[k]=v[k]=='true'
    return out

def evaluate(stdout,stderr,terminal,binding):
    result={'schema':'control-browser-public-preview-wire-v1','passed':False,'visual_qualification':False,
        'external_endpoint_accepted':False,'keyboard_delivery':False,'stdout_sha256':sha(stdout),'stderr_sha256':sha(stderr)}
    text=(stdout+b'\n'+stderr).decode('utf-8',errors='replace')
    result['negative_phases']=[p for p in re.findall(r'^INSTRUMENTATION_(?:STATUS|RESULT): qa_phase=([^\r\n]+)',text,re.M)
        if any(s in p.lower() for s in ('fail','reject','debt','unknown','required'))]
    try:
        identity=expected_identity(binding)
        need(terminal.get('signal','missing') is None and type(terminal.get('exit_code')) is int and terminal['exit_code']==0,'terminal')
        for channel,raw in [('stdout',stdout),('stderr',stderr)]:
            need(terminal.get(channel+'_eof_observed') is True and terminal.get(channel+'_closed') is True,'actual_both_eof')
            for suffix,expected in [('_lost_bytes',0),('_bytes',len(raw)),('_delivered_bytes',len(raw))]:
                need(type(terminal.get(channel+suffix)) is int and terminal[channel+suffix]==expected,'raw_count_'+channel+suffix)
            need(terminal.get(channel+'_sha256')==sha(raw)==terminal.get(channel+'_delivered_sha256')
                and terminal.get(channel+'_storage_complete') is True and terminal.get(channel+'_storage_errors')==[],'retained_raw_'+channel)
        need(stderr==b'','stderr_nonempty')
        need(not result['negative_phases'] and not any(s in text for s in ('INSTRUMENTATION_FAILED:','INSTRUMENTATION_ABORTED:','FAILURES!!!','Process crashed','shortMsg=','qa_failure_class=')),'negative_anywhere')
        framing=module(Path(__file__).with_name('raw_frames.py'),FRAMES_SHA)
        parsed=framing.frames(stdout)
        need(parsed[-1][0]=='result' and parsed[-1][2]=='-1','raw_result')
        rows=[];active=started=ended=False;case=False;final=None
        for kind,v,code in parsed:
            if kind=='result':
                need(ended and not active and case and 'qa_phase' not in v,'premature_result')
                summary=v.get('stream','')
                need(len(re.findall(r'^OK \(1 test\)\s*$',summary,re.M))==1 and not re.search(r'^OK \((?!1 test\))',summary,re.M),'named_junit_summary')
                final=typed(v);continue
            if 'qa_phase' not in v:
                need(not any(k.startswith(('qa_','physical_','browser_')) for k in v),'unphased_evidence')
                need(all(v.get(k)==e for k,e in {'class':CLASS,'test':METHOD,'numtests':'1','current':'1'}.items()),'junit_selection')
                if code=='1':
                    need(not started and not active and not ended and len(rows)==1 and rows[0]['qa_phase']=='physical_artifacts_verified','junit_start')
                    started=active=True
                elif code=='0':
                    need(active and not ended and case,'junit_end');active=False;ended=True
                else:need(False,'junit_failed_or_skipped')
                continue
            phase=v['qa_phase']
            need(code=='0' and not any(k in v for k in ('class','test','current','numtests','stream')),'phase_code_or_mixed')
            if phase=='physical_artifacts_verified':need(not rows and not started,'artifacts_first')
            else:need(active and not ended and not case,'phase_outside_case')
            if phase=='browser_preview_case_result':case=True
            for k in ('qa_uptime_ms','qa_elapsed_ms','qa_wall_ms'):need(re.fullmatch('[0-9]+',v.get(k,'')) is not None,'clock_shape')
            need(v.get('physical_display')=='0','physical_display')
            rows.append(typed(v))
        need(started and ended and final is not None,'complete_junit')
        need(final.get('browser_task_id')==binding['owned_task_id'],'dispatcher_task_join')
        gate=module(Path(__file__).parents[2]/'receipt_gate.py',LEAF_SHA)
        verified=gate.verify(rows,final,identity,terminal_success=True,stdout_eof=True,stderr_eof=True,junit_one_pass=True)
        result.update(passed=True,structural_case_complete=True,images={k:{'bytes':len(v),'sha256':sha(v)} for k,v in verified['images'].items()},_images=verified['images'])
    except Exception as error:result['reason']=type(error).__name__+':'+str(error)
    return result
