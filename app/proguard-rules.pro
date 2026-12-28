-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
# apksig reads its certificate structures through annotations on fields.
-keep class com.android.apksig.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
