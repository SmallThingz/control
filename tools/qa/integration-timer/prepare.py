#!/usr/bin/env python3
"""Prepare verbatim production-member JVM controls. Never compiles or runs tests."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

HERE = Path(__file__).resolve().parent
SESSION = 'app/src/main/java/dev/aicore/app/phone/PhoneSession.kt'
OWNERSHIP = 'app/src/main/java/dev/aicore/app/phone/PhoneSessionOwnership.kt'
MARKER = '/* INSERT_EXACT_PRODUCTION_MEMBERS */'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def descriptor(body):
    return {'bytes': len(body), 'sha256': hashlib.sha256(body).hexdigest()}


def select_members(body):
    text = body.decode('utf-8')
    consent = [line for line in text.splitlines(keepends=True)
               if line.startswith('    private class IntegrationConsent(')]
    require(len(consent) == 1, 'IntegrationConsent anchor changed; review extraction')
    require(consent[0].strip() ==
            'private class IntegrationConsent(val host: Presentation, val active: AtomicBoolean)',
            'IntegrationConsent shape changed; adapt fixture explicitly')
    members = {'IntegrationConsent': consent[0]}
    for name, start, end in [
        ('integrationHostResumed', '    fun integrationHostResumed(',
         '    fun cancelShellWhileForegroundOnly('),
        ('respondToIntegration', '    fun respondToIntegration(',
         '    private fun sessionActive()'),
    ]:
        require(text.count(start) == text.count(end) == 1,
                name + ': ambiguous/missing production anchors')
        begin, finish = text.index(start), text.index(end)
        require(begin < finish, name + ': production member order changed')
        members[name] = text[begin:finish]
    return members


def git(repo, *args):
    return subprocess.check_output(['git', '-C', str(repo), *args])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=HERE.parents[2])
    parser.add_argument('--candidate-source', type=Path, default=Path(SESSION),
                        help='relative to repo, or explicit isolated candidate path')
    parser.add_argument('--ownership-source', type=Path, default=Path(OWNERSHIP))
    parser.add_argument('--parent-ref', required=True,
                        help='Git revision for the original production members')
    parser.add_argument('--out', type=Path, required=True, help='new exclusive output directory')
    args = parser.parse_args()
    repo = args.repo.resolve(strict=True)
    require(not args.out.exists(), 'output already exists; preserve it and select a new path')
    pins = json.loads((HERE / 'fixture-inputs.json').read_bytes())
    require(pins['schema'] == 'INTEGRATION_TIMER_FIXTURE_INPUTS_V1', 'unknown fixture pins')
    fixture = {}
    for name in ('IntegrationApprovalTimerTest.kt', 'subject-scaffold.kt.txt'):
        fixture[name] = (HERE / name).read_bytes()
        require(descriptor(fixture[name]) == pins['files'][name], name + ': fixture bytes changed')
    tests = fixture['IntegrationApprovalTimerTest.kt']
    require(re.findall(r'@Test fun (\w+)\(', tests.decode()) == pins['test_methods'],
            'test roster changed; review and update fixture-inputs.json')
    scaffold = fixture['subject-scaffold.kt.txt'].decode()
    require(scaffold.count(MARKER) == 1, 'invalid scaffold insertion marker')
    # Resolve an immutable commit before reading any parent blobs.
    parent_commit = git(repo, 'rev-parse', '--verify', '--end-of-options',
                        args.parent_ref + '^{commit}').decode().strip()
    candidate_path = (repo / args.candidate_source).resolve(strict=True)
    ownership_path = (repo / args.ownership_source).resolve(strict=True)
    candidate = candidate_path.read_bytes()
    ownership = ownership_path.read_bytes()
    parent = git(repo, 'show', parent_commit + ':' + SESSION)
    require(git(repo, 'show', parent_commit + ':' + OWNERSHIP) == ownership,
            'ownership differs between lanes; review a paired fixture before proceeding')
    files = {'IntegrationApprovalTimerTest.kt': tests, 'PhoneSessionOwnership.kt': ownership}
    subjects = {}
    for lane, body in [('parent', parent), ('candidate', candidate)]:
        members = select_members(body)
        inserted = '\n'.join(members.values())
        generated = scaffold.replace(MARKER, inserted).encode()
        require(generated.decode().split(scaffold.split(MARKER)[0], 1)[1]
                == inserted + scaffold.split(MARKER)[1], 'member insertion altered bytes')
        for name, member in members.items():
            require(generated.count(member.encode()) == 1, name + ': not verbatim/unique in subject')
        files[lane + '-subject.kt'] = generated
        subjects[lane] = {'production_source': descriptor(body),
                          'members': {name: descriptor(value.encode()) for name, value in members.items()},
                          'generated_subject': descriptor(generated)}
    require(candidate_path.read_bytes() == candidate and ownership_path.read_bytes() == ownership,
            'source changed during preparation')
    manifest = {
        'schema': 'INTEGRATION_TIMER_JVM_PREPARATION_V1',
        'status': 'PREPARED_NOT_COMPILED_OR_EXECUTED',
        'parent_commit': parent_commit,
        'parent_source': SESSION,
        'candidate_source': str(candidate_path),
        'ownership_source': str(ownership_path),
        'subjects': subjects,
        'files': {name: descriptor(body) for name, body in files.items()},
        'fixture_inputs': descriptor((HERE / 'fixture-inputs.json').read_bytes()),
        'preparer': descriptor(Path(__file__).read_bytes()),
        'test_methods': pins['test_methods'],
        'compile_closure_each_lane': ['<lane>-subject.kt', 'PhoneSessionOwnership.kt',
                                     'IntegrationApprovalTimerTest.kt'],
        'scope': 'Verbatim selected production methods and actual pure ownership class; adapted '
                 'Handler/clock, successful claim dispatcher, JSON collector and Presentation. '
                 'Not full Android PhoneSession, provider, HTTP, Activity or memory qualification.',
    }
    files['manifest.json'] = (json.dumps(manifest, indent=2) + '\n').encode()
    args.out.mkdir(parents=True, exist_ok=False)
    for name, body in files.items():
        with (args.out / name).open('xb') as output:
            output.write(body)
        require((args.out / name).read_bytes() == body, name + ': output readback mismatch')
    print(json.dumps({'manifest': str(args.out / 'manifest.json'),
                      **descriptor(files['manifest.json'])}))


if __name__ == '__main__':
    main()
