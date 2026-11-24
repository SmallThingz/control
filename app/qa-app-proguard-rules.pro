# uiQa only: AndroidX Test excludes this shared app dependency from its APK.
# The ad9 smoke test crashed in AndroidJUnitRunner.onCreate because app R8 had
# removed Trace's class while the test DEX still called these three methods.
# Preserve exactly that external ABI; R8 retains/rewrites its reachable helpers.
# Do not attach this file to release or the default app configuration.
-keep class androidx.tracing.Trace {
    public static void beginSection(java.lang.String);
    public static void endSection();
    public static void forceEnableAppTracing();
}
