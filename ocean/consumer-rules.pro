# Java trace 的 OceanTracker/Sinker/EventType 由宿主/插件按名字使用，kDexPcMoved
# 等事件还由 native 回调到这些类；开启 R8 的消费方必须保留。
-keep class qing.albatross.tracker.** { *; }
