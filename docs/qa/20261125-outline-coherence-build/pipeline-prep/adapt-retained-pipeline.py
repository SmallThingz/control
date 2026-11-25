"""Text-only adaptation of retained producer scripts. Does not import or run them."""
from pathlib import Path
import ast, difflib, hashlib, json, re

D = Path(__file__).resolve().parent
S = Path('/dev/shm/control-srgb-channel-build-pascal-v1/.tmp/prep')
APP = 'c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f'
PARENT = '7530138778fd37429fe5d9f00834b32426edfd2e'
LIB = '40b5aaf710af213eee30a5b2da619ee18d1e5da7'
OLD_LIB = '7e4b0c382d255d4251e60c81306c35a2eeb1977d'
PIN = 'f212c9de5d90d76d31211f801a3ff242070d7d1c4b69781831b030f86ae38d2f'
mapping = {
 PARENT: APP,
 'b4d1fae436b01b18ee74a29929b34837977dbbaa': PARENT,
 OLD_LIB: LIB,
 'd3aced695a49d193f32edfb9abb21236c5147bfc': OLD_LIB,
 '281febb0e01dfa6375321855b6612fde5294a204797cec1f6ce6b546d936b10c': PIN,
 'srgb-channel-qa-rd': 'outline-coherence-qa-rd',
 'hidden-controller-qa-rd': 'srgb-channel-qa-rd',
 'qa-build-srgb-channel-20261125': 'qa-build-outline-coherence-20261125',
 'qa-build-hidden-controller-20261125': 'qa-build-srgb-channel-20261125',
 'release-build-srgb-channel-20261125': 'release-build-outline-coherence-20261125',
 'release-build-hidden-controller-20261125': 'release-build-srgb-channel-20261125',
 'srgb-channel-build-prep-20261125': 'outline-coherence-build-prep-20261125',
 'control-srgb-channel-signing-pascal-v1': 'control-outline-coherence-signing-20261125',
}
rx = re.compile('|'.join(re.escape(k) for k in sorted(mapping, key=len, reverse=True)))
def once(s, old, new):
 assert s.count(old) == 1, (old[:100], s.count(old))
 return s.replace(old, new)
def sha(b): return hashlib.sha256(b).hexdigest()
rows = {}
names = ['run-build.py','capture-build.py','pack-transfer.py','run-release.py','sign-release.py','finalize-handoff-v2.py']
for name in names + ['sign_qa.py']:
 src = S/name if name != 'sign_qa.py' else Path('/dev/shm/control-srgb-channel-signing-pascal-v1/.tmp/sign_qa.py')
 original = src.read_text()
 s = rx.sub(lambda m: mapping[m.group()], original)
 if name == 'run-build.py':
  s = once(s, "len(pin['files'])==928", "len(pin['files'])==929")
  s = once(s, "len(oldpin['files'])==926", "len(oldpin['files'])==928")
  s = once(s, "'all928_source_hashes_verified':True", "'all929_source_hashes_verified':True")
  start = s.index(" host=LC/'docs/qa/srgb-channel-table-experiment-20261125/tests/result.json'")
  end = s.index(" oldprov=json.loads", start)
  s = s[:start] + """ host=LC/'docs/qa/outline-cache-coherence-20261125/host-01/result.json'
 assert sha(host)=='2b078f256e280c817e3ef1f02d7f44aa7d20781f01a55e569bcb9852c53addbf'
 hd=json.loads(host.read_text());assert hd['status']=='PASS' and hd['source_unchanged']
 assert hd['source']['sha256']==sha(LC/'src/main/kotlin/smallthingz/ui/components/NativeMaterialButtonView.kt')
 assert [(x['name'],x['compile_exit'],x['run_exit']) for x in hd['results']]==[('candidate',0,0),('parent',0,1),('clear_after_callback_mutant',0,1)]
 compiled=LC/'docs/qa/outline-cache-coherence-20261125/compile-01/result.json'
 assert sha(compiled)=='3af7c4d2a27c7d6489bf350322df4a9c1019dd5b68c220ad5cff041c67d0fb0f'
 save('retained-library-host-tests.json',{'original':rec(host),'result':hd,'selected_compile_receipt':rec(compiled),'rerun':False,'limits':'Retained corrected 15-case/70-assertion host evidence and historical API compile only. Original 32+6 evidence remains historical. No mounted fixture build or Android execution in this pipeline.'})
""" + s[end:]
  s = once(s, 'Historicalb4/103785 receipt', 'Historical753/d3e8 receipt')
 elif name == 'capture-build.py':
  s = once(s, "family_prefix='smallthingz/ui/controls/SelectionContrast'", "family_prefixes=['smallthingz/ui/components/NativeMaterialButtonView','smallthingz/ui/components/NativeMaterialButtonStyle']")
  s = once(s, "family_names={n for n in set(oldclasses)|set(newclasses) if n==family_prefix+'.class' or n.startswith(family_prefix+'$') or n==family_prefix+'Kt.class' or n.startswith(family_prefix+'Kt$')}", "family_names={n for n in set(oldclasses)|set(newclasses) if any(n==prefix+'.class' or n.startswith(prefix+'$') or n==prefix+'Kt.class' or n.startswith(prefix+'Kt$') for prefix in family_prefixes)}")
  s = once(s, "Path('/mnt/downloads/dev/ai/control/.worktree/segmented-spacing-qa-rd/.tmp/library-androidtest-segmented-spacing-20261125/library-test-apk-receipt.json')", "OLD/'.tmp/library-androidtest-srgb-channel-20261125/library-test-apk-receipt.json'")
  s = once(s, "'library_test_apks':libapks,'retained_library_test_reference':retained_library_test,", "'library_test_apks':libapks,'retained_library_test_reference':retained_library_test,'library_fixture_built_in_this_run':False,'retained_library_test_is_historical_only':True,")
 elif name == 'finalize-handoff-v2.py':
  s = once(s, "T=R/'.tmp/library-androidtest-srgb-channel-20261125'\n", '')
  s = once(s, "assert load(T/'audit-reconciled-terminal.json')['exit_code']==0\n", '')
  s = once(s, "len(pin['files'])==928", "len(pin['files'])==929")
  a = s.index("fixture=load(T/'library-test-apk-receipt.json')")
  b = s.index('old_payload=payload(', a)
  s = s[:a]+s[b:]
  a = s.index("'library_androidtest':{")
  b = s.index(",'release':{", a)
  s = s[:a]+"'library_androidtest':{'built_in_this_run':False,'android_execution':False,'status':'DEFERRED_SEPARATE_FLOATING_PROTOCOL','historical_753_fixture_is_not_new_candidate_validation':True}"+s[b:]
  s = once(s, "'library_files':928", "'library_files':929")
  s = once(s, "'parent_b4_and_old_canonical_inputs_preserved'", "'parent_753_and_old_canonical_inputs_preserved'")
  s = once(s, ",'fixture':handoff['library_androidtest']['apk']", '')
 ast.parse(s, filename=name)
 compile(s, name, 'exec')  # syntax only; never executes the compiled object
 with (D/name).open('x') as f: f.write(s)
 diff = ''.join(difflib.unified_diff(original.splitlines(True),s.splitlines(True),fromfile=str(src),tofile=name))
 with (D/(name+'.diff')).open('x') as f:f.write(diff)
 rows[name]={'original_path':str(src),'original_sha256':sha(original.encode()),'bytes':len(s.encode()),'sha256':sha(s.encode()),'diff_sha256':sha(diff.encode())}
freeze = Path('/dev/shm/control-outline-candidate-build-20261125/source-prep/source-freeze.json')
assert sha(freeze.read_bytes())=='0643ed06a9ffafcae9f45e5d8150a34a55f42aadc3001847818e85889e8c7841'
f=json.loads(freeze.read_text());assert (f['source_commit'],f['parent_commit'],f['library_commit'],f['source_pin_sha256'])==(APP,PARENT,LIB,PIN)
assert f['library_source_count']==929 and f['library_fixture_rebuild'] is False
with (D/'adaptation.json').open('x') as out:
 json.dump({'schema':1,'source_commit':APP,'parent_commit':PARENT,'library_commit':LIB,'R':f['R'],'E':f['E'],'source_freeze':{'path':str(freeze),'sha256':sha(freeze.read_bytes())},'scripts':rows,'syntax_checked':True,'producer_scripts_executed':False,'build_dispatched':False,'tests_rerun':False,'device_actions':False,'fixture_tasks_added':False},out,indent=2,sort_keys=True);out.write('\n')
print(json.dumps(rows,indent=2))
