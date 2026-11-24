from pathlib import Path
import hashlib, json

E = Path('/workspace/control/.tmp/control-private-observer-e4-20261124')
original = E / 'sign-observer.py'
source = original.read_text()
ns = {}
prefix = source[:source.index('assert RAW.stat().st_size')]
prefix = prefix.replace('SCRATCH.mkdir(mode=0o700)', 'assert SCRATCH.is_dir()')
exec(compile(prefix, str(original), 'exec'), ns)
save_new = ns['save']

def retained_run(name, argv):
    receipt = json.loads((E / (name + '-result.json')).read_text())
    output = E / (name + '.txt')
    assert receipt['argv'] == argv and receipt['exit_code'] == 0
    assert receipt['output_sha256'] == ns['digest'](output)
    return output.read_text()

def save_preserving(name, value):
    p = E / name
    if p.exists():
        assert json.loads(p.read_text()) == value
    else:
        save_new(name, value)

ns.update(run=retained_run, save=save_preserving)
assert ns['digest'](ns['RAW']) == ns['RAW_SHA']
assert ns['digest'](ns['QA']) == ns['QA_SHA']
save_new('audit-metadata-reconciliation.json', {
    'original_script_sha256': hashlib.sha256(original.read_bytes()).hexdigest(),
    'original_failure_log_sha256': ns['digest'](E / 'sign-driver.log'),
    'original_failure': 'Metadata export expected minSdkVersion but aapt emits sdkVersion; original TypeError retained.',
    'signing_exit_code': json.loads((E / 'signing-exit.json').read_text())['exit_code'],
    'signing_repeated': False, 'public_commands_repeated': False,
    'retained_public_results_verified': True,
    'correction': 'Accept either tool spelling for the same minimum SDK field; no semantic gate changed.'})
tail = source[source.index("public = run('signer-verification'"):]
old = 'r"minSdkVersion:\'([^\']+)\'"'
new = 'r"(?:minSdkVersion|sdkVersion):\'([^\']+)\'"'
assert tail.count(old) == 1
tail = tail.replace(old, new)
exec(compile(tail, str(E / 'retained-public-audit-tail'), 'exec'), ns)
