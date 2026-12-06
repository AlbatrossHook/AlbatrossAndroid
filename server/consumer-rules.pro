# RPC 服务端/客户端类型会跨 dex 传递，方法按名字注册/分发（UnixRpcMethodFactory
# 反射生成）；UnixRpcServer 还被 JNI_OnLoad 按类名 FindClass（FLAG_INIT_RPC）。
-keep class qing.albatross.server.** { *; }
