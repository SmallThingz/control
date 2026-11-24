import hashlib,json,re,sys
from pathlib import Path
root=Path(__file__).resolve().parent.parent
own=Path(__file__).resolve().parent
helper=(root/'ControlFloatingLaunch.java').read_text()
sha=hashlib.sha256(helper.encode()).hexdigest()
expected='c6ed2277e20aca6118a68e4be7b09e9f6b44311e10d456ad174fa4357d2ffb70'
primary=json.loads((own/'primary-source-extracts.json').read_text())
options=json.loads((own/'activity-options-alias-fetch.json').read_text())
def snippets(item):return '\n'.join(x['text'] for x in item['snippets'])
def text(name):return snippets(primary[name])
refs={p.name:p.read_text() for p in (root/'references').glob('*') if p.suffix in ('.java','.xml')}
results=[]
def check(name,condition):
 results.append({'name':name,'pass':bool(condition)})
 if not condition:raise AssertionError(name)
check('exact_reviewed_helper_hash',sha==expected and len(helper.encode())==2920)
fetch=json.loads((root/'references/fetch.json').read_text())
check('five_existing_primary_reference_hashes_match',all(hashlib.sha256((root/'references'/n).read_bytes()).hexdigest()==v['sha256'] for n,v in fetch.items()))
params=re.search(r'int startActivityAsUserWithFeature\((.*?)\);',text('IActivityManager.aidl'),re.S).group(1)
aidl_types=[re.sub(r'^in\s+','',p.strip()).split()[0] for p in params.split(',')]
expected_types=['IApplicationThread','String','String','Intent','String','IBinder','String','int','int','ProfilerInfo','Bundle','int']
reflection=re.search(r'Method start = api.getMethod\("startActivityAsUserWithFeature",(.*?)\);',helper,re.S).group(1)
reflected=re.findall(r'Class.forName\("([\w.]+)"\)|([\w.]+)\.class',reflection)
reflection_types=[(x or y).split('.')[-1] for x,y in reflected]
check('reflection_12_parameter_types_match_android16_aidl',aidl_types==expected_types==reflection_types)
check('public_hidden_noarg_getService_exists','public static IActivityManager getService()' in text('ActivityManager.java'))
check('public_hidden_noarg_collectExtraIntentKeys_exists','public void collectExtraIntentKeys()' in text('Intent.java'))
check('public_activity_options_three_signatures_exist',all(re.search(p,snippets(options)) for p in [r'public ActivityOptions setLaunchBounds\(@Nullable Rect ',r'public ActivityOptions setLaunchDisplayId\(int ',r'public void setLaunchWindowingMode\(@WindowConfiguration.WindowingMode int ']))
check('windowing_mode_5_is_freeform','WINDOWING_MODE_FREEFORM = 5;' in text('WindowConfiguration.java'))
check('ams_forwards_feature_call_to_atms','return mActivityTaskManager.startActivityAsUser(caller, callingPackage,' in text('ActivityManagerService.java'))
check('shell_has_real_package_uid_and_manifest_permissions',all(s in refs['Shell-AndroidManifest.xml'] for s in ['package="com.android.shell"','android:sharedUserId="android.uid.shell"','android.permission.INTERNAL_SYSTEM_WINDOW','android.permission.MANAGE_ACTIVITY_TASKS','android.permission.START_ACTIVITIES_FROM_BACKGROUND']))
check('atms_package_check_keeps_shell_uid_bound','if (callingUid != 0 && callingUid != SYSTEM_UID)' in refs['ActivityTaskManagerService.java'] and 'mPmInternal.isSameApp(packageName, callingUid, UserHandle.getUserId(callingUid))' in refs['ActivityTaskManagerService.java'])
check('framework_shell_uses_same_api_and_intent_collection',all(s in refs['ActivityManagerShellCommand.java'] for s in ['SHELL_PACKAGE_NAME = "com.android.shell"','intent.collectExtraIntentKeys();','mInternal.startActivityAsUserWithFeature(null, SHELL_PACKAGE_NAME, null,']))
check('bounds_support_and_display_permission_gates_remain',all(s in refs['ActivityTaskSupervisor.java'] for s in ['boolean canUseActivityOptionsLaunchBounds(ActivityOptions options)','|| mService.mSupportsFreeformWindowManagement;','mService.checkPermission(INTERNAL_SYSTEM_WINDOW, callingPid,']))
check('helper_pins_uid_nonce_rect_display_and_qa_component',all(s in helper for s in ['Process.myUid() != 2000','args[1].matches("[0-9a-f]{32}")','bounds.left != 40 || bounds.top != 300 || bounds.right != 1040 || bounds.bottom != 1900','setLaunchDisplayId(0).setLaunchBounds(bounds)','mode.invoke(options, 5)','"app.smallthingz.control.uiqa.cloud"','"dev.aicore.app.phone.PhoneActivity"']))
launch_part=helper.split('if (args[0].equals("launch")) {',1)[1].split('} else receipt.put("launched", false);',1)[0]
check('single_start_invocation_is_only_in_launch_branch',helper.count('start.invoke(')==1 and 'start.invoke(' in launch_part and 'collect.invoke(intent);' in launch_part and helper.count('start.invoke(service, null, "com.android.shell", null, intent,')==1)
check('probe_has_no_launch_and_no_retry_or_input_api',all(s not in helper for s in ['Runtime.getRuntime','ProcessBuilder','setAccessible(','setHiddenApiExemptions','Thread.sleep','while (','for (','injectInputEvent','setDismissKeyguard']))
# These are deliberate source-mutation checks, not Android runtime simulations.
for name,mutant,validator in [
 ('negative_source_wrong_uid_rejected',helper.replace('Process.myUid() != 2000','Process.myUid() != 0'),lambda s:'Process.myUid() != 2000' in s),
 ('negative_source_wrong_reflection_type_rejected',reflection.replace('ProfilerInfo','ProfilerInfoWrong'),lambda s:('Class.forName("android.app.ProfilerInfo")' in s)),
 ('negative_source_second_start_detected',helper+'\nstart.invoke(service);',lambda s:s.count('start.invoke(')==1),
 ('negative_source_wrong_bounds_detected',helper.replace('bounds.right != 1040','bounds.right != 1041'),lambda s:'bounds.right != 1040' in s),
]:check(name,not validator(mutant))
report={'scope':'Offline primary-source and literal helper-source checks only; no JVM mock, Android execution, device access, hidden-API policy or geometry acceptance','helper_sha256':sha,'checks':results,'passed':len(results),'failed':0,'primary_source_extracts_sha256':hashlib.sha256((own/'primary-source-extracts.json').read_bytes()).hexdigest(),'activity_options_extract_sha256':hashlib.sha256((own/'activity-options-alias-fetch.json').read_bytes()).hexdigest()}
with (own/'source-checks.json').open('x') as f:json.dump(report,f,indent=2);f.write('\n')
print(json.dumps({'passed':len(results),'failed':0,'helper_sha256':sha}))
