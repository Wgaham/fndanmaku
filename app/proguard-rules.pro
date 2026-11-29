# ============================================================
# 肥牛Player：R8 规则（2026-11-29 首次开启 isMinifyEnabled）
# ============================================================
# 说明：应用自身代码、Compose、Retrofit、OkHttp、Coil、DataStore、kotlinx.serialization
# 都自带 consumer 规则或能被静态分析覆盖，这里只补"没有自带规则、且被 native 侧按名调用"的部分。

# ---------- mpv（JNI，整包 keep） ----------
# mpv-android 的 AAR 里**没有** META-INF/proguard，而 libmpv.so 通过 GetStaticMethodID
# 按方法名回调 MPVLib 的静态方法 / 事件分发。这些方法在 Java 侧几乎没有调用点，
# R8 的静态可达性分析会把它们判成死代码删掉或改名，结果是
# create() 直接失败、或属性回调静默失效（播放器黑屏/事件不来）。
# 整个包只有 50 多个类，整包 keep 是最省心的做法。
-keep class is.xyz.mpv.** { *; }

# 兜底：任何类的 native 方法名都不能被混淆（JNI 按名字找符号）
-keepclasseswithmembernames class * {
    native <methods>;
}

# JNI / 序列化框架会读这些属性
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
