# Browser credential QA

Use the installed Control build and its configured Android provider. The currently authorized vault can hold one unmistakably named synthetic item for the password check. Identify the item by its run-specific title and username. Record outcomes and the masked browser fields without inspecting other vault entries, capturing provider search results, or unlocking a protected surface through automation.

## Password save and fill

1. Open [the synthetic login form](https://autofill.me/form/login-simple) in Control’s normal built-in browser. The site accepts sample data without an account and its form sends the supplied values to the test service. If using the owned fixture instead, follow the HTTPS setup below. It sends only a submission marker.
2. Pick one run identifier. Use the synthetic username `control-qa-<run>`, a disposable password generated only for this test, and the vault item name `Control Autofill QA <run>`. Enter the pair manually on the page and submit once.
3. Wait for Android or Bitwarden to offer saving. Choose the new-login action, identify the item by the synthetic username and fixture URI, give it the run-specific name, and save one entry. Bitwarden’s **Ask to add item** controls whether it offers to save new credentials. A redirect or an offered prompt alone records only submission or prompt dispatch. If no save prompt occurs, record it and give no credit for save. [Bitwarden autofill settings](https://bitwarden.com/help/app-settings/)
4. Open the initial URL again in a fresh tab and confirm both fields are empty. Focus a field and select only the uniquely identified synthetic suggestion through Android’s provider UI. For a fill pass, observe the exact synthetic username and a visibly populated, still-masked password after that selection. The owned fixture’s **Check autofill state** reports browser autofill styling without reading values. Save confirmation followed by a matching provider suggestion also establishes that the item was retained. Keep the filled form unsubmitted.
5. Search the provider UI by the exact run-specific name. Verify the synthetic username and fixture URI before deleting that one test entry. Record whether it was moved to Trash or permanently removed. If a protected action is refused or an entry cannot be identified, record that outcome and any remaining synthetic item. [Bitwarden item deletion](https://bitwarden.com/help/managing-items/#delete)

## Owned HTTPS fixture setup

1. Serve `browser-credentials.html` from an owned, disposable HTTPS hostname with a valid certificate. Set `data-test-rp` on its `html` element to that exact lowercase hostname. Open it as a top-level page and serve the same fixture when the query string changes.
2. Open the fixture in Control’s normal built-in browser. A separate QA WebView can establish component behavior. Use the actual Control package and signing certificate to establish its provider behavior.
3. A public WPT blank can show the fixture’s credential-free event preview after injection. Leave `data-test-rp` empty for that check. Fill **Synthetic text** to see an input and change event with zero submissions. **Submit preview** observes a submission without network navigation.
4. Record the Control build, Android and WebView versions, provider name/version, and observed provider outcome. Keep certificate validation and Android’s provider prompts intact.

## Passkey create and verify

1. Open the dedicated HTTPS fixture and choose **Create a test passkey**. The operator handles Android or the provider’s consent, unlock and verification prompts. Android’s origin permission and WebView support allow the request to reach a provider. The provider can separately require recognition of the exact Control package and signing certificate, or an explicit operator trust decision. Record capability, dispatch, and registration as distinct outcomes. [Android credential provider requirements](https://developer.android.com/identity/sign-in/credential-provider#obtain-an-allowlist-of-privileged-apps) [Bitwarden trust flow](https://github.com/bitwarden/android/blob/v2026.11.1-bwpm/app/src/main/kotlin/com/x8bit/bitwarden/ui/vault/feature/itemlisting/VaultItemListingViewModel.kt)
2. Without reloading, choose **Verify a test passkey**. The page issues a fresh challenge, limits the request to the just-created credential, and verifies the challenge, origin, RP hash, user presence and verification flags, and ES256 assertion signature. The synthetic registration key and credential ID stay in page memory.
3. Record cancellations, provider refusals, and WebView errors as observed. Exception names alone cannot establish provider trust failure. Remove only the synthetic passkey and any test-only provider trust entry created for this run through the admitted normal UI.

## Browser signing identity after an update

Browser-mode configuration and the Android origin permission do not establish
credential-provider trust. A normal update signed by the same current
certificate should not require new provider approval solely because the app
version changed. A legitimate signing-key rotation can preserve app data under
Android's signing lineage while a credential provider still requires fresh
approval of the current signer.

The known production rotation and verified public certificate fingerprints
are recorded in [signing continuity](../../docs/qa/20261127-signing-continuity/README.md).
The provider evaluates the actual installed package and current signer, not
merely the app name or an installed-data continuity receipt. Confirm the
provider, Android version and exact current production signing identity against
the authorized release receipt before changing trust. Diagnostic or UI-QA
packages are not the production browser identity.

For a provider-reported browser signature mismatch, do not change WebAuthn
origin/RP verification or use app-mode fallback. If using Bitwarden with a
confirmed stale Control trust entry, open its Settings → Autofill → Privileged
apps, remove only the stale Control browser approval, and make a new explicit
trust decision for the verified current identity on a fresh request. Do not
delete stored passkeys or reset the vault. Other providers can require their
own allowlist approval; do not assume that they offer the same trust controls.
See [Android privileged callers](https://developer.android.com/identity/sign-in/privileged-apps)
and [Bitwarden settings](https://bitwarden.com/help/app-settings/).

Control's Passwords and passkeys action opens Android credential-provider
settings only. It cannot inspect or override the provider's private trust
state or reliably intercept a provider's refusal from WebView.

The fixture locally verifies a synthetic assertion for QA. Production registration, persistence, and sessions require their own relying-party implementation.
