# LiteRT's Kotlin API is called from native code by name, and its AAR ships no rules for it.
-keep class com.google.ai.edge.litert.** { *; }
# Only LiteRT's AiPackModelProvider uses these, for Play model delivery. The model here is bundled and that class is never called.
-dontwarn com.google.android.play.core.aipacks.**
-dontwarn com.google.android.gms.tasks.**
