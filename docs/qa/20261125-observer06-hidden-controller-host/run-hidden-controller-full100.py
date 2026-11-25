"""One hidden-controller-target USB full100 perf-active diagnostic; retained observer, no qualification verdict."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import time
import types

APP='1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8'
SOURCE='b4d1fae436b01b18ee74a29929b34837977dbbaa'
LIBRARY='d3aced695a49d193f32edfb9abb21236c5147bfc'
ENGINE='f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6'
READER='6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71'
ADAPTER='f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad'
QA='app.smallthingz.control.uiqa.cloud'
CLASS='dev.aicore.app.phone.qa.ControlPhysicalPerfTest'
MODE='perf-active'
CONTRACT='control-physical-perf-v2'
GEOMETRY='1000x1600@0'
PURPOSE='candidate-usb-hidden-controller-perf-active-diagnostic'
PROFILE_SCHEMA='control-usb-physical-active-hidden-controller-diagnostic-profile-v1'
ADMISSION_SCHEMA='control-usb-physical-active-hidden-controller-diagnostic-admission-v1'
OBSERVER='06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c'
HELPER='8ad24562bf0d4c66a221744b9f6670f56003989783ff20ec0bc580cf32401284'
RUNNER=QA+'.test/dev.aicore.app.phone.qa.ControlPhysicalRunner'
WINDOW='external-floating-fresh-v4'
DIMENSIONS=dict(content_width_px=1000,content_height_px=1600,density_dpi=421,rotation=0,display_id=0)
RECT=[40,300,1040,1900]

def need(value,reason):
    if not value: raise ValueError(reason)

def digest(raw): return hashlib.sha256(raw).hexdigest()

def module(path,expected):
    need(path.is_absolute() and '..' not in path.parts and not any(p.is_symlink() for p in (path,*path.parents)), 'module_path')
    raw=path.read_bytes();need(digest(raw)==expected,'module_hash')
    result=types.ModuleType(path.stem);result.__file__=str(path)
    exec(compile(raw,str(path),'exec'),result.__dict__);return result

def interface(profile,fit_sha,ime,nonce):
    need(re.fullmatch('[0-9a-f]{32}',nonce),'nonce')
    need(profile['schema']==PROFILE_SCHEMA,'profile_schema')
    need(profile.get('purpose')==PURPOSE and profile.get('mode')==MODE,'diagnostic_purpose_or_mode')
    need(set(profile)=={'schema','purpose','mode','app_sha256','source_revision','library_revision','observer_sha256','helper_sha256','helper_device_path','helper_class','window_contract','dimensions','launch_rect'},'profile_fields')
    need(profile['app_sha256']==APP and profile['source_revision']==SOURCE and profile['library_revision']==LIBRARY,'profile_app')
    need(profile['window_contract']==WINDOW and profile['dimensions']==DIMENSIONS and profile['launch_rect']==RECT,'profile_geometry')
    need(all(type(profile['dimensions'][k]) is int for k in DIMENSIONS) and all(type(v) is int for v in profile['launch_rect']),'geometry_types')
    for key in ('observer_sha256','helper_sha256'): need(re.fullmatch('[0-9a-f]{64}',profile[key]),'profile_hash')
    need(profile['observer_sha256']==OBSERVER and profile['helper_sha256']==HELPER,'exact_diagnostic_artifacts')
    jar=profile['helper_device_path']
    need(re.fullmatch(r'/data/local/tmp/control-usb-physical-e4-20261124/[A-Za-z0-9_.-]+\.jar',jar),'helper_path')
    need(re.fullmatch('[A-Za-z][A-Za-z0-9_]*',profile['helper_class']),'helper_class')
    need(jar=='/data/local/tmp/control-usb-physical-e4-20261124/control-floating-launch-usb.jar' and profile['helper_class']=='ControlFloatingLaunch','exact_diagnostic_helper')
    floating=dict(version=WINDOW,nonce=nonce,reference_sha256=fit_sha,**DIMENSIONS)
    params={'class':CLASS,'controlqa_mode':MODE,'controlqa_contract':CONTRACT,'controlqa_geometry':GEOMETRY,'controlqa_app_sha256':APP,'controlqa_test_sha256':profile['observer_sha256'],'controlqa_source_revision':SOURCE,'controlqa_library_revision':LIBRARY,'disableAnalytics':'true','controlqa_floating':json.dumps(floating,separators=(',',':'))}
    argv=['/system/bin/am','instrument','-w','-r','--user','0']
    for k,v in params.items(): argv.extend(['-e',k,v])
    argv.append(RUNNER)
    helper=['/system/bin/env','-u','LD_LIBRARY_PATH','-u','LD_PRELOAD','CLASSPATH='+jar,'/system/bin/app_process','/system/bin',profile['helper_class']]
    expected=dict(qa_phase='physical_float_launch_armed',qa_mode=MODE,qa_selection=CLASS,qa_contract=CONTRACT,controlqa_geometry=GEOMETRY,qa_target_package=QA,physical_window_contract=WINDOW,physical_launch_scope='external_new_task_fresh_instrumentation_process',physical_floating_reference=params['controlqa_floating'],verified_app_sha256=APP,verified_test_sha256=profile['observer_sha256'],operator_source_revision=SOURCE,operator_library_revision=LIBRARY,admitted_existing_ime=ime)
    return dict(purpose=PURPOSE,parameters=params,floating_reference=floating,armed_status=expected,instrumentation_argv=argv,probe_argv=helper+['probe',nonce,*map(str,RECT)],launch_argv=helper+['launch',nonce,*map(str,RECT)])

def observe(e,m,transport):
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
    need(target['uid']==11519 and target['apk']['sha256']==APP,'target_identity')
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
    profile,profile_sha=e.load_private(args.profile);fit,fit_sha=e.load_private(args.fit);ad,ad_sha=e.load_private(args.admission)
    need(profile_sha==args.profile_sha256,'profile_binding')
    need(ad.get('schema')==ADMISSION_SCHEMA and ad.get('allowed') is True,'admission')
    need(ad.get('purpose')==PURPOSE and ad.get('mode')==MODE,'diagnostic_admission_purpose_or_mode')
    checks=('manual_home_settings_fit','onboarding_complete','unused_empty_editors','notification_normal_choice','observer_audit_and_symbol_proof','helper_reviewed','no_external_change','no_conflicting_input_or_recording')
    need(set(ad.get('checks',{}))==set(checks) and all(ad['checks'][k] is True for k in checks),'admission_checks')
    need(ad['profile_sha256']==profile_sha and ad['fit_sha256']==fit_sha and ad['driver_sha256']==digest(Path(__file__).read_bytes()) and ad['attempt_id']==args.attempt_dir.name,'admission_bindings')
    def fresh():
        need(type(ad['not_after_host_wall_ns']) is int and time.time_ns()<ad['not_after_host_wall_ns'],'admission_expired')
        need(e.load_private(args.admission)[1]==ad_sha and e.load_private(args.profile)[1]==profile_sha and e.load_private(args.fit)[1]==fit_sha,'inputs_changed')
    fresh();invocation=interface(profile,fit_sha,ad['selected_ime'],os.urandom(16).hex())
    e.no_symlinks(args.attempt_dir);args.attempt_dir.mkdir(mode=0o700);e.private_directory(args.attempt_dir)
    state=args.attempt_dir
    for name,value in [('profile.json',profile),('fit.json',fit),('admission.json',ad),('invocation.json',invocation)]:e.save(state,name,value)
    errors=[];dispatcher=adapter.ArmedLaunch(invocation);dispatched=False;terminal=None
    transport=ad['device']['transport']
    before=observe(e,m,transport);e.save(state,'before.json',before)
    need(before['public']['device']==ad['device'] and before['focus']==ad['focus'] and before['ime']==ad['selected_ime'],'fresh_environment_changed')
    need(before['observer']['apk']['sha256']==profile['observer_sha256'],'observer_identity')
    need(before['observer']['uid'] not in (11519,before['public']['production']['uid']),'observer_uid')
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
    latest=observe(e,m,transport);e.save(state,'pre-dispatch.json',latest)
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
    result=dict(outcome='known_shell_exit' if terminal is not None else 'unknown' if dispatched else 'not_dispatched',exit_code=None if terminal is None else terminal['exit_code'],launch_consumed=dispatcher.consumed,errors=errors,stdout_sha256=digest((state/'instrument.stdout').read_bytes()),stderr_sha256=digest((state/'instrument.stderr').read_bytes()),retry_allowed=False,runtime_acceptance='not_assessed_diagnostic_only',purpose=PURPOSE,diagnostic_only=True)
    e.save(state,'terminal.json',result)
    try:e.save(state,'after.json',observe(e,m,transport))
    except Exception as failure:e.save(state,'after-held.json',dict(error_type=type(failure).__name__,error=str(failure)))
    print(json.dumps(result))
    return 0 if terminal is not None and terminal['exit_code']==0 and not errors else 1

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ('engine','reader','adapter','profile','fit','admission','attempt-dir'):parser.add_argument('--'+name,type=Path,required=True)
    parser.add_argument('--profile-sha256',required=True)
    args=parser.parse_args();os.umask(0o077)
    try:return run(args)
    except (Exception,KeyboardInterrupt) as failure:
        print(json.dumps(dict(outcome='held',error_type=type(failure).__name__,error=str(failure),retry_allowed=False)));return 1

if __name__=='__main__':raise SystemExit(main())
