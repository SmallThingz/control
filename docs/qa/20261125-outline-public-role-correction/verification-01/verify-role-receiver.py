from pathlib import Path
import hashlib, json, os, subprocess
os.umask(0o077)
b=Path('/dev/shm/codex-outline-role-receiver-20261125'); w=b/'worktree'; out=b/'verification-01'; out.joinpath('kotlin').mkdir(); out.joinpath('scratch').mkdir()
prior=Path('/dev/shm/codex-outline-floating-20261125/compile-06/result.json'); j=json.loads(prior.read_text())
def sha(p):return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def desc(p):p=Path(p);return {'path':str(p),'bytes':p.stat().st_size,'sha256':sha(p)}
test='src/androidTest/java/smallthingz/ui/components/NativeButtonOutlineLayoutIntegrationTest.kt'
old=subprocess.check_output(['git','show','e8d8f6540b4ec9c2f127abcef30ee18a25115161:'+test],cwd=w)
new=(w/test).read_bytes()
a=b'f.button.getChildAt(1).createAccessibilityNodeInfo()'; z=b'f.button.createAccessibilityNodeInfo()'
assert old.count(a)==1 and old.replace(a,z)==new
assert subprocess.check_output(['git','diff','--name-only'],cwd=w,text=True).splitlines()==[test]
for group in ['dependencies','compiler_inputs']:
 for p,h in j[group].items():assert sha(p)==h,p
for p in j['classfiles']:assert desc(p['path'])==p,p['path']
argv=j['results'][1]['argv'][:-3]
argv[argv.index('-d')+1]=str(out/'kotlin')
argv[argv.index('-classpath')+1]='/dev/shm/codex-outline-floating-20261125/compile-06/kotlin:'+argv[argv.index('-classpath')+1]
argv=[('-Djava.io.tmpdir='+str(out/'scratch')) if x.startswith('-Djava.io.tmpdir=') else x for x in argv]
argv.append(str(w/test))
r={'prior_compile':desc(prior),'test':desc(w/test),'script':desc(__file__),'single_receiver_replacement_only':True,'production_changed_paths':subprocess.check_output(['git','diff','e8d8f6540b4ec9c2f127abcef30ee18a25115161','--name-only','--','src/main'],cwd=w,text=True).splitlines(),'compile_inputs':'Verified retained compile06 dependencies/compiler hashes and every retained classfile; reuse unchanged runner/production/Activity classes','argv':argv,'android_execution':False,'control_suites_rerun':False,'apk_build':False,'operations':[]}
def save(): (out/'result.json').write_text(json.dumps(r,indent=2)+'\n')
def run(label,cmd):
 save()
 with (out/(label+'.stdout')).open('xb') as stdout,(out/(label+'.stderr')).open('xb') as stderr:
  done=subprocess.run(cmd,stdout=stdout,stderr=stderr)
 r['operations'].append({'label':label,'argv':cmd,'exit_code':done.returncode,'stdout':desc(out/(label+'.stdout')),'stderr':desc(out/(label+'.stderr'))});save();assert done.returncode==0,label
run('compile-test-only',argv)
javap=str(Path(argv[0]).with_name('javap'))
run('javap-test',[javap,'-classpath',str(out/'kotlin'),'-p','-c','smallthingz.ui.components.NativeButtonOutlineLayoutIntegrationTest'])
disassembly=(out/'javap-test.stdout').read_text()
assert disassembly.count('NativeMaterialButtonView.createAccessibilityNodeInfo:')==1
assert 'android/view/View.createAccessibilityNodeInfo:' not in disassembly
r.update(status='PASS',source_unchanged=desc(w/test)==r['test'],public_button_receiver_invocations=1,internal_view_node_invocations=0,classfiles=[desc(p) for p in sorted((out/'kotlin').rglob('*.class'))],limits='Selected corrected test source compiled against retained exact compile06 classes and historical e17 dependencies. Bytecode confirms public receiver; no Android node creation, mounted methods, runtime fit or test PASS claimed.')
assert r['source_unchanged'];save();print(json.dumps({'status':r['status'],'result':desc(out/'result.json'),'ops':[(p['label'],p['exit_code']) for p in r['operations']]}))
