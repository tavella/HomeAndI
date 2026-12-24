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
