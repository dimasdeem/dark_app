# Keep manifest-instantiated components.
-keep class com.darktunnel.hck.DarkTunnelApplication { *; }
-keep class com.darktunnel.hck.MainActivity { *; }
-keep class com.darktunnel.hck.vpn.TunnelVpnService { *; }
-keep class com.darktunnel.hck.vpn.VpnNotificationReceiver { *; }

-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.deemxray.hck.service.TProxyService { *; }

# org.json is used directly for config/profile/settings JSON.
-keep class org.json.** { *; }

-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature
-dontwarn org.jetbrains.annotations.**

-dontwarn kotlinx.**

-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
