#!/usr/bin/env python3
"""Fresh USB observer export from captured classes and honestly adapted models."""
from pathlib import Path, PurePosixPath
from types import SimpleNamespace
import copy, gzip, hashlib, importlib.util, json, os, shutil, sys, tarfile, tempfile
import xml.etree.ElementTree as ET
from verify_capture import HERE, ROOT, RAW, SOURCE, TARGET_SOURCE, LIBRARY, OBSERVER, TARGET, pin, sha, read, write

HISTORY=Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v7-symbol-review')
OLD=Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof/attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e')
ADAPTED=HERE/'adapter'
APP_MODEL='app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel'
TEST_MODEL='app/build/intermediates/android_test_lint_model/uiQa/generateUiQaAndroidTestLintModel'
CLASSES='app/build/intermediates/javac/uiQaAndroidTest/compileUiQaAndroidTestJavaWithJavac/classes'
BASELINE='eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79'

def main():
    assert not ADAPTED.exists()
    captured=read(HERE/'capture-verification.json')
    assert captured['observer']['sha256']==OBSERVER and captured['target']['sha256']==TARGET
    helper=ROOT/'scripts/qa_shared_abi.py'
    pin(helper,'e9570ca724a373df5f9e543cbbe51b2db7e82a90ca5968ecc208fba4d1318203')
    spec=importlib.util.spec_from_file_location('qa_shared_abi_private',helper)
    q=importlib.util.module_from_spec(spec);sys.modules[spec.name]=q;spec.loader.exec_module(q)
    historical=read(HISTORY/'v8-export/generated/inputs.json')
    known={}
    for key in ['sources','targets','platform_jars']:
        for path,digest in historical[key].items():
            pin(path,digest);known.setdefault(digest,[]).append(path)
    observations=read(RAW/'observed-model-jar-hashes.json')
    for row in observations:assert row['stable_during_hash'] is True
    member_index={x['member_name']:x for x in read(RAW/'compiled-models.members.json')}
    compiled=pin(RAW/'compiled-models.tar.gz','3b381507143ec6e644874826f50451131b5929a053f2b13977df55f554eac31b')
    ADAPTED.mkdir()
    with tarfile.open(compiled['path']) as t:
        seen=set()
        for m in t:
            path=PurePosixPath(m.name)
            assert m.isfile() and not path.is_absolute() and '..' not in path.parts and str(path)==m.name and m.name not in seen
            assert m.name.startswith('app/build/') and m.name in member_index
            seen.add(m.name);b=t.extractfile(m).read();row=member_index[m.name]
            assert len(b)==row['bytes'] and hashlib.sha256(b).hexdigest()==row['sha256']
            p=ADAPTED/m.name;p.parent.mkdir(parents=True,exist_ok=True)
            with p.open('xb') as f:f.write(b)
        assert seen==set(member_index)
    model_adapter=[]
    for label,relative in [('app',APP_MODEL),('test',TEST_MODEL)]:
        directory=ADAPTED/relative
        roots=q.runtime_model(RAW/'models'/label)
        needed={path for paths in roots.values() for path in paths}
        observed={}
        for row in observations:
            if row['model']==label and row['exact_model_path'] in needed:
                key=row['exact_model_path']
                assert key not in observed or observed[key]['sha256']==row['sha256']
                observed[key]=row
        assert needed==set(observed)
        tree=ET.parse(directory/'uiQa-artifact-libraries.xml');replacements=[]
        for library in tree.getroot():
            if library.attrib['name'] not in roots:continue
            raw_paths=library.attrib.get('jars','').split(os.pathsep)
            adapted_paths=[]
            for path in raw_paths:
                row=observed[path];local=sorted(known.get(row['sha256'],[]))
                assert local, 'Missing retained local runtime JAR: '+path
                found=pin(local[0],row['sha256']);assert found['bytes']==row['bytes']
                adapted_paths.append(found['path']);replacements.append(dict(raw_model_path=path,actual_capture=row,local=found))
            library.set('jars',os.pathsep.join(adapted_paths))
        tree.write(directory/'uiQa-artifact-libraries.xml',encoding='utf-8',xml_declaration=True)
        for name in ['module.xml','uiQa.xml','uiQa-artifact-dependencies.xml']:
            assert (directory/name).read_bytes()==(RAW/'models'/label/name).read_bytes()
        raw_root=q.runtime_model(RAW/'models'/label);local_root=q.runtime_model(directory)
        assert raw_root.keys()==local_root.keys()
        assert {k:[observed[p]['sha256'] for p in v] for k,v in raw_root.items()}=={k:[sha(p) for p in v] for k,v in local_root.items()}
        model_adapter.append(dict(model=label,raw_libraries=pin(RAW/'models'/label/'uiQa-artifact-libraries.xml'),adapted_libraries=pin(directory/'uiQa-artifact-libraries.xml'),runtime_roots=len(roots),runtime_jar_paths=len(needed),replacements=replacements,semantics='Only runtime library jars path attributes changed; names, roots, dependencies and all other model files preserved. Raw retained e4 QA model provenance is not relabeled as regenerated.'))
    write(HERE/'model-path-adapter.json',dict(raw_packet=pin(HERE/'usb-observer-proof-packet.tar.gz'),model_origin=pin(RAW/'model-origin.json'),source=pin(__file__),models=model_adapter))
    archive=HERE/'adapted-compiled-models.tar.gz'
    with tarfile.open(archive,'w:gz') as t:
        for name in sorted(member_index):t.add(ADAPTED/name,arcname=name,recursive=False)
    scratch=HERE/'export-scratch';scratch.mkdir()
    def owned_directory(*args,**kwargs):
        kwargs['dir']=scratch
        return tempfile.TemporaryDirectory(*args,**kwargs)
    q.tempfile=SimpleNamespace(TemporaryDirectory=owned_directory)
    java=HERE/'java-owned-scratch.sh'
    java.write_text('#!/bin/sh\nexec /workspace/android-toolchain/jdk/bin/java -XX:-UsePerfData -Djava.io.tmpdir='+str(scratch)+' "$@"\n');java.chmod(0o755)
    trace=Path('/workspace/android-toolchain/sdk/build-tools/37.0.0/lib/d8.jar')
    pin(trace,historical['tool_sha256'])
    args=SimpleNamespace(app_model=str(ADAPTED/APP_MODEL),test_model=str(ADAPTED/TEST_MODEL),test_classes=str(ADAPTED/CLASSES),trace_jar=str(trace),java=str(java),android_jar='/workspace/android-toolchain/sdk/platforms/android-37.0/android.jar',output=str(HERE/'generated'))
    assert q.generate(args)==0
    generated=read(HERE/'generated/inputs.json')
    expected=read(RAW/'source-before.json')['app/qa-app-proguard-rules.pro']
    assert generated['rules_sha256']==expected==historical['rules_sha256']
    classes=generated['compiled_test_classes'];metrics={k:v for k,v in classes.items() if '/ControlPerfMetrics' in k}
    old_metrics={k:v for k,v in historical['compiled_test_classes'].items() if '/ControlPerfMetrics' in k}
    assert metrics==old_metrics and len(metrics)==13
    assert read(RAW/'source-before.json')['app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPerfMetrics.java']=='1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e'
    source_snapshot=dict(revision=SOURCE,target_source_revision=TARGET_SOURCE,library_revision=LIBRARY,app_artifact=TARGET,files=read(RAW/'source-before.json'),capture=pin(HERE/'capture-verification.json'),raw_inventory=pin(RAW/'source-before.json'),raw_model_provenance=pin(RAW/'model-origin.json'),model_path_adapter=pin(HERE/'model-path-adapter.json'),derivation='Actual observer source/build snapshot; copied retained e4 model origin disclosed. No source mutation or model-generation claim.')
    write(HERE/'observer-source-snapshot.json',source_snapshot)
    bindings=read(OLD/'bindings.json');bindings['label']='USB semantic observer 9b752d1c built adffb568/e17 against unchanged target e4/f233 and baseline eae pairings'
    bindings['groups']['observer']=dict(input_role='Actual USB adffb568 observer; fresh TraceReferences export from captured compiled classes and hash-matched retained e4 QA models with explicit local-path adapter.',artifacts=dict(apk=captured['observer'],mapping=pin(RAW/'mapping/uiQaAndroidTest/mapping.txt.gz'),abi=pin(HERE/'generated/inputs.json'),rules=pin(HERE/'generated/rules.pro'),compiled_archive=pin(archive),source_snapshot=pin(HERE/'observer-source-snapshot.json')))
    write(HERE/'bindings.json',bindings)
    for name in ['review.py','typed/typed_review.py','typed/TypedRetrace.java','typed/omission_structure.py']:
        p=HERE/name;assert p.is_file()  # Already pinned derivation; preserve reviewed no-build typed adapter.
    # Retain unchanged control receipts, including their original absolute input bindings.
    for source,dest in [('typed/writer-control/validation.json','typed/writer-control/validation.json'),('typed/final-v8/controls/validation.json','typed/final-semantic/controls/validation.json')]:
        p=HERE/dest;p.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(OLD/source,p)
    candidate='''"""Retain validated e4 candidate provenance; bind the new USB observer separately."""
from pathlib import Path
import sys
OLD = Path(%r)
sys.path.append(str(OLD))
import prepare as original_prepare
SOURCE = original_prepare.SOURCE
LIBRARY = original_prepare.LIBRARY
BASELINE = original_prepare.BASELINE
OBSERVER = %r
ACTUAL = original_prepare.validate_packet(original_prepare.read(OLD / 'packet.json'))
APK = ACTUAL['signed_apk']['sha256']
SOURCE_HASHES = ACTUAL['files']['source-hashes.json']['sha256']
EVIDENCE = Path(ACTUAL['evidence_directory'])
assert APK == %r
'''%(str(OLD),OBSERVER,TARGET)
    (HERE/'candidate_inputs.py').write_text(candidate)
    assembly=(OLD/'assemble_acceptance.py').read_text()
    anchor="    if args.dependencies:\n        inputs['dependency_adapter'] = pin(args.dependencies)"
    assert assembly.count(anchor)==1
    assembly=assembly.replace(anchor,anchor+"\n    for name in ('capture-verification.json', 'model-path-adapter.json', 'export-receipt.json', 'candidate_inputs.py'):\n        inputs['usb_' + name] = pin(Path(__file__).resolve().parent / name)")
    (HERE/'assemble_acceptance.py').write_text(assembly)
    code={name:dict(original=pin(OLD/name),derived=pin(HERE/name),changes='none' if (OLD/name).read_bytes()==(HERE/name).read_bytes() else ('Reuse exact retained typed-reader classes with reviewed manifest/source/control gates; proof predicates unchanged' if name=='typed/typed_review.py' else 'Add four observer provenance input bindings; proof predicates unchanged')) for name in ['review.py','typed/typed_review.py','typed/TypedRetrace.java','typed/omission_structure.py','assemble_acceptance.py']}
    controls={dest:dict(retained=pin(OLD/source),copy=pin(HERE/dest),rerun=False) for source,dest in [('typed/writer-control/validation.json','typed/writer-control/validation.json'),('typed/final-v8/controls/validation.json','typed/final-semantic/controls/validation.json')]}
    write(HERE/'export-receipt.json',dict(status='FRESH_EXPORT_COMPLETE_NOT_IDENTITY_ACCEPTED',source=pin(__file__),helper=pin(helper),tool=pin(trace),java_launcher=pin(java),arguments=vars(args),raw_compiled_archive=compiled,adapted_compiled_archive=pin(archive),model_path_adapter=pin(HERE/'model-path-adapter.json'),generated_inputs=pin(HERE/'generated/inputs.json'),generated_rules=pin(HERE/'generated/rules.pro'),class_count=len(classes),metrics_classes_unchanged=metrics,changed_classfiles_vs_bf76=sorted(k for k,v in classes.items() if historical['compiled_test_classes'].get(k)!=v),removed_classfiles_vs_bf76=sorted(set(historical['compiled_test_classes'])-set(classes)),code_derivation=code,retained_controls=controls,bindings=pin(HERE/'bindings.json'),candidate_input_adapter=pin(HERE/'candidate_inputs.py'),runtime_or_abi_acceptance=False))
    print(json.dumps(dict(export_complete=True,classes=len(classes),kept_types=generated['kept_types'],metrics_classes_unchanged=len(metrics),runtime_or_abi_acceptance=False)))

if __name__=='__main__':main()
