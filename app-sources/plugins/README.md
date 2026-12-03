# Native plugin library for Control

The sources, resources and fixtures come from the Injector Git tree at `88665c918f226f6903522c291bbc60a1d68c56b1`, including its exact `PluginZipImport`, `PluginDetailModel` and `PluginZipImportTest` successor to `df127a563bdf70f5bc89f82b2551cfdf4e28a723`. That tree used shared UI at `8e7f23b041d178aba784029291996cf1a43ea614` and Control SDK at `b81d225587935988a47dfd75a3268fa93a6340d1`. In Control the library uses the existing `:native-ui` pin and the in-tree `:android-mcp-provider` project. It keeps the `app.smallthingz.injector` namespace for resources, `BuildConfig` and AIDL. The upstream-only host cases remain available at that immutable revision under `tests/plugin-host/src/app/smallthingz/injector/PluginHostHomeCompositionTest.kt` and `PluginHostZipReviewTest.kt`; Control's consumer fixtures are separate.

Two consumer adaptations preserve Control's shared UI pin: `ApplicationGridTile` binds sensor details to the existing native choice Views' long-click and accessibility actions; `SettingsSections` reorders retained rows with Android `bringToFront`, preserving their attachment and focus owners.

## Consumer wiring

Include `:injector-plugins` in settings, set its project directory to `app-sources/plugins`, and add `implementation(project(":injector-plugins"))` to `:app`.

Add `implementation(project(":android-mcp-provider"))` to `:app` for its MCP client imports. Make that SDK project the sole owner of `IAndroidMcpProvider.aidl` and `IAndroidMcpCallback.aidl`. Remove the two identical copies from `app/src/main/aidl/app/smallthingz/mcp/android/v1` to keep duplicate classes out of the APK.

Call `PluginHost.install` from the existing `ControlApplication` in the main process. Supply Control's current theme mode and a callback that reads the live Apps-enabled and user-unlocked authority. The callback also runs during the candidate activity's `onCreate`, before its window is visible; do not require that candidate to already have focus. Runtime action checks retain their separate window ownership checks. Launch `PluginHost.entryIntent` from a Control activity so the native entry stays on the same task. The module registers `PluginEntryActivity` as nonexported with standard launch mode. Hosted mode follows Control's theme and leaves process-wide theme, catalog, MCP registration and consent ownership with Control.

## Manifest merge

Keep a single `ControlApplication` declaration and a single explicit Shizuku registration in Control's app manifest. Its authority is `${applicationId}.shizuku`, with `exported="true"`, `multiprocess="false"` and `android.permission.INTERACT_ACROSS_USERS_FULL`. The Shizuku dependency contributes its permission and support metadata. The Dhizuku dependency contributes its API permission and visibility queries for the external Dhizuku server. The Control MCP SDK contributes its private consent activity. The standalone Injector MCP service and launcher intent filter belong to the standalone Injector app.

Merge the library's activity, service and receiver declarations once. Keep plugin session, job and recovery components credential-protected and preserve the binding permissions on the job services, disabled-by-default Quick Settings slots and device admin receiver. The manifest merger coalesces overlapping `uses-permission` entries by name. The library contributes `WRITE_SETTINGS`, `QUERY_ALL_PACKAGES` and `PACKAGE_USAGE_STATS`, plus its package queries and optional device admin feature.

## Personal Apps source

Each user's single personal repository provides their Apps content. `control-apps` is the default name. Use the user's configured provider and authentication, with shallow root and submodule checkouts. Preview publishes an immutable app-private generation of the selected tracked source folder for `NativePluginSource.inspect` and `writePackage`; it does not launch an import or install an app.

The earlier `df127a5` handoff was not review-only: it immediately installed an absent id, disabled. That contract is superseded by `88665c9`. In hosted mode, Control's separate **Import native app** action opens an uninstalled manifest with an explicit **Install** action. Reload, recreation and Back do not install it. Install reopens the URI and verifies the complete archive and reviewed manifest before publishing a disabled installation; a changed archive or an id installed since review fails rather than becoming a replacement. Existing ids retain explicit replacement review. Neither flow enables a plugin or grants execution approval. Standalone Injector behavior is unchanged.

Keep the private ZIP and source-generation lease through the child activity's actual completion, including recreation and deferred replacement. An explicitly started installation may finish after its screen closes. Control owns stream closure, durable private output and failure-output disposal. The source helper does not build missing payloads or transfer installation data, approvals or jobs.
