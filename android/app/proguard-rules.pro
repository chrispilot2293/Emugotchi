# Keep pure-Kotlin emulation bridge classes and callbacks
-keep class com.brickemupy.android.emulation.EmulatorCallbacks { *; }
-keep class com.brickemupy.android.emulation.EmulatorBridge { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
