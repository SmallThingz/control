# Compile-time annotations referenced by AndroidX Test, never runtime application classes.
# Match AndroidX's own minified instrumentation rules for these two annotation types:
# https://android.googlesource.com/platform/frameworks/support/+/606f0df121f1e29279fc46cd0008030b8fd20357%5E1..606f0df121f1e29279fc46cd0008030b8fd20357/
# This file is attached only to uiQa's test APK; production shrinking is unchanged.
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.MustBeClosed

# Common observer APKs must not allocate generated helpers in the app's root
# obfuscation namespace: v2 had 31 synthetic-class collisions with another target
# despite linking against its build target. Namespace eligible test classes,
# including R8 lambda/API-outline helpers; kept runner/class names stay intact.
# Shared app ABI classes are library inputs, not repackaged test definitions.
# Both final APK pairs still require zero duplicate definitions and ABI checks.
-repackageclasses dev.aicore.app.phone.qa.obfuscated
