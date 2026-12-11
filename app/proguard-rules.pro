# Mica R8 规则
#
# 之前这里是 -keep class com.mica.browser.** { *; }，等于把整个 App 代码排除在
# 混淆与裁剪之外，R8 只对三方库生效。改为按“真正的动态入口”精确保留。

# ---- 1. 四大组件：只在 AndroidManifest 里按类名引用，必须保留类名 ----
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
# 自定义 View 若从 XML 加载需要构造签名；本项目界面为纯自绘，仅保留通用构造
-keepclasseswithmembers class * {
    public <init>(android.content.Context, android.util.AttributeSet);
}

# ---- 2. JS 桥接：方法名被 JS 字符串直接调用，混淆后就断了 ----
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
# 桥对象本身由 addJavascriptInterface 反射注入页面
-keep class com.mica.browser.plugin.PluginBridge { *; }

# ---- 3. WebView 回调接口：由框架反射回调 ----
-keepclassmembers class * implements android.webkit.WebViewClient { *; }
-keepclassmembers class * implements android.webkit.WebChromeClient { *; }
-keepclassmembers class * implements android.webkit.ValueCallback { *; }

# ---- 4. 保留行号与源文件名：崩溃日志要能定位到 DevSheet.java:470 ----
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---- 5. JNI registration: native FindClass/RegisterNatives use literal names ----
-keep class hev.htproxy.TProxyService { *; }

# ---- 6. 降噪 ----
-dontusemixedcaseclassnames
-dontnote android.net.http.**
-dontnote org.apache.http.**
