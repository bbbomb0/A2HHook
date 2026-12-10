# A2HHook Full v3.0.0 Companion R8 / ProGuard Rules

# Aggressive zero-regression R8 class/member shrinking & repackaging
-allowaccessmodification
-repackageclasses a

# Preserve Activities, Aliases, and Quick Settings TileServices
-keep public class io.github.bbbomb0.a2hhook.MainActivity { *; }
-keep public class io.github.bbbomb0.a2hhook.A2HTileService { *; }
-keep public class io.github.bbbomb0.a2hhook.A2HBgTileService { *; }
-keep class * extends android.service.quicksettings.TileService { *; }
-keep class * extends androidx.activity.ComponentActivity { *; }

# Keep kotlinx.serialization serializers & @Serializable models (including NavKey routes)
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keep,includedescriptorclasses class io.github.bbbomb0.a2hhook.**$$serializer { *; }
-keepclassmembers class io.github.bbbomb0.a2hhook.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.bbbomb0.a2hhook.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class io.github.bbbomb0.a2hhook.** { *; }
-keep class io.github.bbbomb0.a2hhook.data.FlexibleErrorSerializer { *; }

# Preserve Miuix NavKey & Shader classes while allowing R8 tree-shaking of unused widgets
-keep interface top.yukonga.miuix.kmp.nav.core.NavKey
-keep class * implements top.yukonga.miuix.kmp.nav.core.NavKey { *; }
-keep class top.yukonga.miuix.kmp.shader.** { *; }
-dontwarn top.yukonga.miuix.**

# Strip verbose/debug/info Log calls in release while preserving Log.w/e diagnostics
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Strip Kotlin compiler null-check parameter name strings & assertions in release DEX
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
}

# Keep Android 16/17 envelope vibration APIs referenced under API guards
-dontwarn android.os.VibrationEffect$BasicEnvelopeBuilder
-dontwarn android.os.vibrator.VibratorEnvelopeEffectInfo

# Kotlin coroutines & serialization standard safety rules
-dontwarn kotlinx.serialization.**
-dontwarn kotlinx.coroutines.**
-dontwarn org.intellij.lang.annotations.**
