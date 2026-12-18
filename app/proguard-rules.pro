# R8 rules for the app's own code. The libraries (kotlinx.serialization, Retrofit, OkHttp, Room, Hilt, WorkManager
# and hilt-work, Glance, CameraX, Coil, Tink, Play services) ship consumer rules that R8 merges automatically; only
# what those rules miss belongs here.

# Glance stores an ActionCallback by class name (actionRunCallback<T>()) and creates it later through its no-arg
# constructor by reflection. Glance's own rule keeps the class but not that constructor, so R8 full mode strips it
# and tapping a widget action (add water, dose taken, dose snooze) would crash.
-keepclassmembers class * implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}

# Firebase/ML Kit ComponentDiscovery instantiates ComponentRegistrar implementations (CommonComponentRegistrar,
# VisionCommonRegistrar, TextRegistrar) via no-arg reflection. Consumer rules keep the class name without `<init>()`,
# so R8 full mode strips the constructor and breaks offline ML Kit Pill OCR at runtime.
-keepclassmembers class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
}

# Keep Kotlinx Serialization models and their Companion.serializer(...) entry points under R8 full mode so
# request/response DTOs (including generic DataEnvelope<T> payloads like HealthIngestResultDto) are never stripped.
-keep,allowobfuscation @kotlinx.serialization.Serializable class vn.uit.healthos.** {
    static ** Companion;
}
-if @kotlinx.serialization.Serializable class vn.uit.healthos.**
-keepclassmembers class <1>$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
