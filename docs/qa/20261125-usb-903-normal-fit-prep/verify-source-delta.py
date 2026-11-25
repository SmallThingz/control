"""Source-only controls; never import/execute a driver or touch a device."""
import ast
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PINNED_ORIGINALS = {
    'settings-close-root-v4-903.py': 'a8f2078babb9ffd25448a8dfe07dbf1f9395794cb84a82d28616eb51b82375d6',
    'root-903-normal-fit-01.py': '455660ee722a37cf1b8f57e17b640b075c1f848061b95eafdec750c7402e2a68',
    'root-903-continue-01.py': '555a4dba4a36d098cff9b9d225c85e17e3771b1e7c2cd99b4428af968be490a9',
}
DRIVER = '86fb2372d9fe9793280997296ecf1ceaf115c56ac8e6b1ab09a8c02b7c6df786'
PROFILE = 'f12cab01be7b4a89bb29d22cafb6ff1c705866d62540b488fd84edd1036540b6'

def sha(raw):
    return hashlib.sha256(raw).hexdigest()

def functions(source):
    tree = ast.parse(source)
    return [(n.name, ast.get_source_segment(source, n)) for n in ast.walk(tree)
            if isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef))]

bindings = json.loads((ROOT / 'source-bindings.json').read_text())
assert set(bindings) == set(PINNED_ORIGINALS)
checks = {}
for name, spec in bindings.items():
    old = (ROOT / 'sources' / spec['original']).read_bytes()
    new = (ROOT / 'sources' / name).read_bytes()
    assert sha(old) == spec['sha256'] == PINNED_ORIGINALS[name], name
    expected = old.decode()
    for before, after in spec['replacements']:
        assert expected.count(before) == 1, (name, before)
        expected = expected.replace(before, after)
    assert new == expected.encode(), name
    ast.parse(old)
    ast.parse(new)
    assert functions(old.decode()) == functions(new.decode()), name
    checks[name] = dict(exact_binding_delta=True, all_function_source_unchanged=True,
                       replacements=len(spec['replacements']), sha256=sha(new))
helper = (ROOT / 'sources/settings-close-root-v4-903.py').read_text()
old_helper = (ROOT / 'originals/settings-close-root-v4.py').read_text()
old_tree, new_tree = ast.parse(old_helper), ast.parse(helper)
for tree in (old_tree, new_tree):
    for node in tree.body:
        if isinstance(node, ast.Assign) and isinstance(node.targets[0], ast.Name):
            if node.targets[0].id in {'APP', 'OBSERVER', 'DRIVER'}:
                node.value = ast.Constant(value='<permitted-pin>')
assert ast.dump(old_tree) == ast.dump(new_tree)
driver = (ROOT / 'sources/run-active-lifecycle-86fb2372.py').read_bytes()
assert sha(driver) == DRIVER
ast.parse(driver)
profile = (ROOT / 'active-lifecycle-profile.json').read_bytes()
assert sha(profile) == PROFILE
print(json.dumps(dict(status='SOURCE_BINDING_CONTROLS_PASSED', checks=checks,
    helper_module_only_three_pin_changes=True, driver_copy_sha256=sha(driver),
    profile_copy_sha256=sha(profile), imported_or_executed_device_sources=False,
    device_actions=False, runtime_or_manual_fit_acceptance=False), indent=2))
