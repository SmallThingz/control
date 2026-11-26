"""Read-only direct-parent audit of an existing APK and its actual R8 mapping."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import sys
import zipfile
from platform_stubs import classify_overlaps, mapping_stubs, verify_mapping_identity

PARSER_SHA = 'f8652b52ed7bdf8b25d8d188def731a47ff4d30a6c61381c0fda991a91ebfdf2'


def measure(path):
    path = Path(path)
    if path.is_symlink() or not path.is_file():
        raise ValueError('Expected regular nonsymlink input')
    with path.open('rb') as f:
        before = os.fstat(f.fileno())
        h = hashlib.sha256()
        for part in iter(lambda: f.read(1048576), b''):
            h.update(part)
        after = os.fstat(f.fileno())
    if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) != (
            after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns):
        raise ValueError('Input changed while hashing')
    return {'path': str(path), 'bytes': after.st_size, 'sha256': h.hexdigest()}


def main():
    p = argparse.ArgumentParser()
    for name in ('apk', 'android-jar', 'mapping', 'parser', 'output'):
        p.add_argument('--' + name, type=Path, required=True)
    p.add_argument('--source-commit', required=True)
    a = p.parse_args()
    if not re.fullmatch('[0-9a-f]{40}', a.source_commit):
        raise ValueError('Invalid source identity')
    if a.output.exists():
        raise ValueError('Output already exists')
    inputs = {n: measure(getattr(a, n)) for n in ('apk', 'android_jar', 'mapping', 'parser')}
    if inputs['parser']['sha256'] != PARSER_SHA:
        raise ValueError('Unexpected declaration parser')
    spec = importlib.util.spec_from_file_location('retained_abi', a.parser)
    m = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = m
    spec.loader.exec_module(m)
    platform, _ = m.jar_definitions([a.android_jar])
    app, _, _, _ = m.apk(a.apk)
    if not app:
        raise ValueError('Empty app declarations')
    markers = []
    with zipfile.ZipFile(a.apk) as z:
        if len(z.namelist()) != len(set(z.namelist())):
            raise ValueError('Duplicate APK entry')
        for name in z.namelist():
            if re.fullmatch(r'classes(?:[0-9]+)?\.dex', name):
                found = re.findall(rb'~~R8(\{[^\x00]*?\})', z.read(name))
                if len(found) != 1:
                    raise ValueError('Missing or ambiguous R8 DEX marker')
                markers.append(json.loads(found[0]))
    mapping = a.mapping.read_text()
    map_id = verify_mapping_identity(mapping, markers)
    recognized, rejected = classify_overlaps(app, platform, mapping_stubs(mapping))
    graphs = {'packaged': {**platform, **app}, 'sdk_effective': {**app, **platform}}
    missing, access = {}, {}
    for name, definitions in graphs.items():
        missing[name] = [{'child': child, 'parent': parent} for child, row in sorted(app.items())
                         for parent in row.parents if parent not in definitions]
        access[name] = m.inheritance_access_errors(app, definitions)
    if inputs != {n: measure(getattr(a, n)) for n in inputs}:
        raise ValueError('Inputs changed during audit')
    report = {'passed': not rejected and not any(missing.values()) and not any(access.values()),
              'source_commit': a.source_commit, **inputs, 'mapping_id': map_id, 'r8_markers': markers,
              'app_classes': len(app), 'app_direct_edges': sum(len(x.parents) for x in app.values()),
              'recognized_minimal_api_stub_declarations': recognized, 'rejected_platform_overlaps': rejected,
              'missing_direct_parents': missing, 'inaccessible_parents': access,
              'auditor': measure(Path(__file__).resolve()),
              'classifier': measure(Path(__file__).with_name('platform_stubs.py').resolve()),
              'qa_apk_used': False, 'qa_keep_rules_used': False, 'android_execution': False,
              'scope': 'All actual app superclass/interface edges checked with both packaged and SDK-preferred definitions. Minimal platform overlap recognition requires exact identity/synthetic mapping, linked R8 map ID, public matching parents/type kind and clinit-only declarations. This does not inspect initializer bytecode, prove API-level availability, member access, runtime class-loader behavior, reflection or successful startup.'}
    with a.output.open('x') as f:
        json.dump(report, f, indent=2, sort_keys=True)
        f.write('\n'); f.flush(); os.fsync(f.fileno())
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    sys.exit(main())
