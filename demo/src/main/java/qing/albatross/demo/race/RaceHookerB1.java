package qing.albatross.demo.race;

import qing.albatross.annotation.MethodHookBackup;

/**
 * RaceTarget1 的 @MethodHookBackup 型 hooker。这条注解走的是**
 * 备份调用（backupCall）路径**：装钩时框架要 Jit::GetCloneMethod 借一个 stub 槽、
 * 把 hooker 的方法拷进去、交给优化器编译，再把槽位字节还原（bug-art-install-write-gc-race-residual-20261015
 * 的 doubao 线索 A）。hooker 方法体里的自调用 = 原始目标方法体（backup）。
 */
public class RaceHookerB1 {

  @MethodHookBackup
  private int compute(int x) {
    return compute(x) + 1000;
  }

  @MethodHookBackup
  private String tag() {
    return tag() + "!";
  }
}
