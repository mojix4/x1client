# WireGuard's Go backend calls back into these classes from native code.
-keep class com.wireguard.android.backend.** { *; }
-keep class com.wireguard.config.** { *; }
-keep class com.wireguard.crypto.** { *; }
-dontwarn com.google.errorprone.annotations.**

# Xray-core (libv2ray.aar): gomobile bindings are called from native code.
-keep class go.** { *; }
-keep class libv2ray.** { *; }
