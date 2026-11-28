# Preserve line numbers and source names for readable crash traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# youtubedl-android & FFmpeg (Jackson reflection models + native bridges)
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-dontwarn com.yausername.youtubedl_android.**
-dontwarn com.yausername.ffmpeg.**

# Jackson Databind used internally by youtubedl-android
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**
-dontwarn org.apache.commons.**
-dontwarn java.beans.**

# Room & WorkManager reflection classes
-keep class com.example.data.local.** { *; }
-keep class com.example.domain.model.** { *; }
-keep class com.example.data.download.MediaDownloadWorker { *; }

# OkHttp & Conscrypt/BouncyCastle optional warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
