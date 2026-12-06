package qing.albatross.demo.hook;

import android.content.pm.PackageManager;
import android.os.IInterface;

import qing.albatross.annotation.ByName;
import qing.albatross.annotation.FieldRef;
import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossErr;
import qing.albatross.reflection.FieldDef;
import qing.albatross.reflection.VoidMethodDef;

@TargetClass(className = "android.app.ApplicationPackageManager")
public class ApplicationPackageManagerHookTest {
  public static FieldDef<IInterface> mPM;

  public static FieldDef<Object> mPermissionManager;


//  @MethodBackup
//  public static native void updatePermissionFlags(Object self, String permissionName, String packageName, int flagMask,
//                                                  int flagValues, boolean checkAdjustPolicyFlagPermission, int userId);


  @TargetClass
  public static class IPackageManager {
    //void grantRuntimePermission(String packageName, String permissionName, int userId);
    @ByName(onlyAnno = false)
    public static VoidMethodDef grantRuntimePermission;
    @ByName(onlyAnno = false)
    public static VoidMethodDef updatePermissionFlags;

  }

  @TargetClass
  public static class IPermissionManager {

//    @MethodBackup
//    private native void grantRuntimePermission(String packageName, String permissionName, int userId);

    @ByName(onlyAnno = false)
    public static VoidMethodDef grantRuntimePermission;

//    @MethodBackup
//    private native void updatePermissionFlags(String packageName, String permissionName, int flagMask,
//                                              int flagValues, boolean checkAdjustPolicyFlagPermission, int userId);

    @ByName(onlyAnno = false)
    public static VoidMethodDef updatePermissionFlags;

  }

  @TargetClass
  public static class PermissionManager {
    public static FieldDef<IPermissionManager> mPermissionManager;
  }


  static {
    try {
      Albatross.hookClass(ApplicationPackageManagerHookTest.class);
      if (ApplicationPackageManagerHookTest.mPermissionManager != null) {
        Albatross.hookClass(PermissionManager.class, ApplicationPackageManagerHookTest.mPermissionManager.getType());
      } else {
        Albatross.hookClass(IPackageManager.class, ApplicationPackageManagerHookTest.mPM.getType());
      }
    } catch (AlbatrossErr e) {
      throw new RuntimeException(e);
    }
  }

  public static void test() {
    assert ApplicationPackageManagerHookTest.mPM != null;
    if (ApplicationPackageManagerHookTest.mPermissionManager != null) {
      assert IPermissionManager.updatePermissionFlags != null;
      assert IPermissionManager.grantRuntimePermission != null;
      PackageManager packageManager = Albatross.currentApplication().getPackageManager();
      Object permission = ApplicationPackageManagerHookTest.mPermissionManager.get(packageManager);
      IPermissionManager mPermission = PermissionManager.mPermissionManager.get(permission);
//      assert mPermission != null;
    }
  }


}
