#!/usr/bin/env python3
"""Source-only isolation/ordering checks. No source import, Android, shell bridge or secret access."""
from pathlib import Path
import subprocess, json, hashlib, sys
root=Path(__file__).resolve().parents[3]
base='00c58b9e7109961dbf64d86209b78643880f52d7'
prefix='app/src/androidTest/java/dev/aicore/app/phone/qa/'
def original(name): return subprocess.check_output(['git','show',f'{base}:{prefix}{name}'],cwd=root).decode()
def current(name): return (root/prefix/name).read_text()
checks=[]
def check(name,value):
    if not value: raise AssertionError(name)
    checks.append(name)
def replace_once(s,new,old):
    check('exact routing segment '+str(len(checks)),s.count(new)==1)
    return s.replace(new,old,1)
s=current('ControlPhysicalContract.java')
s=replace_once(s,'''    static boolean isCloudflareSelection(Bundle arguments) {
        return arguments != null && ControlCloudflareGuard.selection(arguments.getString("controlqa_mode"),
                arguments.getString("controlqa_contract"), arguments.getString("class"));
    }

''','')
s=replace_once(s,'        boolean cloudflare = isCloudflareSelection(arguments);\n','')
s=s.replace(' || cloudflare','')
check('contract all remaining bytes equal base',s==original('ControlPhysicalContract.java'))
s=current('ControlPhysicalRunner.java')
s=replace_once(s,'    private boolean cloudflareMode;\n    private volatile boolean cloudflareStopVerified, cloudflareCleanupUnresolved;\n','')
s=replace_once(s,'''            } else if (ControlPhysicalContract.isCloudflareSelection(selection)) {
                identity = ControlPhysicalContract.verify(this, selection);
                floating = FloatingReference.parseVerifiedCloudflare(arguments.getString(FLOATING), identity);
                cloudflareMode = true;
                browserPreview = new ControlBrowserPreviewGuard.Owner(floating.nonce);
''','')
# Above segment begins with closing brace of previous branch, so restore it before next else.
s=s.replace('            } else if (ControlPhysicalContract.isBrowserPreviewSelection(selection)) {','            } else if (ControlPhysicalContract.isBrowserPreviewSelection(selection)) {',1)
s=replace_once(s,'''    void requireCloudflareCase() { ControlPhysicalContract.require(cloudflareMode, "CF_EXACT_CASE"); }
    void cloudflareStopVerified(boolean verified) { requireCloudflareCase(); cloudflareStopVerified = verified; }
    void cloudflareFailure() { requireCloudflareCase(); rejectBrowser(new IllegalStateException("CF_CASE_FAILED")); }
    void cloudflareOwnerPresent(Activity activity) { requireCloudflareCase(); assertBrowserAwaitingReady(activity); }
    private String singleOwnerFailurePhase() { return cloudflareMode ? "physical_cloudflare_failed" : "physical_browser_preview_failed"; }


''','')
s=s.replace('singleOwnerFailurePhase()', '"physical_browser_preview_failed"')
s=replace_once(s,'''        if (cloudflareMode) {
            b.putBoolean("cloudflare_session_stopped", cloudflareStopVerified);
            b.putBoolean("cloudflare_cleanup_debt", cloudflareCleanupUnresolved);
        }
''','')
s=replace_once(s,'''        if (cloudflareMode && !cloudflareStopVerified) cloudflareCleanupUnresolved = true;
        ControlPhysicalContract.require(!cloudflareMode || cloudflareStopVerified, "CF_STOP_UNVERIFIED_NO_TASK_CLOSE");
''','')
s=replace_once(s,'''        static FloatingReference parseVerifiedCloudflare(String raw, Bundle verified) throws Exception {
            check(raw != null && raw.length() <= 4096, "CF_FLOATING_BOUND");
            JSONObject object = new JSONObject(raw);
            java.util.Map<String,Object> values = new java.util.HashMap<>();
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) { String key=keys.next(); values.put(key,object.get(key)); }
            return new FloatingReference(ControlCloudflareGuard.reference(verified.getString("qa_mode"),
                    verified.getString("qa_contract"), verified.getString("qa_selection"),
                    verified.getString(ControlPhysicalContract.GEOMETRY), values));
        }
''','')
check('runner all remaining bytes equal base',s==original('ControlPhysicalRunner.java'))
changed=subprocess.check_output(['git','diff','--name-only',base,'--','app/src/main','app/build.gradle.kts'],cwd=root).decode()
check('production and build config unchanged',changed=='')
for name in ['ControlBrowserPreviewGuard.java','ControlPhysicalUi.java','ControlPhysicalPerfTest.java','ControlPhysicalImeSmokeTest.java','ControlPhysicalBrowserPreviewTest.java','ControlThemeRecreationGuard.java']:
    check(name+' byte equal base',current(name)==original(name))
t=current('ControlPhysicalCloudflareTest.kt');io=current('ControlCloudflarePrivateIo.java');r=current('ControlPhysicalRunner.java')
check('stop before owner close before final case result', t.index('try { stopOwnedNormally()')<t.index('try { runner.finishOwnedActivities()')<t.index('val result = Bundle().apply'))
check('absent recheck before Apply',t.index('"CF_APPLY_ADMISSION_CHANGED"')<t.index('clickResource("rc_settings_apply"'))
check('no draft semantic before provider mutation',t.index('"CF_EXISTING_DRAFT"')<t.index('clickResource("rc_tunnel_cloudflare"'))
check('no task close without Stop proof',r.index('"CF_STOP_UNVERIFIED_NO_TASK_CLOSE"')<r.index('browserPreview.requestClose('))
check('Stop normal semantics once',t.count('clickResource("rc_home_stop", ControlCloudflareGuard.Mutation.STOP)')==1)
check('Start normal semantics once',t.count('clickResource("rc_home_start", ControlCloudflareGuard.Mutation.START)')==1)
check('no direct production mutations',all(x not in t for x in ['.startWithAuth(','.saveCloudflare(','.saveCloudflareOAuth(','.restoreForImport(','.stop(','.disable(','.write(','.remove(','.edit(','.requestPermissions(','.adoptShellPermissionIdentity(']))
check('no secret archive/hierarchy/screen path',all(x not in t+io for x in ['MessageDigest','takeScreenshot','dumpWindowHierarchy','Log.','println(', 'printStackTrace','getStackTrace']))
check('no copied time deadline',all(x not in t for x in ['timeout','deadline','15000','15_000']))
check('fixed descriptor transport only',io.count('executeShellCommandRwe(')==1 and '.executeShellCommand(' not in io)
check('private transfer drops exception cause', 'throw new IllegalStateException("CF_PRIVATE_IO_UNKNOWN_NO_REPLAY");' in io)
paths=[root/prefix/n for n in ['ControlPhysicalContract.java','ControlPhysicalRunner.java','ControlCloudflareGuard.java','ControlCloudflarePrivateIo.java','ControlPhysicalCloudflareTest.kt']]
print(json.dumps({'status':'PASS','scope':'source isolation and ordering only, not Android execution','checks':checks,'sources':[{'path':str(p.relative_to(root)),'bytes':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in paths]},indent=2))
