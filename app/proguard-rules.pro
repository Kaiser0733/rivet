# JNI entry points are linked by Java_com_kaiser_rivet_<class>_<method>.
-keepclasseswithmembernames,includedescriptorclasses class com.kaiser.rivet.local.LlamaBridge {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class com.kaiser.rivet.runtime.CommandNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class com.termux.terminal.JNI {
    native <methods>;
}

# LlamaBridge.nativeGenerate calls this method through JNI GetMethodID.
-keepclassmembers class com.kaiser.rivet.local.LlamaBridge$generate$callback$1 {
    public void onToken(java.lang.String);
}

# JGit's optional JMX monitoring and SLF4J binding lookup reference desktop-only
# classes absent on Android; JGit runs without them (SLF4J falls back to NOP).
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn org.slf4j.impl.StaticLoggerBinder

# AIDL interfaces cross the APK boundary by Binder descriptor and reply shape.
-keep interface com.kaiser.rivet.browser.ipc.IBrowserClientEvents { *; }
-keep class com.kaiser.rivet.browser.ipc.IBrowserClientEvents$Stub { *; }
-keep class com.kaiser.rivet.browser.ipc.IBrowserClientEvents$Stub$Proxy { *; }
-keep interface com.kaiser.rivet.browser.ipc.IRivetBrowser { *; }
-keep class com.kaiser.rivet.browser.ipc.IRivetBrowser$Stub { *; }
-keep class com.kaiser.rivet.browser.ipc.IRivetBrowser$Stub$Proxy { *; }

# kotlinx.serialization finds generated serializers through companion lookup.
# Models are referenced directly by code; only the lookup members need keeping.
-if @kotlinx.serialization.Serializable class com.kaiser.rivet.**
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class com.kaiser.rivet.** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class com.kaiser.rivet.** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

# Shizuku loads the UserService by class name in a shell-UID process, and its AIDL
# stub crosses that process boundary.
-keep class com.kaiser.rivet.shizuku.ShizukuShellService { *; }
-keep interface com.kaiser.rivet.shizuku.IShizukuShellService { *; }
-keep class com.kaiser.rivet.shizuku.IShizukuShellService$Stub { *; }
-keep class com.kaiser.rivet.shizuku.IShizukuShellService$Stub$Proxy { *; }
-keep interface com.kaiser.rivet.shizuku.IShizukuShellOutput { *; }
-keep class com.kaiser.rivet.shizuku.IShizukuShellOutput$Stub { *; }
-keep class com.kaiser.rivet.shizuku.IShizukuShellOutput$Stub$Proxy { *; }
-keep class com.kaiser.rivet.shizuku.ShizukuShellResult { *; }
