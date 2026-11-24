# Retained 107 Home: caller origins at 19:37:39

The new root-derived [origin selection](launch-origins-v1.json), timestamp
**2026-11-24 19:37:39.826967 UTC**, establishes caller origins for the four
PhoneActivity records in QA task **8822**. It supplements the earlier
[Home fit and ownership packet](../final-107-home-fit/README.md).

| Activity record | `launchedFromUid` / package | Selected launch fields |
| --- | --- | --- |
| **99089524**, **162339818**, **246655731** | **10158 / `com.miui.home`** | `android.intent.action.MAIN`, `flg=0x10600000` |
| Original **155216186** | **0 / `com.android.shell`** | `flg=0x18000000`; no action token supplied |

Each supplied selection also contains a later **`flg=0x4`** token. The reduced
record retains token order without combining flags or guessing their containing
object. No full intent extras were collected or exported.

The three added Activities are launcher-started; the initiating human or
automation mechanism and reason remain unknown. This does not establish root
UI input, Settings/IME coverage or control over the later transitions. Preserve
the task containing these launcher-started Activities; no cleanup is recorded.
Root's initial Home visual fit remains bounded to the earlier selected window.

[Verification](verification.json) passes **5/5** checks on this one new source
record; [manifest](manifest.json) binds its original hash and reduced output.
The archivist performed no phone operation, image export, build or old-archive
hash sweep. Qualification of the replacement app freeze remains open.
