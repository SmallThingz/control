"""Prepare exact retained inputs on RD; no build, export, proof or acceptance."""
from pathlib import Path, PurePosixPath
import copy, gzip, hashlib, importlib.util, json, os, shutil, sys, tarfile, zipfile

HERE = Path('/mnt/downloads/dev/ai/control/.tmp/f1-fa370c-proof-heis')
R = Path('/mnt/downloads/dev/ai/control/.worktree/f1-icon-density-qa-rd')
E = R / '.tmp/qa-build-f1-icon-density-20261124'
P = E / 'packet'
OBS = Path('/mnt/downloads/dev/ai/control/.worktree/usb-lookup-observer-rd/.tmp/usb-lookup-observer-20261124')
SOURCE = 'fa370c215c4c441ea05ada59a601b2ed08c8e484'
LIBRARY = 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'
OUT = HERE / 'prepared-v2'
JAVA = '/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin/java'
R8 = '/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd/.tmp/gradle-home/caches/modules-2/files-2.1/com.android.tools.build/builder/9.5.0/a4c80a399819c3b217c52608a7d9efe96a1e937b/builder-9.5.0.jar'
R8SHA = '9345243b3461be7aa4778d064689f279d7ec3133d79c98820e6516a4571a099b'

def sha(p):
    h = hashlib.sha256()
    with Path(p).open('rb') as f:
        for b in iter(lambda: f.read(1048576), b''): h.update(b)
    return h.hexdigest()

def pin(p, expected=None):
    p = Path(p); before = p.stat(); digest = sha(p); after = p.stat()
    assert (before.st_ino, before.st_size, before.st_mtime_ns) == (after.st_ino, after.st_size, after.st_mtime_ns), p
    assert expected is None or digest == expected, (p, digest, expected)
    return dict(path=str(p), sha256=digest, bytes=after.st_size)

def read(p): return json.loads(Path(p).read_text())

def read_pinned(p, expected):
    data=Path(p).read_bytes()
    assert hashlib.sha256(data).hexdigest()==expected, ('Retained input differs',str(p))
    return json.loads(data)

RETAINED_ABIS = {'baseline':'b9d7a4a3a44351488e93a4521564d79291d1082a707a4c5fbadcea74fc0fa380', 'observer':'b4b588397d7fc55231c4dd761f384ede908333fa545ce054885d23d0c6a9789c'}
EXPORT_SHA='6edce5ccfcc03662fbdc679c8c3f42d45bfdf0c7964bbf82454a7caf8b68f663'
REVIEW_SHA='5cac4d25d3a7af2b6d075852f3e9b4d161fe4c2f1a26eac444a0d63ee2ef4411'

def write(p, value):
    p = Path(p); p.parent.mkdir(parents=True, exist_ok=True)
    with p.open('x') as f: json.dump(value, f, indent=2); f.write('\n')

def main():
    os.umask(0o077)
    OUT.mkdir()
    read_pinned(HERE/'inputs/observer-export-receipt.json',EXPORT_SHA)
    manifest_spec = pin(P/'transfer-manifest.json', '14a5e562ef74faa9765e089d871a7f3d806501faa59456a6532f29b549a14805')
    manifest = read(P/'transfer-manifest.json')
    assert manifest['source_commit'] == SOURCE and manifest['library_commit'] == LIBRARY and manifest['R'] == str(R)
    files = {}
    for name, spec in manifest['files'].items():
        path = PurePosixPath(name)
        assert not path.is_absolute() and '..' not in path.parts
        files[name] = pin(P/name, spec['sha256']); assert files[name]['bytes'] == spec['bytes']
    packet = pin(E/'packet-transfer.tar.gz', 'c4d5c8015ec710e3b4e0c0f4f1845641dbf02c0c03364a28d9f18a98718af5cd')
    assert packet['bytes'] == 1945295
    with tarfile.open(packet['path']) as t:
        seen = set()
        for m in t:
            assert m.isfile() and m.name not in seen
            seen.add(m.name); b = t.extractfile(m).read()
            assert m.name in manifest['files'] or m.name == 'transfer-manifest.json', m.name
            expected = manifest['files'].get(m.name, manifest_spec)
            assert hashlib.sha256(b).hexdigest() == expected['sha256'] and len(b) == expected['bytes']
        assert seen == set(manifest['files']) | {'transfer-manifest.json'}
    snap = read(P/'snapshot.json'); provenance = read(P/'provenance.json')
    assert snap['source_commit'] == SOURCE and snap['library_commit'] == LIBRARY and snap['blockers'] == []
    assert snap['source_unchanged'] and snap['model_generation_current_run'] and snap['model_files_unchanged_during_capture']
    assert not snap['candidate_test_classes_are_selected_observer'] and not provenance['new_observer_requested']
    assert provenance['qa_result']['exit_code'] == 0 and provenance['source_unchanged'] and provenance['old_inputs_unchanged']
    assert files['source-hashes.json']['sha256'] == files['source-hashes-end.json']['sha256'] == '946355929c6b9159a56bbc9262791f2cb52d7ec0360090e93ab8a8ba2936cf67'
    assert provenance['source_commit'] == SOURCE and provenance['library_commit'] == LIBRARY
    for name, digest in [('mapping.txt.gz','8ca791fa81217ad56558802d04ca6d976f573157be0aa85100245b3edbd5264b'),('configuration.txt.gz','8506426bb6faf9e34327464bb876ba66bcdcfa69bcb50167996cdf893aa57b3b')]:
        assert hashlib.sha256(gzip.decompress((P/name).read_bytes())).hexdigest() == digest
    delta = read(P/'native-ui-compiled-delta.json')
    assert delta['source_commit'] == SOURCE and delta['library_commit'] == LIBRARY and delta['changed_outside_family'] == []
    families = {}
    for side in ('old', 'new'):
        spec = delta[side+'_runtime_jar']; pin(spec['path'],spec['sha256'])
        with zipfile.ZipFile(spec['path']) as z:
            families[side] = {n: hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist() if n.endswith('.class')}
            assert len(families[side]) == delta[side+'_class_count']
            for name,row in delta['family'].items():
                assert families[side][name] == row[side]['sha256'] and len(z.read(name)) == row[side]['bytes']
    changed = {n for n in set(families['old'])|set(families['new']) if families['old'].get(n)!=families['new'].get(n)}
    assert changed == set(delta['changed_classes']) and all(n.startswith('smallthingz/ui/components/NativeStandardIconButtonView') for n in changed)
    helper = HERE/'inputs/qa_shared_abi.py'; pin(helper,'e9570ca724a373df5f9e543cbbe51b2db7e82a90ca5968ecc208fba4d1318203')
    spec = importlib.util.spec_from_file_location('qa_shared_abi', helper); q=importlib.util.module_from_spec(spec);sys.modules[spec.name]=q;spec.loader.exec_module(q)
    observations = read(OBS/'proof-packet/observed-model-jar-hashes.json')
    known = {}
    for row in observations:
        assert row['stable_during_hash'];known.setdefault(row['sha256'],[]).append(row['path'])
    for suffix,digest in [('android.jar','bf1b4387cc7ca94fc6ef684f040d9d16fbf16248e181819f020736ea2053f177'),('optional/android.test.base.jar','39cba5b2c198aadcbefc450fd0edd3e913162236669043dd634bc3eb196a7c4d'),('optional/android.test.runner.jar','9d37c9386454ac3e530a8a8ddce897524b573ff6f19cf30d68fb586984e367d5')]:
        known.setdefault(digest,[]).append('/home/a/.android/sdk/platforms/android-37.0/'+suffix)
    jar_pins = {}; path_rows = []
    def resolve(old,digest):
        candidates=sorted(set(known.get(digest,[])));assert candidates, ('Missing exact RD JAR',old,digest)
        path=candidates[0]
        if path not in jar_pins:jar_pins[path]=pin(path,digest)
        path_rows.append(dict(original=old,actual=jar_pins[path]));return path
    for label in ('baseline','observer'):
        src=HERE/'inputs'/(label+'-abi-inputs.json'); raw=read_pinned(src,RETAINED_ABIS[label]); adapted=copy.deepcopy(raw)
        for key in ('sources','targets','platform_jars'):
            adapted[key]={resolve(p,h):h for p,h in raw[key].items()}
            assert sorted(adapted[key].values())==sorted(raw[key].values()), 'Duplicate identity collapse'
        assert {k:v for k,v in adapted.items() if k not in ('sources','targets','platform_jars')} == {k:v for k,v in raw.items() if k not in ('sources','targets','platform_jars')}
        write(OUT/(label+'-abi-inputs.json'),adapted)
    # Fresh candidate model/class inventory only. No TraceReferences execution.
    model_root=OUT/'candidate-models'; members=read(P/'app-test-models-classes.tar.gz.members.json')
    with tarfile.open(P/'app-test-models-classes.tar.gz') as t:
        seen=set(); classes={}; models={}
        for m in t:
            path=PurePosixPath(m.name);assert m.isfile() and not path.is_absolute() and '..' not in path.parts and m.name not in seen and m.name in members
            seen.add(m.name);b=t.extractfile(m).read();row=members[m.name]
            assert len(b)==row['bytes'] and hashlib.sha256(b).hexdigest()==row['sha256']
            if m.name.endswith('.xml'):
                dest=model_root/m.name;dest.parent.mkdir(parents=True,exist_ok=True);dest.write_bytes(b);models[str(dest)]=row['sha256']
            elif m.name.endswith('.class'):
                assert '/classes/' in m.name;classes[m.name.split('/classes/',1)[1]]=row['sha256']
            else:raise AssertionError('Unexpected compiled member '+m.name)
        assert seen==set(members)
    test_dir=model_root/'app/build/intermediates/android_test_lint_model/uiQa/generateUiQaAndroidTestLintModel'
    app_dir=P/'resolved-model'
    app=q.runtime_model(app_dir);test=q.runtime_model(test_dir)
    dep=read(P/'resolved-model/final-shared-jar-proof.json')
    assert dep['source_commit']==SOURCE and dep['library_commit']==LIBRARY and dep['blockers']==[] and dep['model_files_unchanged_during_capture']
    app_rows={r['final_runtime_jar_path']:r for r in dep['runtime_jars']}
    targets={p:pin(p)['sha256'] for paths in app.values() for p in paths}
    assert set(targets)==set(app_rows)
    for p,h in targets.items():assert app_rows[p]['actual_sha256']==h and app_rows[p]['jar_unchanged_after_hash']
    sources={p:pin(p)['sha256'] for name,paths in test.items() if name not in app for p in paths}
    for name,spec in dep['model_files'].items():
        pin(app_dir/name,spec['sha256']);models[str(R/'app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel'/name)]=spec['sha256']
    # The archive contains four test models; captured app models are bound separately.
    archive=OUT/'candidate-compiled-models.tar.gz'
    with tarfile.open(archive,'w:gz') as dest,tarfile.open(P/'app-test-models-classes.tar.gz') as src:
        for member in src:dest.addfile(member,src.extractfile(member))
        for name in dep['model_files']:
            dest.add(app_dir/name,arcname='app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel/'+name,recursive=False)
    platform=read(OUT/'observer-abi-inputs.json')['platform_jars']
    rules=pin(P/'qa-app-proguard-rules.pro','10e2abe6308fb4dc2cf7c2e9420e8cf44a06c779ed31620517313a68ea7515ee')
    pin(HERE/'original-code/review.py',REVIEW_SHA)
    review_spec=importlib.util.spec_from_file_location('retained_review',HERE/'original-code/review.py');review_module=importlib.util.module_from_spec(review_spec);review_spec.loader.exec_module(review_module)
    candidate=dict(script_sha256=pin(helper)['sha256'],models=models,compiled_test_classes=classes,source_classfiles=len(classes),sources=sources,targets=targets,platform_jars=platform,rules_sha256=rules['sha256'],kept_types=len(review_module.keep_rules(Path(rules['path']).read_text())),derivation='Fresh candidate resolved model/JAR and compiled-class inventory. Kept surface bound to unchanged compiled rules; no new TraceReferences/export executed or claimed.')
    write(OUT/'candidate-abi-inputs.json',candidate)
    write(OUT/'candidate-source-snapshot.json',dict(revision=SOURCE,library_revision=LIBRARY,files=read(P/'source-hashes.json'),capture=manifest_spec))
    dependency=dict(source_commit=SOURCE,source_worktree=str(R),source_hashes_sha256=files['source-hashes.json']['sha256'],mapping_sha256=manifest['run_binding']['mapping_sha256'],capture_receipt=files['resolved-model/final-shared-jar-proof.json'],models={name:dict(**pin(app_dir/name),rd_path=row['path']) for name,row in dep['model_files'].items()},runtime_jars=targets)
    write(OUT/'final-dependencies.json',dependency)
    write(OUT/'path-adapter.json',dict(semantics='Only retained ABI runtime/platform path keys changed; all digests/classes/models/rules/reference-export metadata and original archives unchanged. Paths refer to independently hash-verified RD originals.',paths=path_rows,jars=jar_pins,original_abis={x:pin(HERE/'inputs'/(x+'-abi-inputs.json'),RETAINED_ABIS[x]) for x in ('baseline','observer')},adapted_abis={x:pin(OUT/(x+'-abi-inputs.json')) for x in ('baseline','observer')},observer_export_reused=pin(HERE/'inputs/observer-export-receipt.json',EXPORT_SHA),new_observer_export=False))
    write(OUT/'capture-verification.json',dict(status='CAPTURE_AND_INPUT_PREPARATION_ONLY_SIGNED_ARTIFACT_PENDING',packet=packet,manifest=manifest_spec,files=files,source_commit=SOURCE,library_commit=LIBRARY,changed_native_ui_classes=sorted(changed),candidate_test_classes=len(classes),candidate_runtime_jars=len(targets),candidate_test_only_jars=len(sources),actual_native_ui_runtime=delta['new_runtime_jar'],new_observer_export=False,accepted=False))
    print(json.dumps(dict(prepared=str(OUT),candidate_classes=len(classes),runtime_jars=len(targets),signed_and_proof_pending=True)))

if __name__=='__main__':main()
