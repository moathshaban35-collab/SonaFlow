# Keep NewPipeExtractor, Rhino, Jsoup, Nanojson, Protobuf, OkHttp, and Media3 classes
-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class androidx.media3.** { *; }
-keep class okhttp3.** { *; }
-keep class com.sonaflow.player.data.db.** { *; }
-keep class com.sonaflow.player.data.model.** { *; }
-keep class com.sonaflow.player.download.DownloadWorker { *; }
-keep class com.sonaflow.player.download.DownloadActionReceiver { *; }
-keep class com.sonaflow.player.player.SonaFlowPlaybackService { *; }
-keep class com.sonaflow.player.webengine.** { *; }

# Keep generic signatures & annotations for Room / WorkManager / NewPipe
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*

# Suppress harmless missing optional dependency warnings from Rhino / Jsoup / OkHttp
-dontwarn org.mozilla.javascript.**
-dontwarn org.schabi.newpipe.**
-dontwarn org.jsoup.**
-dontwarn java.lang.management.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.checkerframework.**
-dontwarn okhttp3.**
-dontwarn okio.**
