# 保留 kotlinx.serialization 序列化模型与伴生对象
-keepattributes *Annotation*,InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keep,includedescriptorclasses class com.esp32android.toolkit.**$$serializer { *; }
-keepclassmembers class com.esp32android.toolkit.** {
    *** Companion;
}

# 保留 usb-serial-for-android 反射驱动类
-keep class com.hoho.android.usbserial.driver.** { *; }

# 保留 Ktor CIO 引擎所需网络与协程属性
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
