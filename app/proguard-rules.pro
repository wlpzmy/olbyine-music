-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface

-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn sun.misc.Unsafe
-dontwarn java.lang.reflect.AnnotatedType
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

-keepattributes SourceFile,LineNumberTable

-keep class com.netease.nimlib.** { *; }
-keep class com.netease.nim.** { *; }
-dontwarn com.netease.nimlib.**
-dontwarn com.netease.nim.**
-renamesourcefileattribute SourceFile

# LSPosed 模块入口和状态探针：类名写在 assets/xposed_init 里，方法会被 LSPosed 按名字钩住
-keep class com.olbyine.music.xposed.** { *; }
-dontwarn de.robv.android.xposed.**

# JNI 静态注册：native 符号按 Java_com_olbyine_... 查找，类和 native 方法名不能被 R8 混淆
-keep class com.olbyine.music.playback.FfmpegNative { *; }
-keep class com.olbyine.music.playback.usb.UsbAudioNative { *; }
-keep class com.olbyine.music.ui.lyricfx.FxVkNative { *; }
-keep class com.olbyine.music.ui.lyricfx.GxVkNative { *; }

# 4GB 构建机 R8 优化阶段内存不足（优化 pass 吃满堆且长时间不结束）；关闭优化，仅保留 R8 裁剪/资源压缩/混淆，功能与视觉效果不变
-dontoptimize
