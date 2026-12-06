# Albatross core 的类名/成员会被 native 按字符串查找（JNI_OnLoad 的 FindClass、
# 动态 hook 的 MethodCallHook），也会被运行时动态加载的插件 dex
# 按名字引用（插件不在消费方 R8 的图里）。因此整包保留，不能只留 public 成员。
-keep class qing.albatross.core.** { *; }
-keep class qing.albatross.common.** { *; }
-keep class qing.albatross.nativehook.** { *; }
-keep class qing.albatross.reflection.** { *; }
-keep class qing.albatross.search.** { *; }
-keep class qing.albatross.classloader.** { *; }
-keep class qing.albatross.binder.** { *; }
-keep class qing.albatross.exception.** { *; }
