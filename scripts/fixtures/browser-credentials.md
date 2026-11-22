# Browser credential QA

These checks use a dedicated HTTPS test hostname, the installed Control build, and a test password or passkey provider. Use an isolated test profile without access to personal vaults. The fixture has no account backend. It records only browser state and ceremony outcomes.

## Origin and prerequisites

1. Serve `browser-credentials.html` from an owned, disposable HTTPS hostname with a valid certificate. Set `data-test-rp` on its `html` element to that exact lowercase hostname. The fixture must be the top-level page. Keep the fixture route available when the query string changes.
2. Open the fixture using Control’s normal built-in browser. A separate QA WebView can establish component behavior, but the installed Control package and signing certificate are needed to establish provider behavior for Control.
3. Keep certificate validation and Android’s provider prompts intact. A public WPT blank can show the fixture’s credential-free event preview after injection. Fill **Synthetic text** to see an input and change event with zero submissions. **Submit preview** observes a submission without network navigation. Leave `data-test-rp` empty for that smoke check. WPT, an app-assets virtual host, a file URL, and an unconfigured provider cannot qualify live credential operations.
4. Record the Control build, Android and WebView versions, provider name/version, and whether the provider accepts this browser’s package and signing certificate for RP-origin calls. For Android 14 and newer, a provider can reject an unrecognized browser even with WebAuthn exposed and the Android origin permission declared. [Android credential provider requirements](https://developer.android.com/identity/sign-in/credential-provider#obtain-an-allowlist-of-privileged-apps) [Chromium Android WebAuthn routing](https://chromium.googlesource.com/chromium/src/+/HEAD/components/webauthn/android/)

## Password save and fill

1. Select the dedicated QA autofill provider in Android. On the fixture, focus the username and password and manually enter disposable values such as `control-demo-user` and `SyntheticOnly-47!`. Submit with the fixture button. Its native form submission removes both fields from the serialized request and sends only `qa_submission=1`.
2. Observe the Android provider’s save prompt and confirm it only for the synthetic entry. The fixture’s submission message proves navigation only. If the provider never prompts or rejects the WebView origin, record that outcome.
3. Reopen the initial fixture URL without its query string in a fresh tab. Focus a field, choose the synthetic entry in Android’s picker, and use **Check autofill state**. Record successful fill only when the picker selection populates both empty fields. The page reports browser autofill styling without reading values. A provider that populates by another mechanism may lack this styling, so retain the separate on-screen observation with the password still masked.
4. Remove only the synthetic entry from the QA provider after the test.

## Passkey create and verify

1. With the same test origin active, choose **Create a test passkey** and respond to Android’s consent or verification prompt as the operator. Record the provider result and the fixture status separately. A visible WebAuthn API or chooser alone establishes capability or dispatch, respectively.
2. Without reloading, choose **Verify a test passkey**. The page issues a fresh challenge, limits the request to the just-created credential, and verifies the challenge, origin, RP hash, user presence and verification flags, and ES256 assertion signature. The synthetic registration key and credential ID stay in page memory. It reports an outcome without serializing key material, signatures, or credential IDs.
3. Record cancellations, provider refusal, unsupported methods, and WebView errors as unqualified. An exception name alone cannot identify allowlist rejection. Use provider documentation or test-provider diagnostics to establish that explicitly. Remove the synthetic passkey from the QA provider after the test.

This fixture locally verifies an assertion for QA. It does not provide a production relying-party registration, persistence, or session implementation.
