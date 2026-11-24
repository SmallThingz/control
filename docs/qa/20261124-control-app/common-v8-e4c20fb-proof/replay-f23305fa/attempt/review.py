#!/usr/bin/env python3
"""Read frozen APK/mapping/model inputs; write an offline, never-final receipt.

Uses the repository's real qa_shared_abi parsers/resolver/checker. No Gradle,
Java, network, device, subprocess, APK copies or archive extraction.
"""
import argparse
from collections import defaultdict
from datetime import datetime, timezone
import gzip
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import sys
import tarfile
from types import SimpleNamespace
import zipfile


def sha(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for data in iter(lambda: f.read(1024 * 1024), b''):
            h.update(data)
    return h.hexdigest()


def read(path):
    with (gzip.open if str(path).endswith('.gz') else open)(path, 'rt') as f:
        return f.read()


def descriptor(name):
    primitives = dict(void='V', boolean='Z', byte='B', char='C', short='S',
                      int='I', long='J', float='F', double='D')
    name = name.strip()
    return '[' + descriptor(name[:-2]) if name.endswith('[]') else primitives.get(name, 'L' + name.replace('.', '/') + ';')


def member(text):
    text = re.sub(r'^\d+:\d+:', '', text.strip().rstrip(';'))
    text = re.sub(r':\d+(?::\d+)?$', '', text)
    if '(' in text:
        head, args = text.rstrip(')').split('(', 1)
        words = head.split()
        name = words[-1]
        result = 'void' if name in ('<init>', '<clinit>') else words[-2]
        return 'methods', name, '(' + ''.join(descriptor(x) for x in args.split(',') if x.strip()) + ')' + descriptor(result)
    words = text.split()
    return 'fields', words[-1], descriptor(words[-2])


def keep_rules(text):
    stripped = re.sub(r'(?m)^\s*#.*$', '', text).strip()
    blocks = list(re.finditer(r'-keep (class|interface|enum|@interface) ([\w.$]+)\s*\{([^}]*)\}', stripped))
    remainder = re.sub(r'-keep (class|interface|enum|@interface) ([\w.$]+)\s*\{([^}]*)\}', '', stripped)
    remainder = re.sub(r'(?m)^-keeppackagenames [\w.$]+\s*$', '', remainder)
    if remainder.strip():
        raise ValueError('Unsupported or broad generated keep rule: ' + remainder[:200])
    result = {}
    for block in blocks:
        name = descriptor(block[2])
        if name in result:
            raise ValueError('Duplicate keep class ' + name)
        result[name] = {'kind': block[1], 'members': [member(s) for s in block[3].split(';') if s.strip()]}
    if not result:
        raise ValueError('Empty generated keep surface')
    return result


def canonical(text):
    return re.sub(r'\s+', '', re.sub(r'(?m)^\s*#.*$', '', text))


def mapping(path, wanted):
    inverse = defaultdict(set)
    mapped_members = defaultdict(set)
    map_id = None
    original = renamed = None
    pending = None

    def record(frame):
        if frame is None:
            return
        original, renamed, left, right = frame
        if descriptor(original) not in wanted:
            return
        kind, name, desc = member(left)
        if '.' in name:
            declaring, name = name.rsplit('.', 1)
            if declaring != original:
                return
        mapped_members[(descriptor(original), kind, name, desc)].add((descriptor(renamed), right))

    frame_key = None
    with (gzip.open if str(path).endswith('.gz') else open)(path, 'rt') as f:
        for line in f:
            if line.startswith('# pg_map_id: '):
                map_id = line.strip().split(': ', 1)[1]
            if line.lstrip().startswith('#') or not line.strip():
                continue
            if not line.startswith(' ') and line.rstrip().endswith(':'):
                record(pending)
                pending, frame_key = None, None
                original, renamed = line.strip()[:-1].split(' -> ')
                inverse[descriptor(renamed)].add(original)
            elif original and ' -> ' in line:
                left, right = line.strip().split(' -> ')
                position = re.match(r'^(\d+:\d+):', left)
                key = (position[1], right) if position else None
                # Consecutive entries with the same residual range/name form
                # an inline stack: only the last (outermost) frame is a direct
                # member. An inlined constructor frame is not a ctor rename.
                if key is None or key != frame_key:
                    record(pending)
                    pending = None
                current = (original, renamed, left, right)
                if key is None:
                    record(current)
                else:
                    pending = current
                frame_key = key
        record(pending)
    return inverse, mapped_members, map_id


def mapping_evidence(inv, members, owner, kind, name, desc):
    values = sorted(members.get((owner, kind, name, desc), set()))
    identity_class = inv.get(owner) == {owner[1:-1].replace('/', '.')}
    # R8 omits unchanged fields/abstract methods. Absence alone proves nothing;
    # callers additionally require full original resolution, exact keep and DEX
    # signatures. Preserve the distinction in the receipt.
    return dict(class_identity=identity_class, direct_entries=[list(x) for x in values],
                no_conflicting_direct_entry=identity_class and (not values or values == [(owner, name)]),
                basis='explicit_identity_entry' if values == [(owner, name)] else 'omitted_entry_requires_exact_keep_and_original_signature' if not values else 'conflicting_direct_entry')


def dex_map_ids(path):
    ids = set()
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if re.fullmatch(r'classes\d*\.dex', name):
                for raw in re.findall(rb'~~R8(\{[^\x00]*?\})', z.read(name)):
                    marker = json.loads(raw)
                    if 'pg-map-id' in marker:
                        ids.add(marker['pg-map-id'])
    return sorted(ids)


def declaring_owners(definitions, owner, signature, kind, seen=None):
    seen = set() if seen is None else seen
    if owner in seen or owner not in definitions:
        return set()
    seen.add(owner)
    d = definitions[owner]
    if signature in getattr(d, kind):
        return {owner}
    if kind == 'methods' and signature[0] in ('<init>', '<clinit>'):
        return set()
    return set().union(*(declaring_owners(definitions, p, signature, kind, seen) for p in d.parents))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bindings', required=True)
    parser.add_argument('--output', required=True)
    args = parser.parse_args()
    bindings = json.loads(Path(args.bindings).read_text())
    stage = bindings.get('stage', 'provisional')
    if stage not in ('provisional', 'final_artifacts'):
        raise ValueError('Unknown artifact review stage')
    output = Path(args.output).resolve()
    output.mkdir(parents=True, exist_ok=True)
    # A failed rerun must not leave an earlier success receipt at this path.
    (output / 'review.json').unlink(missing_ok=True)
    errors, blockers = [], []
    artifacts = {}

    def require(condition, message):
        if not condition:
            errors.append(message)

    def artifact(key, spec):
        if spec is None:
            return None
        p = Path(spec['path']).resolve()
        actual = sha(p)
        if actual != spec['sha256']:
            raise ValueError('Frozen artifact changed: ' + key)
        artifacts[key] = dict(path=str(p), sha256=actual, bytes=p.stat().st_size)
        return p

    helper = artifact('helper', bindings['helper'])
    artifact('procedure', bindings['procedure'])
    spec = importlib.util.spec_from_file_location('qa_shared_abi', helper)
    q = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = q
    spec.loader.exec_module(q)
    paths = {label: {key: artifact(label + '.' + key, value)
                     for key, value in group['artifacts'].items()}
             for label, group in bindings['groups'].items()}
    reports, abis, keeps = {}, {}, {}
    for label, group in paths.items():
        abi = json.loads(read(group['abi']))
        abis[label] = abi
        rules = read(group['rules'])
        keeps[label] = keep_rules(rules)
        require(sha(group['rules']) == abi['rules_sha256'], label + ': ABI rules hash mismatch')
        require(sha(helper) == abi['script_sha256'], label + ': ABI helper hash mismatch')
        require(len(keeps[label]) == abi['kept_types'], label + ': kept type count mismatch')
        for kind in ('platform_jars', 'sources', 'targets'):
            for path, digest in abi[kind].items():
                require(sha(path) == digest, label + ': changed ' + kind + ' jar ' + path)
        snapshot = json.loads(read(group['source_snapshot']))
        require(snapshot['files']['app/qa-app-proguard-rules.pro'] == abi['rules_sha256'], label + ': source snapshot keep mismatch')
        models_verified, classes_verified = 0, 0
        with tarfile.open(group['compiled_archive']) as archive:
            files = {x.name: x for x in archive.getmembers() if x.isfile()}
            for path, digest in abi['models'].items():
                relative = path[path.index('app/build/'):]
                data = archive.extractfile(files[relative]).read()
                require(hashlib.sha256(data).hexdigest() == digest, label + ': archived model mismatch ' + relative)
                models_verified += 1
            for relative, digest in abi['compiled_test_classes'].items():
                suffix = '/classes/' + relative
                hits = [p for p in files if p.endswith(suffix)]
                require(len(hits) == 1, label + ': missing/ambiguous compiled class ' + relative)
                if len(hits) == 1:
                    data = archive.extractfile(files[hits[0]]).read()
                    require(hashlib.sha256(data).hexdigest() == digest, label + ': compiled class hash mismatch ' + relative)
                    classes_verified += 1
            require(len([p for p in files if p.endswith('.class')]) == len(abi['compiled_test_classes']), label + ': unexpected archived compiled class')
        reports[label] = dict(input_role=bindings['groups'][label]['input_role'],
                              source_revision=snapshot.get('control_revision', snapshot.get('revision')),
                              library_revision=snapshot.get('library_revision'),
                              models_verified=models_verified, compiled_classes_verified=classes_verified,
                              target_jars_verified=len(abi['targets']), source_jars_verified=len(abi['sources']),
                              rules_sha256=abi['rules_sha256'], kept_types=len(keeps[label]),
                              kept_package_names=re.findall(r'(?m)^-keeppackagenames ([\w.$]+)$', rules),
                              keep_methods=sum(m[0] == 'methods' for v in keeps[label].values() for m in v['members']),
                              keep_fields=sum(m[0] == 'fields' for v in keeps[label].values() for m in v['members']))
        if 'configuration' in group:
            config = group['configuration']
            if config is None:
                blockers.append(label + ': compiled app R8 configuration unavailable; source keep hash is not proof of compiled inclusion')
                reports[label]['compiled_keep_section_exact'] = None
            else:
                text = read(config)
                sections = re.findall(r'^# The proguard configuration file for the following section is ([^\n]*?/qa-app-proguard-rules\.pro)\n(.*?)^# End of content from \1\s*$', text, re.M | re.S)
                exact = len(sections) == 1 and canonical(sections[0][1]) == canonical(rules)
                require(exact, label + ': compiled QA keep section differs or is missing')
                reports[label]['compiled_keep_section_exact'] = exact
                reports[label]['compiled_keep_section_path'] = sections[0][0] if len(sections) == 1 else None

    test_path = paths['observer']['apk']
    test = q.apk(test_path)
    apps = {label: q.apk(paths[label]['apk'])[0] for label in ('baseline', 'candidate')}
    refs = {n for value in test[1] for n in q.descriptor_types(value)}
    external = refs & (apps['baseline'].keys() | apps['candidate'].keys())
    require(bool(external), 'No external types found')
    require(not any(n.startswith(('Ldev/aicore/', 'Lsmallthingz/')) for n in external), 'Observer has target implementation references')
    require(keeps['baseline'] == keeps['candidate'] == keeps['observer'], 'Generated keep surfaces changed')
    needed_types = external | keeps['observer'].keys()
    shared_jars, original_jar_paths = [], []
    for path, digest in abis['baseline']['targets'].items():
        with zipfile.ZipFile(path) as z:
            names = set(z.namelist())
            provided = sorted(n for n in needed_types if n[1:-1] + '.class' in names)
        if not provided:
            continue
        matched = {label: sorted(p for p, d in abis[label]['targets'].items() if d == digest) for label in ('candidate', 'observer')}
        require(all(matched.values()), 'Original shared jar missing/mismatched: ' + path)
        original_jar_paths.append(path)
        shared_jars.append(dict(baseline_path=path, sha256=digest, matching_paths=matched, provided_review_types=provided))
    originals, _ = q.jar_definitions(original_jar_paths)
    require(needed_types <= originals.keys(), 'Missing original jar types: ' + str(sorted(needed_types - originals.keys())))
    maps = {}
    for label in ('baseline', 'candidate'):
        group = paths[label]
        inv, members, map_id = mapping(group['mapping'], originals)
        maps[label] = (inv, members)
        dex_ids = dex_map_ids(group['apk'])
        require(bool(map_id) and dex_ids == [map_id], label + ': mapping not paired to APK R8 marker')
        require(external <= apps[label].keys(), label + ': external type absent')
        identity_errors = [n for n in external if inv.get(n) != {n[1:-1].replace('/', '.')}]
        require(not identity_errors, label + ': external original identities differ: ' + str(identity_errors))
        link_path = output / (label + '-link.json')
        android = next(p for p in abis['observer']['platform_jars'] if p.endswith('/android.jar'))
        code = q.check(SimpleNamespace(app_apk=str(group['apk']), test_apk=str(test_path), android_jar=android, output=str(link_path)))
        link = json.loads(link_path.read_text())
        require(code == 0 and link['passed'], label + ': linkage failed')
        reports[label].update(mapping_id=map_id, dex_mapping_ids=dex_ids,
                              external_original_identities_verified=len(external) - len(identity_errors),
                              link_receipt=dict(path=str(link_path), sha256=sha(link_path)),
                              linkage_missing={k: len(link[k]) for k in ('missing_types', 'missing_methods', 'missing_fields')})
    _, _, test_map_id = mapping(paths['observer']['mapping'], set())
    require(dex_map_ids(test_path) == [test_map_id], 'Observer mapping not paired to APK R8 marker')
    reports['observer']['mapping_id'] = test_map_id

    original_members = []
    for kind, records in (('methods', test[2]), ('fields', test[3])):
        for owner, name, desc in sorted(records):
            if owner not in external:
                continue
            resolved = q.resolves(originals, owner, (name, desc), kind)
            declared = sorted(declaring_owners(originals, owner, (name, desc), kind))
            require(resolved and bool(declared), 'Original member unresolved: ' + str((owner, name, desc)))
            kept = [d for d in declared if (kind, name, desc) in keeps['observer'].get(d, {}).get('members', [])]
            require(bool(kept), 'Original declaring member not exactly kept: ' + str((owner, name, desc, declared)))
            retained = {}
            for label in ('baseline', 'candidate'):
                retained[label] = []
                for d in declared:
                    evidence = mapping_evidence(*maps[label], d, kind, name, desc)
                    evidence['declaring_owner'] = d
                    evidence['compiled_exact_keep_verified'] = reports[label].get('compiled_keep_section_exact') is True
                    retained[label].append(evidence)
                require(any(x['no_conflicting_direct_entry'] for x in retained[label]), label + ': original member mapping conflict: ' + str((owner, name, desc, declared)))
            original_members.append(dict(kind=kind, owner=owner, name=name, descriptor=desc,
                                         original_declaring_owners=declared, exact_keep_owners=kept,
                                         mapping_evidence=retained))

    # Audit the entire exact keep surface, including compile-time-only annotation
    # declarations which may not survive into DEX. Never infer retention from a
    # coincidentally matching short member name.
    keep_surface = []
    for owner, rule in sorted(keeps['observer'].items()):
        row = dict(owner=owner, kind=rule['kind'], members=[], present_in_app={label: owner in app for label, app in apps.items()})
        for label, app in apps.items():
            if owner in app:
                require(maps[label][0].get(owner) == {owner[1:-1].replace('/', '.')}, label + ': kept original class identity differs ' + owner)
        for kind, name, desc in rule['members']:
            require(q.resolves(originals, owner, (name, desc), kind), 'Keep member absent from originals: ' + str((owner, name, desc)))
            status = {}
            for label, app in apps.items():
                status[label] = dict(owner_present=owner in app, member_resolves=q.resolves(app, owner, (name, desc), kind),
                                     mapping_evidence=mapping_evidence(*maps[label], owner, kind, name, desc))
                if owner in app:
                    require(status[label]['member_resolves'], label + ': exact kept member absent from DEX ' + str((owner, name, desc)))
                    require(status[label]['mapping_evidence']['no_conflicting_direct_entry'], label + ': exact kept original member renamed ' + str((owner, name, desc)))
            row['members'].append(dict(kind=kind, name=name, descriptor=desc, apps=status))
        keep_surface.append(row)

    if stage == 'provisional':
        blockers.append('Final QA673 app artifact, mapping, configuration and ABI/model bindings pending; rerun with final frozen inputs before acceptance')
    report = dict(schema=1, created_utc=datetime.now(timezone.utc).isoformat(),
                  label=bindings['label'], stage=stage, provisional=stage == 'provisional', final_acceptance=False,
                  final_artifact_review_complete=stage == 'final_artifacts' and not errors and not blockers,
                  offline_checks_passed=not errors, compiled_keep_review_complete=all(reports[x].get('compiled_keep_section_exact') is True for x in ('baseline', 'candidate')),
                  errors=errors, blockers=blockers,
                  invocation=[sys.executable, '-B', str(Path(__file__).resolve()), '--bindings', str(Path(args.bindings).resolve()), '--output', str(output)],
                  script_sha256=sha(__file__), bindings_sha256=sha(args.bindings), artifacts=artifacts,
                  groups=reports, target_types=sorted(external), shared_jars=shared_jars,
                  original_members=original_members, exact_keep_surface=keep_surface,
                  counts=dict(target_types=len(external), shared_jars=len(shared_jars),
                              original_methods=sum(x['kind'] == 'methods' for x in original_members),
                              original_fields=sum(x['kind'] == 'fields' for x in original_members),
                              inherited_original_members=sum(x['owner'] not in x['original_declaring_owners'] for x in original_members),
                              retained_keep_types={label: sum(x['present_in_app'][label] for x in keep_surface) for label in apps},
                              explicit_identity_member_entries={label: sum(all(e['basis'] == 'explicit_identity_entry' for e in x['mapping_evidence'][label]) for x in original_members) for label in apps}),
                  limits=['Offline artifact review only; no Gradle/native build or device actions.',
                          'Model snapshots are labeled by their actual provenance; later ABI generation is not a rebuilt baseline/candidate app.',
                          'No claim of access/invocation-kind, reflection, constant/resource semantics, hidden API, execution, performance, rendering or live workload compatibility.',
                          'Source/manifest/runner/toolchain freeze, signer, admission, cleanup and final device pairings remain root-owned review gates.',
                          'Mapping R8 marker IDs bind mapping to APK, but are not a cryptographic attestation of build provenance.'])
    (output / 'review.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({k: report[k] for k in ('offline_checks_passed', 'compiled_keep_review_complete', 'counts', 'errors', 'blockers')}, indent=2))
    return 1 if errors else 2 if not report['compiled_keep_review_complete'] else 0


if __name__ == '__main__':
    raise SystemExit(main())
