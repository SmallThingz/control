"""Build-artifact checks only. Never imports or executes Android fixture code."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import zipfile

BASE_APP = 'c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f'
BASE_LIB = '40b5aaf710af213eee30a5b2da619ee18d1e5da7'
OBSOLETE = '407908b086c27481bb450b0013787035001e5367'
ROLE_DEFECTIVE = 'e8d8f6540b4ec9c2f127abcef30ee18a25115161'
PKG = 'app.smallthingz.control.nativeui.tests'
RUNNER = 'smallthingz.ui.components.NativeOutlineFloatingRunner'
ACTIVITY = 'smallthingz.ui.components.NativeMenuAccessibilityTestActivity'
CLASS = 'smallthingz.ui.components.NativeButtonOutlineLayoutIntegrationTest'
METHODS = [
    'customButtonAndContentProvidersRemainIndependentAndReturnToOwnedRefreshes',
    'failedReturnToOwnedProviderCannotReuseAPreviousLayoutKey',
    'intermediateExternalOutlineRefreshCannotReuseAnOlderLayoutKey',
    'ownedQueriesRepeatOnlyForChangedGeometryOrDensity',
    'privateFontAndRtlContextsKeepLayoutClippingActionsAndRole',
]
PREFIX = 'src/androidTest/java/smallthingz/ui/components/'

def sha(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def git(root, *args):
    return subprocess.check_output(['git', '--no-optional-locks', *args], cwd=root, text=True).strip()

def record(path):
    path = Path(path)
    before = path.stat()
    digest = sha(path)
    after = path.stat()
    assert (before.st_ino, before.st_size, before.st_mtime_ns) == (after.st_ino, after.st_size, after.st_mtime_ns)
    return {'path': str(path), 'bytes': after.st_size, 'sha256': digest}

def check_bound(binding):
    assert binding['schema'] == 1 and binding['state'] == 'BOUND_CORRECTED_SOURCE'
    assert binding['root_build_authorized'] and binding['library_review_clear']
    assert binding['root_authorization_reference']
    for key in ('source_commit', 'library_commit'):
        assert re.fullmatch('[0-9a-f]{40}', binding[key] or '')
    assert binding['library_commit'] not in (OBSOLETE, ROLE_DEFECTIVE, BASE_LIB)
    assert binding['base_control_commit'] == BASE_APP and binding['base_library_commit'] == BASE_LIB
    for key in ('library_freeze', 'review_receipt', 'launch_helper'):
        item = binding[key]
        assert item and sha(item['path']) == item['sha256'], key
    assert binding['package'] == PKG and binding['runner'] == RUNNER
    assert binding['private_activity'] == ACTIVITY and binding['test_class'] == CLASS
    assert binding['expected_fixture_lifetimes'] == 8

def source_preflight(binding, root, qa, library, output, save):
    check_bound(binding)
    app, lib = binding['source_commit'], binding['library_commit']
    assert git(root, 'rev-parse', 'HEAD') == app
    assert git(root, 'rev-parse', 'HEAD^') == binding['source_parent_commit']
    assert git(root, 'diff', '--name-only', BASE_APP, app).splitlines() == ['third_party/native-ui/source.json']
    assert not git(root, 'status', '--porcelain', '--untracked-files=no')
    assert git(library, 'rev-parse', 'HEAD') == lib
    freeze = json.loads(Path(binding['library_freeze']['path']).read_text())
    assert freeze['source_commit'] == lib and git(library, 'rev-parse', 'HEAD^{tree}') == freeze['source_tree']
    assert freeze['production_base'] == BASE_LIB and freeze['source_parent'] == ROLE_DEFECTIVE and freeze['production_all_bytes_equal']
    assert not git(library, 'status', '--porcelain', '--untracked-files=all')
    assert git(library, 'merge-base', BASE_LIB, lib) == BASE_LIB
    changed = git(library, 'diff', '--name-only', BASE_LIB, lib).splitlines()
    assert sorted(changed) == sorted(binding['expected_test_source_hashes'])
    assert all(sha(library / name) == value for name, value in binding['expected_test_source_hashes'].items())
    assert sha(root / 'third_party/native-ui/source.json') == binding['source_pin_sha256']
    pin = json.loads((root / 'third_party/native-ui/source.json').read_text())
    assert pin['base_commit'] == lib and all(sha(library / name) == value for name, value in pin['files'].items())
    actual_inputs = {'build.gradle', 'gradle.properties'} | {p.relative_to(library).as_posix() for p in (library / 'src').rglob('*') if p.is_file()}
    assert set(pin['files']) == actual_inputs
    handoff_path = qa / 'completed-handoff.json'
    assert sha(handoff_path) == binding['qa_handoff_sha256']
    handoff = json.loads(handoff_path.read_text())
    assert handoff['source_commit'] == BASE_APP and handoff['library_commit'] == BASE_LIB
    baseline_pin = handoff['source_pin']
    assert sha(baseline_pin['path']) == baseline_pin['sha256']
    baseline = json.loads(Path(baseline_pin['path']).read_text())['files']
    main = {name: value for name, value in baseline.items() if name.startswith('src/main/')}
    assert len(main) == binding['production_source_files'] == 782
    assert {name: value for name, value in pin['files'].items() if name.startswith('src/main/')} == main
    assert all(pin['files'][name] == baseline[name] for name in ('build.gradle', 'gradle.properties', 'src/androidTest/AndroidManifest.xml'))
    test_text = (library / (PREFIX + 'NativeButtonOutlineLayoutIntegrationTest.kt')).read_text()
    assert sorted(re.findall(r'@Test\s+fun\s+(\w+)\s*\(', test_text)) == sorted(METHODS)
    contract = (library / (PREFIX + 'NativeOutlineFloatingContract.java')).read_text()
    method_block = re.search(r'String\[\] METHODS\s*=\s*\{(.*?)\};', contract, re.S).group(1)
    assert re.findall(r'"([A-Za-z0-9_]+)"', method_block) == METHODS
    assert re.search(r'EXPECTED_FIXTURES\s*=\s*8\s*;', contract)
    assert 'PRODUCTION_REVISION = "' + BASE_LIB + '"' in contract
    # The existing signer must be present before AGP runs; never create a replacement key.
    assert Path('/home/a/.android/debug.keystore').is_file()
    initial = {name: sha(root / name) for name in git(root, 'ls-files', '-z').split('\0') if name}
    protected_items = [handoff_path, Path(baseline_pin['path'])]
    protected_items += [Path(handoff[key]['path']) for key in ('raw_apk', 'signed_apk', 'mapping', 'configuration', 'native_ui_jar')]
    protected_items += [Path(handoff['release'][key]['path']) for key in ('signed_apk', 'source_receipt')]
    protected = {str(path): sha(path) for path in protected_items}
    assert sha(handoff['native_ui_jar']['path']) == binding['production_runtime_jar_sha256']
    save('production-source-equivalence.json', {'production_commit': BASE_LIB, 'test_commit': lib, 'main_source_files': len(main), 'main_sources': main, 'changed_paths': changed, 'build_configuration_and_test_manifest_unchanged': True, 'all_production_source_bytes_identical': True})
    save('corrected-source-binding.json', binding)
    return initial, pin, protected

def jar_classes(path):
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        assert len(names) == len(set(names))
        return {name: {'bytes': archive.getinfo(name).file_size, 'sha256': hashlib.sha256(archive.read(name)).hexdigest()} for name in names if name.endswith('.class')}

def production_classes(binding, build, qa, save):
    reference = qa / 'runtime-jars/native-ui-release-runtime.jar'
    assert sha(reference) == binding['production_runtime_jar_sha256']
    baseline = jar_classes(reference)
    assert len(baseline) == binding['production_classes'] == 2005
    release = build / 'intermediates/runtime_library_classes_jar/release/bundleLibRuntimeToJarRelease/classes.jar'
    debug = build / 'intermediates/runtime_library_classes_dir/debug/bundleLibRuntimeToDirDebug'
    release_classes = jar_classes(release)
    debug_classes = {path.relative_to(debug).as_posix(): {'bytes': path.stat().st_size, 'sha256': sha(path)} for path in debug.rglob('*.class')}
    result = {'production_commit': BASE_LIB, 'test_commit': binding['library_commit'], 'baseline': record(reference), 'release_jar': record(release), 'fixture_runtime_directory': str(debug), 'baseline_class_count': len(baseline), 'release_class_count': len(release_classes), 'fixture_runtime_class_count': len(debug_classes), 'release_differences': sorted(name for name in set(baseline) | set(release_classes) if baseline.get(name) != release_classes.get(name)), 'fixture_runtime_differences': sorted(name for name in set(baseline) | set(debug_classes) if baseline.get(name) != debug_classes.get(name)), 'class_inventory': baseline, 'all_class_bytes_identical': baseline == release_classes == debug_classes}
    save('production-class-equivalence.json', result)
    assert result['all_class_bytes_identical'], 'Actual fixture/main production classes differ from sealed40 app; preserve and investigate, never waive.'
    return result

def element_blocks(lines, kind):
    blocks = []
    for index, line in enumerate(lines):
        if re.match(r'E: ' + re.escape(kind) + r'(?:\s|$)', line.lstrip()):
            indent = len(line) - len(line.lstrip())
            block = []
            for following in lines[index + 1:]:
                if following.strip() and len(following) - len(following.lstrip()) <= indent:
                    break
                if len(following)-len(following.lstrip()) == indent+2 and following.lstrip().startswith('A: '):
                    block.append(following)
            blocks.append('\n'.join(block))
    return blocks

def raw_attribute(block, name):
    found = re.findall(r'A: (?:android:|http://schemas.android.com/apk/res/android:)' + re.escape(name) + r'(?:\([^)]*\))?=(.*)$', block, re.M)
    assert len(found) == 1, name
    return found[0].strip()

def quoted_attribute(block, name):
    return re.match(r'"([^"]+)"', raw_attribute(block, name)).group(1)

def audit_manifest(lines):
    blocks = element_blocks(lines, 'instrumentation')
    assert len(blocks) == 1
    assert quoted_attribute(blocks[0], 'name') == RUNNER and quoted_attribute(blocks[0], 'targetPackage') == PKG
    hosts = [block for block in element_blocks(lines, 'activity') if quoted_attribute(block, 'name') == ACTIVITY]
    assert len(hosts) == 1
    assert re.fullmatch(r'(?:false|\(type 0x12\)0x0|"false"(?: \(Raw: "false"\))?)', raw_attribute(hosts[0], 'exported'))
    application = element_blocks(lines, 'application')
    assert len(application) == 1
    assert re.fullmatch(r'(?:true|\(type 0x12\)0xffffffff|"true"(?: \(Raw: "true"\))?)', raw_attribute(application[0], 'debuggable'))
    test_only = [line for line in lines if re.search(r'A: (?:android:|http://schemas.android.com/apk/res/android:)testOnly(?:\(|=)', line)]
    assert not test_only or all('(type 0x12)0x0' in line or '="false"' in line or line.rstrip().endswith('=false') for line in test_only)
    return {'actual_package': PKG, 'actual_target_package': PKG, 'actual_runner': RUNNER, 'private_activity': ACTIVITY, 'private_activity_exported': False, 'debuggable': True, 'test_only_attribute_present': bool(test_only)}

def audit_packaged_classes(apk, output, sdk, run, save):
    dexdir = output / 'dex'
    dexdir.mkdir()
    descriptors = set()
    dex_records = []
    with zipfile.ZipFile(apk) as archive:
        names = [name for name in archive.namelist() if re.fullmatch(r'classes(?:\d+)?\.dex', name)]
        assert names
        for name in sorted(names):
            path = dexdir / name
            with path.open('xb') as stream:
                stream.write(archive.read(name))
            label = 'packaged-' + path.stem
            run(label, [str(sdk / 'dexdump'), '-f', str(path)])
            raw = (output / 'logs' / (label + '.log')).read_bytes()
            descriptors.update(value.decode('utf-8') for value in re.findall(rb"Class descriptor\s*:\s*'([^']+)'", raw))
            dex_records.append(record(path))
    required = {'L' + name.replace('.', '/') + ';' for name in (RUNNER, CLASS, ACTIVITY, 'smallthingz.ui.components.NativeOutlineFloatingContract')}
    save('packaged-class-presence.json', {'dex_files': dex_records, 'required_descriptors': sorted(required), 'all_required_present': required <= descriptors, 'total_class_descriptors': len(descriptors), 'android_execution': False})
    assert required <= descriptors
