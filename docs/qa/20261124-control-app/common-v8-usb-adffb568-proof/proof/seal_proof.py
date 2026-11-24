"""Verify retained origins/controls and create only new canonical two-app proof receipts."""
from pathlib import Path
import gzip,hashlib,json,tarfile
from verify_capture import HERE,ROOT,RAW,AUDIT,SOURCE,TARGET_SOURCE,LIBRARY,OBSERVER,TARGET,pin,read,write,sha
from prepare_export import OLD,HISTORY,TEST_MODEL
def main():
    accepted=read(HERE/'final-semantic/accepted.json');base=read(HERE/'final-semantic/review.json')
    assert accepted['offline_artifact_identity_accepted'] is True and accepted['remaining']==[] and accepted['final_campaign_acceptance'] is False
    assert accepted['observer']['sha256']==OBSERVER and accepted['apps']['candidate']['sha256']==TARGET
    assert accepted['source_commit']==TARGET_SOURCE and base['groups']['observer']['source_revision']==SOURCE
    for spec in [*accepted['inputs'].values(),*base['artifacts'].values()]:pin(spec['path'],spec['sha256'])
    for path,digest in accepted['source_bindings'].items():pin(path,digest)
    stages={'transfer':0,'capture':0,'export':0,'base':2,'typed':2,'combined':0,'acceptance':0,'binder':0}
    for stage,code in stages.items():assert read(HERE/(stage+'-stage-exit.json'))['exit_code']==code
    assert base['errors']==[] and base['offline_checks_passed'] is True
    assert base['blockers']==['baseline: compiled app R8 configuration unavailable; source keep hash is not proof of compiled inclusion']
    links={label:read(HERE/'final-semantic'/(label+'-link.json')) for label in ('baseline','candidate')}
    for label,link in links.items():
        assert link['passed'] and link['test_sha256']==OBSERVER and link['app_sha256']==accepted['apps'][label]['sha256']
        assert all(link[k]==[] for k in ('missing_types','missing_methods','missing_fields'))
    retained=ROOT/'.tmp/control-final-e4/build-evidence';manifest=read(retained/'transfer-manifest.json')
    compiled=retained/'app-test-models-classes.tar.gz';pin(compiled,manifest['files']['app-test-models-classes.tar.gz']['sha256'])
    model_matches=[]
    with tarfile.open(compiled) as t:
        for row in read(RAW/'model-origin.json'):
            name=row['file'];label=row['model'];actual=RAW/'models'/label/name
            if label=='app':
                p=retained/'resolved-model'/name;pin(p,manifest['files']['resolved-model/'+name]['sha256']);b=p.read_bytes();reference=pin(p)
            else:
                member=TEST_MODEL+'/'+name;b=t.extractfile(member).read();reference=dict(archive=pin(compiled),member=member,sha256=hashlib.sha256(b).hexdigest())
            assert actual.read_bytes()==b and sha(actual)==row['retained_original']['sha256']==row['observed']['sha256']
            model_matches.append(dict(model=label,name=name,new_capture=pin(actual),retained=reference))
    assert len(model_matches)==8
    with gzip.open(HERE/'typed/final-semantic/typed-review.json.gz','rt') as f:typed=json.load(f)
    controls=read(HERE/'typed/final-semantic/controls/validation.json')
    assert sorted(typed['compiled_reader'].values())==sorted(controls['compiled_reader'].values())
    for path,digest in {**controls['bindings'],**controls['compiled_reader']}.items():pin(path,digest)
    export=read(HERE/'export-receipt.json')
    for row in export['retained_controls'].values():
        assert row['rerun'] is False and row['retained']['sha256']==row['copy']['sha256']
        for key in ('retained','copy'):pin(row[key]['path'],row[key]['sha256'])
    for row in export['code_derivation'].values():
        for key in ('original','derived'):pin(row[key]['path'],row[key]['sha256'])
    classes=read(HERE/'generated/inputs.json')['compiled_test_classes'];protected=read(RAW/'metrics-compiled-classes-after.json')
    for name,digest in protected.items():assert classes['dev/aicore/app/phone/qa/'+name]==digest
    historical=read(OLD/'final-v8/review.json')
    def members(x):return sorted((r['kind'],r['owner'],r['name'],r['descriptor'],tuple(r['original_declaring_owners'])) for r in x['original_members'])
    delta=read(HERE/'reference-delta-review.json')
    assert delta['review_status']=='ACCEPTABLE_OFFLINE_REFERENCE_DELTA' and delta['new_review']==pin(HERE/'final-semantic/review.json')
    assert delta['new_export']==pin(HERE/'generated/inputs.json') and delta['observer_source_commit']==SOURCE
    assert delta['reference_members']['added']==[list(x[:-1])+[list(x[-1])] for x in sorted(set(members(base))-set(members(historical)))]
    assert delta['reference_members']['removed']==[list(x[:-1])+[list(x[-1])] for x in sorted(set(members(historical))-set(members(base)))]
    assert delta['target_types']['added']==sorted(set(base['target_types'])-set(historical['target_types']))
    assert delta['target_types']['removed']==sorted(set(historical['target_types'])-set(base['target_types']))
    assert len(protected)==13
    for label,link in links.items():
        old_link=read(Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/usb-dd3080-proof/final-usb')/(label+'-link.json'))
        assert link['sdk_hidden_methods_unverified']==old_link['sdk_hidden_methods_unverified'] and len(link['sdk_hidden_methods_unverified'])==5
    protected_local=dict(read(OLD/'procedure-lock.json')['files'])
    protected_local.update({
        str(ROOT/'.tmp/control-final-e4/original-symbol-review-v8.json'):'9237d51f4e7c1baceca9a4d18556bac18bd717d91066f48d6efee269db938b81',
        str(ROOT/'.tmp/control-final-e4/original-symbol-review-v8-binder.json'):'9c83102aed341c347d9b85b62700c02859ae87d5a23794a79c4f2895dba46541',
        str(ROOT/'.tmp/control-final-107/original-symbol-review-v8.json'):'538866bbd200afbc0bfba09830bd90d9cfbbdc105fe2b72225746b75268d3bd5',
        str(ROOT/'.tmp/control-final-107/original-symbol-review-v8-binder.json'):'16e35cf6cc3b64823ec1b76261588ca7ed0aaafbc18c972b1e79d2d34920e7e9',
        str(ROOT/'.tmp/control-private-observer-e4-20261124/original-symbol-review-private.json'):'d63dbd5a1ed545e13ae80d4dd9d7a704e8fbb9c0b46675906e805d3af3d7341d',
        str(ROOT/'.tmp/control-private-observer-e4-20261124/candidate-private-link.json'):'7737f1ba3a2cd4f588077cc01d7c2eedb2f293c12de69285ebc33bd8ee5bf21f'})
    protected_refs=[pin(p,d) for p,d in protected_local.items()]
    for variant in ('uiQa','uiQaAndroidTest'):
        for name in ('mapping.txt','configuration.txt'):
            raw=gzip.decompress((RAW/'mapping'/variant/(name+'.gz')).read_bytes())
            rows=[r for r in read(RAW/'mapping-observations.json') if r['variant']==variant and r['file']==name]
            assert len(rows)==1 and hashlib.sha256(raw).hexdigest()==rows[0]['sha256']
            if variant=='uiQa':
                key='mapping' if name=='mapping.txt' else 'configuration'
                with gzip.open(read(HERE/'bindings.json')['groups']['candidate']['artifacts'][key]['path'],'rb') as f:assert f.read()==raw
    evidence=dict(status='ADDITIONAL_PROVENANCE_CHECKS_PASS',observer_source_commit=SOURCE,target_source_commit=TARGET_SOURCE,library_commit=LIBRARY,model_origins_independently_matched=model_matches,retained_controls_verified_without_rerun=True,compiled_reader_matches_retained_controls=True,protected_compiled_classes_verified=protected,actual_reference_inventory_delta_review=pin(HERE/'reference-delta-review.json'),protected_local_inputs=protected_refs,source=pin(__file__))
    write(HERE/'additional-provenance-verification.json',evidence)
    canonical={}
    for src,dest in [('accepted.json','original-symbol-review-lookup.json'),('binder-compatible.json','original-symbol-review-lookup-binder.json'),('candidate-link.json','candidate-lookup-link.json'),('baseline-link.json','baseline-lookup-link.json')]:
        p=AUDIT/dest
        with p.open('xb') as f:f.write((HERE/'final-semantic'/src).read_bytes())
        canonical[dest]=pin(p)
    result=dict(status='ACCEPTED_OFFLINE_TWO_APP_OBSERVER_IDENTITY',observer_source_commit=SOURCE,target_source_commit=TARGET_SOURCE,library_commit=LIBRARY,observer=accepted['observer'],apps=accepted['apps'],canonical=canonical,counts=accepted['counts'],identity=accepted['identity'],stage_exits=stages,hidden_sdk_methods_unverified={k:len(v['sdk_hidden_methods_unverified']) for k,v in links.items()},original_baseline_configuration_missing=True,old_proofs_unchanged=True,controls_rerun=False,retained_models_reused=8,metrics_classfiles_unchanged=13,changed_classfiles_vs_bf76=export['changed_classfiles_vs_bf76'],raw_packet=pin(HERE/'usb-observer-proof-packet.tar.gz'),additional_provenance=pin(HERE/'additional-provenance-verification.json'),binder_validation=pin(HERE/'final-semantic/binder-adapter-validation.json'),device_actions=False,runtime_or_performance_acceptance=False,production_readiness=False,limits=['Offline symbol/declaration identity only; no access/invocation/reflection/runtime/performance acceptance.','Original baseline compiled configuration remains missing; typed omissions retain exit2 and are separately covered by combined proof.','Five hidden SDK methods remain unverified.','Proof computation is local; prior exact archive transfer was read-only RD. No builds or RD mutation.'])
    write(AUDIT/'proof-result.json',result);print(json.dumps(result,indent=2))
if __name__=='__main__':main()
