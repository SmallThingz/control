# Compile-time annotations referenced by AndroidX Test, never runtime application classes.
# Match AndroidX's own minified instrumentation rules for these two annotation types:
# https://android.googlesource.com/platform/frameworks/support/+/606f0df121f1e29279fc46cd0008030b8fd20357%5E1..606f0df121f1e29279fc46cd0008030b8fd20357/
# This file is attached only to uiQa's test APK; production shrinking is unchanged.
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.MustBeClosed
