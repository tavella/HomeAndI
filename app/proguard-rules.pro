# ============================================================
# HomeAndI R8 / ProGuard rules
#
# Retrofit, OkHttp, Room and WorkManager ship their own consumer
# rules; the rules below cover what those libraries do NOT ship:
# Gson's reflective (de)serialization and generic type resolution.
# ============================================================

# --- Stack trace readability ---
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# --- R8 full mode: Retrofit generic-signature preservation ---
# In full mode the Signature attribute is only retained for explicitly kept
# items, and generic signatures are stripped where types are not kept.
# Retrofit resolves `suspend fun(): Response<T>` reflectively through the
# Continuation type argument, so without these the minified release build
# fails at runtime with:
#   ClassCastException: Class cannot be cast to ParameterizedType
#   IllegalArgumentException: Response must include generic type
# (Mirrors the rules Retrofit >= 2.10.0 bundles; kept here as defense in
# depth. Found via on-device smoke test of the minified release build.)
-keep,allowoptimization,allowshrinking,allowobfuscation class kotlin.coroutines.Continuation

# Keep generic signatures of return types of Retrofit-annotated methods.
-if interface * { @retrofit2.http.* public *** *(...); }
-keep,allowoptimization,allowshrinking,allowobfuscation class <3>

-keep,allowoptimization,allowshrinking,allowobfuscation class retrofit2.Response

# getModelsStatus() returns Response<JsonElement>; Gson < 2.11 bundles no
# keep rules, so retain the gson types that appear in service signatures.
-keep,allowobfuscation,allowshrinking class com.google.gson.JsonElement

# --- Gson ---
# Generic signatures are required for TypeToken<List<ChatToolCall>>-style
# parsing in ChatRepository; annotations carry @SerializedName mappings.
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes InnerClasses
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# All OpenAI-compatible API payload models (ApiModels.kt) are serialized
# and deserialized reflectively by Gson, including nested polymorphic
# content (String | List<ContentPart>) and tool-call structures.
-keep class es.zombielawng.nom.homeandi.data.remote.** { *; }

-dontwarn com.google.gson.**

# --- PdfBox-Android (Phase 3.3) ---
# Text extraction only; font rendering paths are never reached on Android.
# (The artifact repackages upstream packages under com.tom_roush.*; the AAR
# ships consumer rules keeping SecurityHandler subclasses and the
# documentinterchange package, which R8 applies automatically.)
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn org.bouncycastle.**
# JPXFilter optionally references the Gemalto JPEG2000 decoder, which we
# never bundle (PDFs with JPX images fall back gracefully).
-dontwarn com.gemalto.jp2.**
