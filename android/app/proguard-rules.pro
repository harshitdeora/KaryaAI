# Called from native code, by name.
-keep class ai.onnxruntime.** { *; }

# ML Kit finds its parts by name and makes them without arguments. Without these, reading any picture crashes the release version.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
-keep class com.google.mlkit.** { <init>(...); }
