"""Seal only actual completed two-app identity proof; never infer runtime acceptance."""
from pathlib import Path
import gzip, hashlib, json

HERE=Path(__file__).resolve().parent
import assemble_acceptance as a
from candidate_inputs import SOURCE,LIBRARY,APK,OBSERVER,BASELINE

def read(p):return json.loads(Path(p).read_text())
def write(p,v):
    with Path(p).open('x') as f:json.dump(v,f,indent=2);f.write('\n')

def main():
    base=read(HERE/'final-f1/review.json');accepted=read(HERE/'final-f1/accepted.json')
    binder=read(HERE/'final-f1/binder-compatible.json');validation=read(HERE/'final-f1/binder-adapter-validation.json')
    combined=read(HERE/'typed/final-f1/combined-identity.json')
    assert accepted['offline_artifact_identity_accepted'] and accepted['remaining']==[] and not accepted['final_campaign_acceptance']
    assert accepted['source_commit']==SOURCE and accepted['library_commit']==LIBRARY
    assert accepted['observer_source_commit']=='adffb568dc02518e9e5538bf7fd04a9063756d4e' and accepted['observer_library_commit']=='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
    assert accepted['observer']['sha256']==OBSERVER and accepted['apps']['candidate']['sha256']==APK and accepted['apps']['baseline']['sha256']==BASELINE
    assert base['offline_checks_passed'] and not base['errors']
    assert base['blockers']==['baseline: compiled app R8 configuration unavailable; source keep hash is not proof of compiled inclusion']
    assert base['groups']['observer']['source_revision']==accepted['observer_source_commit'] and base['groups']['observer']['library_revision']==accepted['observer_library_commit']
    assert base['groups']['candidate']['source_revision']==SOURCE and base['groups']['candidate']['library_revision']==LIBRARY
    stages={}
    for stage,code in [('base',2),('typed',2),('combined',0),('acceptance',0),('binder',0)]:
        value=read(HERE/(stage+'-stage-exit.json'));assert value['outcome']=='terminal_observed' and value['exit_code']==code
        stages[stage]=dict(exit_code=code,receipt=a.pin(HERE/(stage+'-stage-exit.json')))
    for spec in [*accepted['inputs'].values(),*base['artifacts'].values()]:a.verify(spec)
    for path,h in accepted['source_bindings'].items():a.verify(dict(path=path,sha256=h))
    with gzip.open(HERE/'typed/final-f1/typed-review.json.gz','rt') as f:typed=json.load(f)
    assert combined['combined_identity_supported'] and combined['errors']==[]
    for label in ('candidate','baseline'):
        assert typed['summaries'][label]['other_gaps']==0 and typed['summaries'][label]['inverse_collisions']==0
        assert accepted['identity'][label]==combined['summaries'][label]
    prior_path=HERE.parent/'inputs/retained-reference-inventory-9b.json'
    a.verify(dict(path=str(prior_path),sha256='4b291e9d5b6930ae91fbb39e9e8dc22519a2ac9242639d199160c511d7dca34a'))
    prior=read(prior_path)
    assert prior['observer_sha256']==OBSERVER
    actual=sorted([[r['kind'],r['owner'],r['name'],r['descriptor'],r['original_declaring_owners']] for r in base['original_members']])
    assert actual==prior['members'] and sorted(base['target_types'])==prior['types']
    old_link=read(HERE.parent/'inputs/observer-old-candidate-link.json');links={}
    for label in ('candidate','baseline'):
        link=read(HERE/'final-f1'/(label+'-link.json'))
        assert link['passed'] and link['test_sha256']==OBSERVER and link['app_sha256']==accepted['apps'][label]['sha256']
        assert all(link[k]==[] for k in ('missing_types','missing_methods','missing_fields'))
        assert link['sdk_hidden_methods_unverified']==old_link['sdk_hidden_methods_unverified'] and len(link['sdk_hidden_methods_unverified'])==5
        links[label]=link
    assert binder['binder_adapter']['derived_from']==a.pin(HERE/'final-f1/accepted.json')
    for key in accepted:assert binder[key]==accepted[key]
    assert binder['test_sha256']==OBSERVER and binder['candidate_sha256']==APK and binder['baseline_sha256']==BASELINE and binder['mapping_identity_and_original_member_signatures'] is True
    assert validation['actual_binder_validation']['positive_passed'] and len(validation['actual_binder_validation']['negative_controls_rejected'])==4 and all(validation['actual_binder_validation']['negative_controls_rejected'].values())
    folder=HERE.parent/'canonical';folder.mkdir()
    canonical={}
    for src,dest in [('accepted.json','original-symbol-review-f1.json'),('binder-compatible.json','original-symbol-review-f1-binder.json'),('candidate-link.json','candidate-f1-link.json'),('baseline-link.json','baseline-f1-link.json')]:
        target=folder/dest
        with target.open('xb') as f:f.write((HERE/'final-f1'/src).read_bytes())
        canonical[dest]=a.pin(target);canonical[dest]['bytes']=target.stat().st_size
    result=dict(status='ACCEPTED_OFFLINE_TWO_APP_OBSERVER_IDENTITY',target_source_commit=SOURCE,library_commit=LIBRARY,observer_source_commit=accepted['observer_source_commit'],observer_library_commit=accepted['observer_library_commit'],observer=accepted['observer'],apps=accepted['apps'],canonical=canonical,counts=accepted['counts'],identity=accepted['identity'],stage_exits=stages,hidden_sdk_methods_unverified={k:len(v['sdk_hidden_methods_unverified']) for k,v in links.items()},original_baseline_configuration_missing=True,retained_observer_reference_inventory=a.pin(prior_path),observer_export_reused=True,new_observer_export=False,candidate_compiled_scope='fa370c/a0 separate from retained9b/adff/e17 observer',binder_validation=a.pin(HERE/'final-f1/binder-adapter-validation.json'),source_bindings={str(Path(__file__).resolve()):a.review.sha(__file__)},device_actions=False,controls_rerun=False,runtime_or_performance_acceptance=False,production_readiness=False,limits=['Offline original-symbol/declaration identity only; no invocation/reflection/runtime/performance acceptance.','Five hidden SDK methods remain unverified; baseline compiled configuration remains missing.','Actual target is e047/fa370c/a0; selected observer is retained9b/adff/e17 built against e4/f233. New composite observer build is outside this proof.'])
    write(folder/'proof-result.json',result)
    print(json.dumps(dict(canonical=canonical,result=a.pin(folder/'proof-result.json')),indent=2))

if __name__=='__main__':main()
