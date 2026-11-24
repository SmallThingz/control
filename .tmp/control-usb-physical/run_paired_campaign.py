"""One pre-registered USB paired-campaign slot; root alone installs and admits."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import time
import types

APP='f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
SOURCE='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
ENGINE='f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6'
READER='6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71'
ADAPTER='f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad'
QA='app.smallthingz.control.uiqa.cloud'
CLASS='dev.aicore.app.phone.qa.ControlPhysicalPerfTest'
MODE='perf-active'
CONTRACT='control-physical-perf-v2'
GEOMETRY='1000x1600@0'
PURPOSE='usb-paired-campaign-slot'
PROFILE_SCHEMA='control-usb-paired-slot-profile-v1'
ADMISSION_SCHEMA='control-usb-paired-slot-admission-v1'
OBSERVER='a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6'
OBSERVER_PROFILE='20da871436c9941e5e9d7678c68aa65d065b48481b13908dd6f1e729d9f32f61'
HELPER='8ad24562bf0d4c66a221744b9f6670f56003989783ff20ec0bc580cf32401284'
RUNNER=QA+'.test/dev.aicore.app.phone.qa.ControlPhysicalRunner'
WINDOW='external-floating-fresh-v4'
DIMENSIONS=dict(content_width_px=1000,content_height_px=1600,density_dpi=421,rotation=0,display_id=0)
RECT=[40,300,1040,1900]
BASELINE=dict(app_sha256='eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79',source_revision='058abc651e8f94963518fcfb81737105f26b9cac',library_revision='2ad480784da8e6a7724d1081d09b28a095fd9783')
ORDER='control-usb-full-first-v1'
MANIFEST_SCHEMA='control-usb-paired-campaign-v1'
PROTOCOL={'workload_document':'73fca8dfc6718641a88d6fed2d435c0d4b9119ab64dc9fd3f93fad6b5e723bc4','collector_source':'1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e','active_cpu_interpretation':'dd98f7f5c6634f53de2e3b6c9e4ba165c0fa41a84ffc2a794b83c1d1c93286c3'}

def need(value,reason):
    if not value: raise ValueError(reason)

def digest(raw): return hashlib.sha256(raw).hexdigest()

def module(path,expected):
    need(path.is_absolute() and '..' not in path.parts and not any(p.is_symlink() for p in (path,*path.parents)), 'module_path')
    raw=path.read_bytes();need(digest(raw)==expected,'module_hash')
    result=types.ModuleType(path.stem);result.__file__=str(path)
    exec(compile(raw,str(path),'exec'),result.__dict__);return result

def schedule():
    roles=('baseline','candidate','candidate','baseline','baseline','candidate','candidate','baseline','baseline','candidate','candidate','baseline')
    return [dict(sequence=i,mode='perf-record' if i<2 else 'perf-active',pair_index=0 if i<2 else (i-2)//2,role=role) for i,role in enumerate(roles)]

def private_json(e,adapter,path):
    _,sha=e.load_private(path);raw=path.read_bytes()
    need(digest(raw)==sha,'private_input_changed')
    return adapter.strict_json(raw),sha

def artifact(e,adapter,root,spec):
    need(isinstance(spec,dict) and set(spec)=={'path','sha256'},'artifact_descriptor')
    path=Path(spec['path'])
    need(path.parts and not path.is_absolute() and '..' not in path.parts,'relative_artifact_path')
    path=root/path;e.no_symlinks(path)
    need(path.is_file() and re.fullmatch('[0-9a-f]{64}',spec['sha256']),'artifact_identity')
    raw=path.read_bytes();need(digest(raw)==spec['sha256'],'artifact_hash')
    return path,raw

def slot_profile(manifest,slot):
    build=manifest['builds'][slot['role']]
    return dict(schema=PROFILE_SCHEMA,purpose=PURPOSE,mode=slot['mode'],role=slot['role'],
                **{k:build[k] for k in BASELINE},observer_sha256=OBSERVER,helper_sha256=HELPER,
                helper_device_path='/data/local/tmp/control-usb-physical-e4-20261124/control-floating-launch-usb.jar',
                helper_class='ControlFloatingLaunch',window_contract=WINDOW,dimensions=dict(DIMENSIONS),launch_rect=list(RECT))

def slot_binding(manifest_sha,slot):
    return dict(manifest_sha256=manifest_sha,campaign_order=ORDER,**slot)

def prepare(args,e,adapter):
    """Host-only authorization/proof/order validation. No phone I/O or writes."""
    manifest,msha=private_json(e,adapter,args.manifest)
    need(msha==args.manifest_sha256 and manifest.get('schema')==MANIFEST_SCHEMA,'manifest_binding')
    need(set(manifest)=={'schema','campaign_id','campaign_order','campaign_order_registration','evidence_root','campaign_dir','purpose','floating_window_contract','intended_geometry','observer_profile','observer_sha256','helper_sha256','builds','proofs','protocol','fit','slots'},'manifest_fields')
    need(re.fullmatch('[A-Za-z0-9][A-Za-z0-9_.-]{0,95}',manifest['campaign_id']),'campaign_id')
    need(manifest['purpose']==PURPOSE and manifest['campaign_order']==ORDER,'campaign_purpose_or_order')
    need(manifest['floating_window_contract']==WINDOW and manifest['intended_geometry']==GEOMETRY and manifest['observer_sha256']==OBSERVER and manifest['helper_sha256']==HELPER,'campaign_artifacts_or_geometry')
    root=Path(manifest['evidence_root']);e.no_symlinks(root)
    e.private_directory(args.campaign_dir)
    need(str(args.campaign_dir)==manifest['campaign_dir'],'campaign_directory_binding')
    def read(spec):return adapter.strict_json(artifact(e,adapter,root,spec)[1])
    registration=read(manifest['campaign_order_registration'])
    need(registration.get('schema')=='control-usb-campaign-order-registration-v1' and registration.get('campaign_order')==ORDER and registration.get('slots')==schedule(),'schedule_registration')
    need(manifest['observer_profile']['sha256']==OBSERVER_PROFILE,'observer_profile_identity')
    artifact(e,adapter,root,manifest['observer_profile'])
    need(set(manifest['protocol'])==set(PROTOCOL),'protocol_fields')
    for key,sha in PROTOCOL.items():
        need(manifest['protocol'][key]['sha256']==sha,'protocol_changed');artifact(e,adapter,root,manifest['protocol'][key])
    need(set(manifest['builds'])=={'baseline','candidate'},'build_roles')
    for role,build in manifest['builds'].items():
        need(set(build)==set(BASELINE)|{'approved','provenance','link_proof'} and build['approved'] is True,'build_not_approved')
        for key,size in (('app_sha256',64),('source_revision',40),('library_revision',40)):
            need(isinstance(build[key],str) and re.fullmatch('[0-9a-f]{%d}'%size,build[key]),'build_identity')
        if role=='baseline':need(all(build[k]==v for k,v in BASELINE.items()),'baseline_changed')
        artifact(e,adapter,root,build['provenance'])
        link=read(build['link_proof'])
        need(link['app_sha256']==build['app_sha256'] and link['test_sha256']==OBSERVER and link['passed'] is True and all(link[k]==[] for k in ('missing_types','missing_methods','missing_fields')),'exact_link_proof')
    need(manifest['builds']['candidate']['app_sha256']!=BASELINE['app_sha256'],'same_app_arms')
    need(set(manifest['proofs'])=={'original_symbols','binder'},'proof_fields')
    for key in ('original_symbols','binder'):
        proof=read(manifest['proofs'][key])
        need(proof['status']=='accepted_offline_artifact_identity' and proof['offline_artifact_identity_accepted'] is True and proof['observer']['sha256']==OBSERVER and proof['source_commit']==manifest['builds']['candidate']['source_revision'],'symbol_proof_status_or_source')
        need(all(proof['apps'][role]['sha256']==manifest['builds'][role]['app_sha256'] for role in manifest['builds']),'symbol_proof_app_pair')
        if key=='binder':need(proof['mapping_identity_and_original_member_signatures'] is True and proof['test_sha256']==OBSERVER and proof['candidate_sha256']==manifest['builds']['candidate']['app_sha256'] and proof['baseline_sha256']==BASELINE['app_sha256'],'binder_proof')
    slots=manifest['slots'];need(isinstance(slots,list) and len(slots)==12,'slot_count')
    for slot,planned in zip(slots,schedule()):
        need(set(slot)==set(planned)|{'attempt_id','nonce'} and all(type(slot[k]) is type(v) and slot[k]==v for k,v in planned.items()),'slot_order')
        need(slot['attempt_id']=='slot-%02d-%s'%(slot['sequence'],'A' if slot['role']=='baseline' else 'B'),'slot_attempt_id')
        need(isinstance(slot['nonce'],str) and re.fullmatch('[0-9a-f]{32}',slot['nonce']),'slot_nonce')
    need(len({s['nonce'] for s in slots})==12,'reused_nonce')
    need(type(args.slot) is int and 0<=args.slot<12,'slot_index');slot=slots[args.slot]
    start,ssha=private_json(e,adapter,args.start_authorization)
    need(start.get('schema')=='control-usb-paired-start-v1' and start.get('allowed') is True,'start_not_authorized')
    need(start['manifest_sha256']==msha and start['driver_sha256']==digest(Path(__file__).read_bytes()) and start['campaign_order']==ORDER and start['campaign_dir']==str(args.campaign_dir),'start_bindings')
    need(start['strict_gates_unchanged'] is True and start['candidate_absolute_gates_reviewed_pass'] is True,'start_readiness')
    artifact(e,adapter,root,start['candidate_readiness_review'])
    fit_path,fit_raw=artifact(e,adapter,root,manifest['fit'])
    need(args.fit==fit_path,'fit_binding')
    fit,fsha=private_json(e,adapter,args.fit);need(fsha==digest(fit_raw),'fit_changed')
    ad,asha=private_json(e,adapter,args.admission)
    need(ad.get('schema')==ADMISSION_SCHEMA and ad.get('allowed') is True,'admission')
    need(ad['manifest_sha256']==msha and ad['start_authorization_sha256']==ssha and ad['slot']==slot and ad['nonce']==slot['nonce'],'slot_admission_binding')
    for key in ('target_uid','observer_uid'):need(type(ad[key]) is int and ad[key]>0,'admitted_uid')
    need(ad['target_uid']!=ad['observer_uid'],'admitted_uid_overlap')
    need({p.name for p in args.campaign_dir.iterdir()}=={s['attempt_id'] for s in slots[:args.slot]},'campaign_prefix_or_replay')
    need(isinstance(ad['prior_reviews'],list) and len(ad['prior_reviews'])==args.slot,'prior_review_count')
    for previous,spec in zip(slots[:args.slot],ad['prior_reviews']):
        directory=args.campaign_dir/previous['attempt_id'];e.private_directory(directory)
        review_path,review_raw=artifact(e,adapter,root,spec)
        need(review_path==directory/'slot-review.json','prior_review_path')
        review=adapter.strict_json(review_raw);binding=slot_binding(msha,previous)
        need(review.get('schema')=='control-usb-paired-slot-review-v1' and review.get('allowed') is True and review['binding']==binding and review['strict_slot_checks_passed'] is True,'prior_slot_not_accepted')
        terminal,tsha=private_json(e,adapter,directory/'terminal.json')
        need(review['terminal_sha256']==tsha and terminal['campaign_slot']==binding and terminal['exit_code']==0 and terminal['outcome']=='known_shell_exit' and terminal['launch_consumed'] is True and terminal['errors']==[],'prior_terminal')
        for name in ('stdout','stderr'):
            path=directory/('instrument.'+name);e.no_symlinks(path);raw=path.read_bytes()
            need(digest(raw)==terminal[name+'_sha256']==review[name+'_sha256'],'prior_raw_hash')
        artifact(e,adapter,root,review['strict_analysis'])
    args.attempt_dir=args.campaign_dir/slot['attempt_id']
    return dict(profile=slot_profile(manifest,slot),slot=slot,binding=slot_binding(msha,slot),
                fresh_inputs=[(args.manifest,msha),(args.start_authorization,ssha)],manifest=manifest,
                admission=ad,admission_sha256=asha,fit=fit,fit_sha256=fsha)

def interface(profile,fit_sha,ime,nonce):
    need(re.fullmatch('[0-9a-f]{32}',nonce),'nonce')
    need(profile['schema']==PROFILE_SCHEMA,'profile_schema')
    need(profile.get('purpose')==PURPOSE and profile.get('mode') in ('perf-record','perf-active'),'campaign_purpose_or_mode')
    need(set(profile)=={'schema','purpose','mode','role','app_sha256','source_revision','library_revision','observer_sha256','helper_sha256','helper_device_path','helper_class','window_contract','dimensions','launch_rect'},'profile_fields')
    need(profile['role'] in ('baseline','candidate'),'profile_role')
    for key,size in (('app_sha256',64),('source_revision',40),('library_revision',40)):
        need(isinstance(profile.get(key),str) and re.fullmatch('[0-9a-f]{%d}'%size,profile[key]),'profile_app')
    if profile['role']=='baseline': need(all(profile[k]==v for k,v in BASELINE.items()),'baseline_identity')
    need(profile['window_contract']==WINDOW and profile['dimensions']==DIMENSIONS and profile['launch_rect']==RECT,'profile_geometry')
    need(all(type(profile['dimensions'][k]) is int for k in DIMENSIONS) and all(type(v) is int for v in profile['launch_rect']),'geometry_types')
    for key in ('observer_sha256','helper_sha256'): need(re.fullmatch('[0-9a-f]{64}',profile[key]),'profile_hash')
    need(profile['observer_sha256']==OBSERVER and profile['helper_sha256']==HELPER,'exact_diagnostic_artifacts')
    jar=profile['helper_device_path']
    need(re.fullmatch(r'/data/local/tmp/control-usb-physical-e4-20261124/[A-Za-z0-9_.-]+\.jar',jar),'helper_path')
    need(re.fullmatch('[A-Za-z][A-Za-z0-9_]*',profile['helper_class']),'helper_class')
    need(jar=='/data/local/tmp/control-usb-physical-e4-20261124/control-floating-launch-usb.jar' and profile['helper_class']=='ControlFloatingLaunch','exact_diagnostic_helper')
    floating=dict(version=WINDOW,nonce=nonce,reference_sha256=fit_sha,**DIMENSIONS)
    params={'class':CLASS,'controlqa_mode':profile['mode'],'controlqa_contract':CONTRACT,'controlqa_geometry':GEOMETRY,'controlqa_app_sha256':profile['app_sha256'],'controlqa_test_sha256':profile['observer_sha256'],'controlqa_source_revision':profile['source_revision'],'controlqa_library_revision':profile['library_revision'],'disableAnalytics':'true','controlqa_floating':json.dumps(floating,separators=(',',':'))}
    argv=['/system/bin/am','instrument','-w','-r','--user','0']
    for k,v in params.items(): argv.extend(['-e',k,v])
    argv.append(RUNNER)
    helper=['/system/bin/env','-u','LD_LIBRARY_PATH','-u','LD_PRELOAD','CLASSPATH='+jar,'/system/bin/app_process','/system/bin',profile['helper_class']]
    expected=dict(qa_phase='physical_float_launch_armed',qa_mode=profile['mode'],qa_selection=CLASS,qa_contract=CONTRACT,controlqa_geometry=GEOMETRY,qa_target_package=QA,physical_window_contract=WINDOW,physical_launch_scope='external_new_task_fresh_instrumentation_process',physical_floating_reference=params['controlqa_floating'],verified_app_sha256=profile['app_sha256'],verified_test_sha256=profile['observer_sha256'],operator_source_revision=profile['source_revision'],operator_library_revision=profile['library_revision'],admitted_existing_ime=ime)
    return dict(purpose=PURPOSE,parameters=params,floating_reference=floating,armed_status=expected,instrumentation_argv=argv,probe_argv=helper+['probe',nonce,*map(str,RECT)],launch_argv=helper+['launch',nonce,*map(str,RECT)])

def observe(e,m,transport,profile,target_uid):
    need(set(transport)=={'serial','usb','transport_id'} and transport['serial']=='MZONCYTO5DW8Y9S8' and transport['usb']=='3-2' and type(transport['transport_id']) is int,'transport_schema')
    reader_transport=dict(transport,usb='usb:'+transport['usb'])
    a=m.Adb();a.admit();need(a.selected==reader_transport,'reader_transport_changed')
    r=m.Reader(a);raw=m.collect(r);projection=m.qa_projection(raw)
    need(raw['activities'].startswith('ACTIVITY MANAGER ACTIVITIES') and raw['recents'].startswith('ACTIVITY MANAGER RECENT TASKS'),'activity_inventory_unknown')
    exact_qa=re.compile(r'(?<![\w.])'+re.escape(QA)+r'(?![\w.])')
    need(not any(exact_qa.search(raw[k]) for k in ('activities','recents','windows','input')),'unparsed_or_active_qa_reference')
    display=m.display_zero(raw['displays'])
    config=m.only(r'^  overrideConfig=(.+)$',display,'display_configuration_unknown')
    need(m.only(r'\bmDisplayRotation=ROTATION_(0|90|180|270)\b',config,'rotation_unknown')=='0','rotation_changed')
    need(m.only(r'\b(\d+)dpi\b',config,'density_unknown')=='421','density_changed')
    need(not any(projection[k] for k in ('qa_reference_lines','qa_activity_details','qa_task_headers','qa_windows','qa_input')),'qa_tasks_or_windows_present')
    need(not m.instrumentation(raw['processes'])['active_section_present'],'active_instrumentation')
    m.quiet(raw['audio'],raw['ime']);m.keyguard(raw['policy'])
    b=e.Adb();need(b.selected==transport,'metadata_transport_changed')
    public=e.public_sample(b);target=e.package_identity(b,QA)
    need(target['uid']==target_uid and target['apk']['sha256']==profile['app_sha256'],'target_identity')
    need(e.checked(b,['/system/bin/pm','list','instrumentation',QA]).strip()=='instrumentation:'+RUNNER+' (target='+QA+')','physical_runner_registration')
    e.QA=QA+'.test'
    try: observer=e.package_identity(b,e.QA)
    finally: e.QA=QA
    e.PRODUCTION=QA
    try:
        services,_=e.filtered_dump(b,['/system/bin/dumpsys','activity','services',QA],'services')
        need(not e.service_sample(services),'qa_services_active')
    finally: e.PRODUCTION='app.smallthingz.control'
    ime=e.checked(b,['/system/bin/settings','--user','0','get','secure','default_input_method']).strip()
    need(re.fullmatch(r'[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+',ime),'selected_ime')
    return dict(public=public,target=target,observer=observer,focus=m.focus(m.display_zero(raw['displays'])),ime=ime,external_activity_sha256=digest(json.dumps(sorted(m.activity_records(raw['activities']))).encode()))

def run(args):
    e=module(args.engine,ENGINE);m=module(args.reader,READER);adapter=module(args.adapter,ADAPTER)
    context=prepare(args,e,adapter)
    profile=context['profile'];profile_sha=digest(json.dumps(profile,sort_keys=True).encode())
    fit,fit_sha=context['fit'],context['fit_sha256'];ad,ad_sha=context['admission'],context['admission_sha256']
    need(ad.get('schema')==ADMISSION_SCHEMA and ad.get('allowed') is True,'admission')
    need(ad.get('purpose')==PURPOSE and ad.get('mode')==profile['mode'],'campaign_admission_purpose_or_mode')
    checks=('manual_home_settings_fit','onboarding_complete','unused_empty_editors','notification_normal_choice','observer_audit_and_symbol_proof','helper_reviewed','no_external_change','no_conflicting_input_or_recording')
    need(set(ad.get('checks',{}))==set(checks) and all(ad['checks'][k] is True for k in checks),'admission_checks')
    need(ad['profile_sha256']==profile_sha and ad['fit_sha256']==fit_sha and ad['driver_sha256']==digest(Path(__file__).read_bytes()) and ad['attempt_id']==args.attempt_dir.name,'admission_bindings')
    def fresh():
        need(type(ad['not_after_host_wall_ns']) is int and time.time_ns()<ad['not_after_host_wall_ns'],'admission_expired')
        need(e.load_private(args.admission)[1]==ad_sha and all(e.load_private(path)[1]==sha for path,sha in context['fresh_inputs']) and e.load_private(args.fit)[1]==fit_sha,'inputs_changed')
    fresh();invocation=interface(profile,fit_sha,ad['selected_ime'],context['slot']['nonce'])
    e.no_symlinks(args.attempt_dir);args.attempt_dir.mkdir(mode=0o700);e.private_directory(args.attempt_dir)
    state=args.attempt_dir
    for name,value in [('profile.json',profile),('fit.json',fit),('admission.json',ad),('invocation.json',invocation),('campaign-slot.json',context['binding'])]:e.save(state,name,value)
    errors=[];dispatcher=adapter.ArmedLaunch(invocation);dispatched=False;terminal=None
    transport=ad['device']['transport']
    before=observe(e,m,transport,profile,ad['target_uid']);e.save(state,'before.json',before)
    need(before['public']['device']==ad['device'] and before['focus']==ad['focus'] and before['ime']==ad['selected_ime'],'fresh_environment_changed')
    need(before['observer']['apk']['sha256']==profile['observer_sha256'],'observer_identity')
    need(before['observer']['uid']==ad['observer_uid'] and before['observer']['uid'] not in (ad['target_uid'],before['public']['production']['uid']),'observer_uid')
    b=e.Adb();need(b.selected==transport,'dispatch_transport_changed');jar=profile['helper_device_path']
    need(e.checked(b,['/system/bin/sha256sum',jar]).strip()==profile['helper_sha256']+'  '+jar,'device_helper_hash')
    def helper(argv,name):
        fresh();e.save(state,name+'.unknown.json',dict(outcome='unknown',argv=argv,retry_allowed=False))
        result=b.shell(argv)
        receipt=dict(exit_code=result['exit_code'],stdout=result['stdout'].decode(),stderr=result['stderr'].decode())
        e.save(state,name+'.terminal.json',receipt)
        need(result['exit_code']==0 and not result['stderr'],'helper_exit')
        data=adapter.strict_json(receipt['stdout'])
        need(data.get('uid')==2000 and data.get('nonce')==invocation['floating_reference']['nonce'] and data.get('mode')==name and data.get('display')==0 and data.get('windowing_mode')==5 and data.get('bounds')=='40 300 1040 1900','helper_identity')
        need(data.get('launched') is False if name=='probe' else data.get('start_result')==0,'helper_result')
    helper(invocation['probe_argv'],'probe')
    latest=observe(e,m,transport,profile,ad['target_uid']);e.save(state,'pre-dispatch.json',latest)
    need(all(e.unchanged(before['public'],latest['public']).values()) and all(before[k]==latest[k] for k in ('target','observer','focus','ime','external_activity_sha256')),'pre_dispatch_changed')
    with (state/'instrument.stdout').open('xb') as out,(state/'instrument.stderr').open('xb') as err:
        pending=bytearray()
        def output(chunk):
            out.write(chunk);out.flush();pending.extend(chunk)
            while b'\n' in pending:
                line,_,tail=pending.partition(b'\n');pending[:]=tail
                if not dispatcher.failed:
                    try:dispatcher.feed((line+b'\n').decode(),lambda argv:helper(argv,'launch'))
                    except Exception as failure:dispatcher.failed=True;errors.append(str(failure))
        fresh();e.save(state,'instrument.unknown.json',dict(outcome='unknown',purpose=PURPOSE,argv=invocation['instrumentation_argv'],retry_allowed=False))
        request=e.request
        def guarded_request(sock,service):
            nonlocal dispatched
            if service=='shell,v2,raw:'+e.shlex.join(invocation['instrumentation_argv']):fresh();dispatched=True
            return request(sock,service)
        e.request=guarded_request
        try:
            terminal=b.shell(invocation['instrumentation_argv'],sinks=(output,err.write))
            if pending:errors.append('unterminated_output_line')
            try:dispatcher.finish()
            except Exception as failure:errors.append(str(failure))
        except BaseException as failure:
            errors.append(type(failure).__name__+':'+str(failure))
        finally:
            e.request=request
            for stream in (out,err):stream.flush();os.fsync(stream.fileno())
    result=dict(outcome='known_shell_exit' if terminal is not None else 'unknown' if dispatched else 'not_dispatched',exit_code=None if terminal is None else terminal['exit_code'],launch_consumed=dispatcher.consumed,errors=errors,stdout_sha256=digest((state/'instrument.stdout').read_bytes()),stderr_sha256=digest((state/'instrument.stderr').read_bytes()),retry_allowed=False,runtime_acceptance='not_assessed_campaign_collection_only',purpose=PURPOSE,campaign_slot=context['binding'])
    e.save(state,'terminal.json',result)
    try:e.save(state,'after.json',observe(e,m,transport,profile,ad['target_uid']))
    except Exception as failure:e.save(state,'after-held.json',dict(error_type=type(failure).__name__,error=str(failure)))
    print(json.dumps(result))
    return 0 if terminal is not None and terminal['exit_code']==0 and not errors else 1

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ('engine','reader','adapter','manifest','start-authorization','campaign-dir','fit','admission'):parser.add_argument('--'+name,type=Path,required=True)
    parser.add_argument('--manifest-sha256',required=True)
    parser.add_argument('--slot',type=int,required=True)
    args=parser.parse_args();os.umask(0o077)
    try:return run(args)
    except (Exception,KeyboardInterrupt) as failure:
        print(json.dumps(dict(outcome='held',error_type=type(failure).__name__,error=str(failure),retry_allowed=False)));return 1

if __name__=='__main__':raise SystemExit(main())
