# Release 默认不混淆。若以后打开 minify，这些入口必须留下。
-keep class app.sleepypulse.hook.ModuleMain { *; }
-keep class * implements de.robv.android.xposed.IXposedHookLoadPackage { *; }
-keep class app.sleepypulse.MainActivity { *; }
-keep class app.sleepypulse.ConfigProvider { *; }
-keep class app.sleepypulse.hook.ModuleMain { *; }
-dontwarn de.robv.android.xposed.**
-keepattributes SourceFile,LineNumberTable
