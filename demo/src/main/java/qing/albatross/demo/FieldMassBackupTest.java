package qing.albatross.demo;

import qing.albatross.annotation.FieldRef;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * Regression for field-unbackup overflow: restoring more than 256 backup
 * field mirrors used to delete JNI global refs inside the suspend-all window.
 * Deleting a global ref takes a VM-internal JNI lock, so it must happen after
 * the world is resumed, otherwise suspend-all can deadlock against a thread
 * that was suspended while holding that lock.
 *
 * <p>This test puts 300 @FieldRef fields on one hooker class (all bound to the
 * same target field) so unhook deterministically walks the overflow path. The
 * deadlock itself needs a timing window that cannot be reproduced reliably;
 * the test locks functional correctness (all 300 records restored, rebind
 * works) and coverage of the overflow path. A background churn thread only
 * raises thread/GC activity to widen the collision window.
 */
public class FieldMassBackupTest {

  /** Target: a single instance field bound by 300 mirror fields at once.
   * Binding several backup fields to the same target is allowed. */
  static class T {
    public int i = 7;
  }

  @TargetClass(T.class)
  static class TH {
    @FieldRef("i")
    int f0, f1, f2, f3, f4, f5, f6, f7, f8, f9;
    @FieldRef("i")
    int f10, f11, f12, f13, f14, f15, f16, f17, f18, f19;
    @FieldRef("i")
    int f20, f21, f22, f23, f24, f25, f26, f27, f28, f29;
    @FieldRef("i")
    int f30, f31, f32, f33, f34, f35, f36, f37, f38, f39;
    @FieldRef("i")
    int f40, f41, f42, f43, f44, f45, f46, f47, f48, f49;
    @FieldRef("i")
    int f50, f51, f52, f53, f54, f55, f56, f57, f58, f59;
    @FieldRef("i")
    int f60, f61, f62, f63, f64, f65, f66, f67, f68, f69;
    @FieldRef("i")
    int f70, f71, f72, f73, f74, f75, f76, f77, f78, f79;
    @FieldRef("i")
    int f80, f81, f82, f83, f84, f85, f86, f87, f88, f89;
    @FieldRef("i")
    int f90, f91, f92, f93, f94, f95, f96, f97, f98, f99;
    @FieldRef("i")
    int f100, f101, f102, f103, f104, f105, f106, f107, f108, f109;
    @FieldRef("i")
    int f110, f111, f112, f113, f114, f115, f116, f117, f118, f119;
    @FieldRef("i")
    int f120, f121, f122, f123, f124, f125, f126, f127, f128, f129;
    @FieldRef("i")
    int f130, f131, f132, f133, f134, f135, f136, f137, f138, f139;
    @FieldRef("i")
    int f140, f141, f142, f143, f144, f145, f146, f147, f148, f149;
    @FieldRef("i")
    int f150, f151, f152, f153, f154, f155, f156, f157, f158, f159;
    @FieldRef("i")
    int f160, f161, f162, f163, f164, f165, f166, f167, f168, f169;
    @FieldRef("i")
    int f170, f171, f172, f173, f174, f175, f176, f177, f178, f179;
    @FieldRef("i")
    int f180, f181, f182, f183, f184, f185, f186, f187, f188, f189;
    @FieldRef("i")
    int f190, f191, f192, f193, f194, f195, f196, f197, f198, f199;
    @FieldRef("i")
    int f200, f201, f202, f203, f204, f205, f206, f207, f208, f209;
    @FieldRef("i")
    int f210, f211, f212, f213, f214, f215, f216, f217, f218, f219;
    @FieldRef("i")
    int f220, f221, f222, f223, f224, f225, f226, f227, f228, f229;
    @FieldRef("i")
    int f230, f231, f232, f233, f234, f235, f236, f237, f238, f239;
    @FieldRef("i")
    int f240, f241, f242, f243, f244, f245, f246, f247, f248, f249;
    @FieldRef("i")
    int f250, f251, f252, f253, f254, f255, f256, f257, f258, f259;
    @FieldRef("i")
    int f260, f261, f262, f263, f264, f265, f266, f267, f268, f269;
    @FieldRef("i")
    int f270, f271, f272, f273, f274, f275, f276, f277, f278, f279;
    @FieldRef("i")
    int f280, f281, f282, f283, f284, f285, f286, f287, f288, f289;
    @FieldRef("i")
    int f290, f291, f292, f293, f294, f295, f296, f297, f298, f299;
  }

  /** Background churn: spawn-free loop doing reflection field lookups + GC.
   * Widens the "suspend-all meets JNI lock holder" collision window; only a
   * real concurrency backdrop for the functional assertions, not a trigger. */
  static volatile boolean churn = false;

  static Thread startChurn() {
    churn = true;
    Thread t = new Thread(() -> {
      int n = 0;
      while (churn) {
        try {
          T.class.getDeclaredField("i");
          if ((++n & 0x3f) == 0)
            System.gc();
        } catch (Throwable ignore) {
        }
      }
    }, "fieldMass-churn");
    t.setDaemon(true);
    t.start();
    return t;
  }

  public static void test() {
    if (!Albatross.isFieldEnable()) {
      throw TestRunner.skip("field hook disabled (FLAG_FIELD_INVALID)");
    }
    Thread churnThread = startChurn();
    try {
      for (int round = 0; round < 3; round++) {
        int bound = Albatross.hookClass(TH.class);
        Albatross.log("FieldMassBackup round " + round + " bound=" + bound);
        assert bound >= 300;
        T t = new T();
        t.i = 42 + round;
        TH th = Albatross.convert(t, TH.class);
        assert th.f7 == 42 + round;
        assert th.f299 == 42 + round;
        /* unhook: 300 records > the 256-slot fixed table, so the overflow
         * branch is covered deterministically. */
        int restored = Albatross.unhookClass(TH.class);
        Albatross.log("FieldMassBackup round " + round + " restored=" + restored);
        assert restored == 300;
        /* After restore the fields must no longer count as backups —
         * only a clean rebind proves that. */
        int rebound = Albatross.hookClass(TH.class);
        assert rebound >= 300;
        th.f7 = 1 + round;
        assert t.i == 1 + round;
        int restored2 = Albatross.unhookClass(TH.class);
        assert restored2 == 300;
      }
      Albatross.log("FieldMassBackup end");
    } catch (Exception e) {
      throw new RuntimeException(e);
    } finally {
      churn = false;
      try {
        churnThread.join(3000);
      } catch (InterruptedException ignore) {
      }
    }
  }
}
