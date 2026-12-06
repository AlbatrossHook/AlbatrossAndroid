# 注解是 hooker/backup/字段镜像的运行时输入（@TargetClass/@MethodHook/@FieldRef/
# @ByName 等）：保留注解属性、注解类型本身，以及被注解的类/字段/方法。
# hooker 类的成员名就是目标方法/字段名，不能改名。
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep @interface qing.albatross.annotation.**
-keep @qing.albatross.annotation.** class * { *; }
-keepclassmembers class * {
    @qing.albatross.annotation.** <fields>;
    @qing.albatross.annotation.** <methods>;
}
