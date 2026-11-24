# Minified test runtime boundary: second diagnostic startup

Control source `5d43985bd52390855a76e5699df15371b5c8cf37`, library
`ad9bb92d7f57d9d3ceb8d018f4aef5db544169c6`. The signed app passes its current
product payload/package/profileable/16 KiB audit. App SHA-256
`966725fa42e5c12fe3ccd10270e2c822f9c069de4f274723224d2cfdc10a87b7`;
test SHA-256 `2963c21a0df911362ce9f5b83d42189ee8b685f3236734455660733dce97556d`.

The three `androidx.tracing.Trace` methods now exist as coded static definitions
in the app DEX. The verified-identity receipt is emitted before AndroidX startup.
The smoke then fails in `AndroidJUnitRunner.registerTestStorage` with
`NoClassDefFoundError: kotlin.jvm.internal.Lambda`. No display was allocated
(`owned_display=-1`) and no test or Activity ran. This is a failed instrumentation
startup, not a successful normal-app launch. The command's exit zero does not
override the explicit crashed-test result.

Before/after primary-state metadata digests match. No normal batch followed.
The separately installed QA app/test retain their own data/UIDs; production CM
was untouched. Exact compressed receipts and hashes are in [manifest.json](manifest.json).
The next repair must account for the test APK's complete shared runtime linkage,
rather than assuming retention of one tracing class solves the boundary.
