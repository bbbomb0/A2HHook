# A2HHook Lite v2.0 Companion R8 / ProGuard Rules

# Preserve Activities, Aliases, and Quick Settings TileServices
-keep public class io.github.bbbomb0.a2hhook.MainActivity { *; }
-keep public class io.github.bbbomb0.a2hhook.A2HTileService { *; }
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

# Preserve Miuix NavKey contract for polymorphic NavBackStack state restoration while letting R8
# tree-shake all unused Miuix widgets and internals cleanly.
-keep interface top.yukonga.miuix.kmp.nav.core.NavKey
-keep class * implements top.yukonga.miuix.kmp.nav.core.NavKey { *; }
-dontwarn top.yukonga.miuix.**

# Strip verbose/debug Log calls in release while preserving Log.w/e diagnostics
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Keep Android 16/17 envelope vibration APIs referenced under API guards
-dontwarn android.os.VibrationEffect$BasicEnvelopeBuilder
-dontwarn android.os.vibrator.VibratorEnvelopeEffectInfo

# Kotlin coroutines & serialization standard safety rules
-dontwarn kotlinx.serialization.**
-dontwarn kotlinx.coroutines.**
-dontwarn org.intellij.lang.annotations.**
