#!/usr/bin/env python3
"""Compile actual frozen/candidate lookup bodies against counted host API doubles; no Android/device."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

HERE = Path(__file__).resolve().parent
PERF = 'app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalPerfTest.java'
BASE_SHA = 'f2b48d1f107b6523aabfaad9096222c96394e732fe09141245fce9803837179a'
CANDIDATE_SHA = '3d46e187977a15039999dec942a086839ec2e47f38a74f42687a6a216ffd3524'
JAVAC = '/workspace/android-toolchain/jdk/bin/javac'
JAVA = '/workspace/android-toolchain/jdk/bin/java'


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def method(source, signature):
    start = source.index(signature)
    brace = source.index('{', start)
    depth = 1
    pos = brace + 1
    while depth:
        depth += (source[pos] == '{') - (source[pos] == '}')
        pos += 1
    return source[start:pos]


def extracted(source, name, batched):
    region = source[source.index('    private boolean home()'):source.index('    private void owned()')]
    constants = '\n'.join(re.findall(r'^    private static final String(?:\[\])? (?:ID|APPLY|THEMES).*?;$', source, re.M))
    # All predicate, matching, enabled and equality method bodies remain exact source bytes.
    helpers = '\n'.join(method(source, signature) for signature in
        ('    private static boolean enabled(', '    private static boolean same(', '    private static void check('))
    query = 'new SemanticSnapshot().find(resource, editor)' if batched else 'find(resource, editor)'
    pair = ('SemanticSnapshot snapshot=new SemanticSnapshot(); return Arrays.asList(snapshot.find(a,ae),snapshot.find(b,be));'
            if batched else 'return Arrays.asList(find(a,ae),find(b,be));')
    return ('class ' + name + ' implements Lookup {\nActivity activity;\n' +
            name + '(Activity activity){this.activity=activity;}\n' + constants + '\n' + region + helpers + '\n' +
            'public boolean homeState(){return home();}\npublic boolean settingsState(){return emptySettings();}\n' +
            'public String themeState(){return selectedTheme();}\n' +
            'public View query(String resource,boolean editor){return '+query+';}\n' +
            'public View direct(String resource,boolean editor){return find(resource,editor);}\n' +
            'public List<View> pair(String a,boolean ae,String b,boolean be){'+pair+'}\n' +
            'public boolean freshEnabled(View view){return enabled(view);}\n}\n')


def run_case(output, name, baseline, candidate, fixture, expected_success):
    folder = output / name
    folder.mkdir()
    java = fixture.replace('// @@LOOKUP_CLASSES@@', extracted(baseline, 'FrozenLookup', False) +
                           extracted(candidate, 'CandidateLookup', True))
    source = folder / 'LookupControls.java'
    source.write_text(java)
    classes = folder / 'classes'
    classes.mkdir()
    result = {'name':name, 'candidate_sha256':sha(candidate.encode()), 'fixture_java_sha256':sha(java.encode()),
              'expected_success':expected_success}
    for key, argv in (
        ('compile', [JAVAC, '-encoding', 'UTF-8', '-d', str(classes), str(source)]),
        ('controls', [JAVA, '-cp', str(classes), 'LookupControls'])):
        run = subprocess.run(argv, capture_output=True)
        (folder / (key+'.stdout.txt')).write_bytes(run.stdout)
        (folder / (key+'.stderr.txt')).write_bytes(run.stderr)
        result[key] = {'argv':argv, 'exit_code':run.returncode,
                       'stdout_sha256':sha(run.stdout), 'stderr_sha256':sha(run.stderr)}
        if key == 'compile' and run.returncode != 0:
            break
    summary = re.findall(r'RESULT passed=(\d+) failed=(\d+)', run.stdout.decode(errors='replace'))
    result['summary'] = summary[-1] if summary else None
    result['control_passed'] = result['compile']['exit_code'] == 0 and bool(summary) and (
        run.returncode == 0 and int(summary[-1][1]) == 0 if expected_success
        else run.returncode != 0 and int(summary[-1][1]) > 0)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output-name', default='host-controls-01')
    parser.add_argument('--positive-only', action='store_true')
    args = parser.parse_args()
    assert re.fullmatch(r'host-controls-\d{2}', args.output_name)
    baseline = (HERE/'baseline-ControlPhysicalPerfTest.java').read_text()
    candidate = (HERE/'source'/PERF).read_text()
    assert sha(baseline.encode()) == BASE_SHA and sha(candidate.encode()) == CANDIDATE_SHA
    # Freeze all workload/action/reveal code and all ownership/metrics/export code outside the delta.
    assert baseline[:baseline.index('    private boolean home()')] == candidate[:candidate.index('    private boolean home()')]
    assert baseline[baseline.index('    private void owned()'):] == candidate[candidate.index('    private void owned()'):]
    for signature in ('    private boolean selected(', '    private View find('):
        assert method(baseline, signature) == method(candidate, signature)
    fixture = (HERE/'host_fixture.java').read_text()
    output = HERE/args.output_name
    output.mkdir(mode=0o700)
    cases = [('exact-positive', candidate, True)]
    if not args.positive_only:
        cases += [
            ('duplicate-guard-negative', candidate.replace('check(found == null, "Ambiguous semantic control: " + resource);', '/* deliberately removed duplicate guard */'), False),
            ('view-clickable-negative', candidate.replace('clickable = !editor && (node.isClickable() || view.isClickable());', 'clickable = !editor && node.isClickable();'), False),
            ('editor-hint-negative', candidate.replace('hint = editor ? copy(node.getHintText()) : null;', 'hint = editor ? copy(node.getText()) : null;'), False),
            ('null-parent-negative', candidate.replace('if (node != null) try { nodes.add(new SemanticNode(view, node)); }', 'if (node == null) return;\n            if (node != null) try { nodes.add(new SemanticNode(view, node)); }'), False),
            ('repeated-home-walk-negative', candidate.replace('return snapshot.find("rc_settings_title", false) != null && snapshot.find("rc_home_start", false) != null;', 'return find("rc_settings_title", false) != null && find("rc_home_start", false) != null;'), False),
            ('cross-call-cache-negative', candidate.replace('private List<SemanticNode> nodes;', 'private static List<SemanticNode> nodes;'), False),
        ]
    rows = [run_case(output, name, baseline, code, fixture, expected) for name,code,expected in cases]
    result = dict(schema='control-observer-source-differential-v1', baseline_sha256=BASE_SHA,
                  candidate_sha256=CANDIDATE_SHA, fixture_source_sha256=sha(fixture.encode()),
                  harness_sha256=sha(Path(__file__).read_bytes()), cases=rows,
                  all_controls_passed=all(r['control_passed'] for r in rows),
                  workload_prefix_and_ownership_metrics_suffix_byte_identical=True,
                  device_executed=False, android_build_executed=False,
                  limits='Counted host API doubles execute actual extracted Java bodies. No Android semantics, timing, ABI or universal side-effecting-provider equivalence claim.')
    (output/'result.json').write_text(json.dumps(result,indent=2)+'\n')
    print(json.dumps(result,indent=2))
    return 0 if result['all_controls_passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
