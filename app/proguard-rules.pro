# ==============================================================================
# NanoVoice R8 / ProGuard Keep Rules
# ==============================================================================

# Preserve generic type signatures & annotations (Gson TypeToken, Kotlin metadata)
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses

# ------------------------------------------------------------------------------
# ONNX Runtime Android (JNI native methods, OrtEnvironment, OrtSession, OnnxTensor)
# ------------------------------------------------------------------------------
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# ------------------------------------------------------------------------------
# Gson & JSON-serialized data models / enums
# ------------------------------------------------------------------------------
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Data classes serialized by Gson (by field name) or shared across persistence/update boundaries
-keep class com.nanovoice.app.keyboard.clipboard.ClipboardEntry { *; }
-keep enum com.nanovoice.app.keyboard.clipboard.ClipboardItemType { *; }
-keep class com.nanovoice.app.data.** { *; }
-keep class com.nanovoice.app.training.** { *; }
-keep class com.nanovoice.app.update.ReleaseInfo { *; }
-keep class com.nanovoice.app.update.UpdateState** { *; }

# ------------------------------------------------------------------------------
# AndroidX Autofill Inline Suggestions (IPC Bundle / Slice styles)
# ------------------------------------------------------------------------------
-keep class androidx.autofill.inline.** { *; }
-dontwarn androidx.autofill.inline.**

# ------------------------------------------------------------------------------
# NanoVoice Android Entry Points (Application, Activity, Services)
# ------------------------------------------------------------------------------
-keep class com.nanovoice.app.NanoVoiceApp { *; }
-keep class com.nanovoice.app.MainActivity { *; }
-keep class com.nanovoice.app.ime.NanoVoiceImeService { *; }
-keep class com.nanovoice.app.recognition.NanoVoiceRecognitionService { *; }
-keep class com.nanovoice.app.download.ModelDownloadService { *; }
-keep class com.nanovoice.app.keyboard.clipboard.OtpNotificationListenerService { *; }
-keep class com.nanovoice.app.ime.tiles.SwitchKeyboardTileService { *; }
-keep class com.nanovoice.app.ime.tiles.BankingModeTileService { *; }
-keep class com.nanovoice.app.ime.tiles.KeyboardPickerActivity { *; }

# ------------------------------------------------------------------------------
# Optional platform/TLS classes referenced defensively by OkHttp / dependencies
# ------------------------------------------------------------------------------
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
