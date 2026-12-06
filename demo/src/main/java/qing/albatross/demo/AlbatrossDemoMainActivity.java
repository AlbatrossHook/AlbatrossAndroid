package qing.albatross.demo;

import static qing.albatross.demo.TestMain.testGc;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.List;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.common.AppMetaInfo;
import qing.albatross.core.Albatross;
import qing.albatross.core.InstructionListener;
import qing.albatross.core.InvocationContext;
import qing.albatross.demo.android.HandlerHook;
import qing.albatross.exception.AlbatrossErr;
import qing.albatross.exception.AlbatrossException;
import qing.albatross.server.UnixRpcServer;


public class AlbatrossDemoMainActivity extends Activity {


  private static final String TAG = "AlbatrossDemo";
  private static final String DEMO_PACKAGE = "qing.albatross.demo";
  private static final String ACTION_RUN_TEST = DEMO_PACKAGE + ".RUN_TEST";
  private static final String EXTRA_CLASS = "class";
  private static final String EXTRA_BACKGROUND = "background";

  /** 界面滚动日志保留的行数。 */
  private static final int UI_LOG_LINES = 12;


  private final ArrayDeque<String> uiLog = new ArrayDeque<>();

  private final BroadcastReceiver runTestReceiver = new BroadcastReceiver() {
    @Override
    public void onReceive(Context context, Intent intent) {
      if (ACTION_RUN_TEST.equals(intent.getAction())) {
        handleRunTest(intent);
      }
    }
  };

  private boolean runTestReceiverRegistered;
  @Override
  protected void onDestroy() {
    TestRunner.setProgressListener(null);
    if (runTestReceiverRegistered) {
      unregisterReceiver(runTestReceiver);
      runTestReceiverRegistered = false;
    }
    super.onDestroy();
  }

  private void handleRunTest(Intent intent) {
    String requestedClassName = intent.getStringExtra(EXTRA_CLASS);
    boolean background = intent.getBooleanExtra(EXTRA_BACKGROUND, false);
    /* 可选 stage extra：透传给探针类（MethodBindRaceTest 等），未带则保持默认（skip）。 */
    TestRunner.stageOverride = intent.getIntExtra("stage", -1);
    String displayName = requestedClassName == null ? "<missing>" : requestedClassName;
    reportTestStatus("RUN_TEST start: class=" + displayName + ", background=" + background, null);

    try {
      initAlbatross();
      List<String> classNames = TestSuiteRunner.expandTestClasses(requestedClassName, getClassLoader());
      StringBuilder joined = new StringBuilder();
      for (String className : classNames) {
        if (joined.length() > 0)
          joined.append(',');
        joined.append(className);
      }
      reportTestStatus("RUN_TEST list: " + joined, null);
      /* 执行与上报在 TestSuiteRunner 里，与原生宿主(原生宿主)同一份实现。 */
      Runnable invocation = () -> TestSuiteRunner.runAll(classNames, getClassLoader());
      if (background) {
        new Thread(invocation, "AlbatrossDemoTest").start();
      } else {
        invocation.run();
      }
    } catch (Throwable error) {
      reportTestFailure(displayName, error);
    }
  }

  private void reportTestFailure(String className, Throwable error) {
    reportTestStatus("RUN_TEST failed: " + className + ": " + error, error);
  }

  private void reportTestStatus(String status, Throwable error) {
    /* 走 TestRunner：协议行的 logcat tag 由它统一管理（APK 广播路径 =
     * AlbatrossDemo；in-process 宿主会切到 AlbatrossDemoJava）。UI 行由 onCreate
     * 里注册的 progressListener（appendUiLog）负责，这里不要再直接 append，
     * 否则会重复一行。 */
    if (error == null) {
      TestRunner.report(status);
    } else {
      TestRunner.reportError(status, error);
    }
  }



  static boolean isLoad = false;
  protected TextView textView;

  public static final int ALBATROSS_NATIVE_VERSION = 7;

  public void fixLayout() {
    setContentView(R.layout.activity_albatross_demo_main);
    textView = findViewById(R.id.sample_text);
    textView.setText(getPackageName());
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    fixLayout();
    /* 先装进度回调再注册广播：否则注册到回调之间的广播会丢 UI 行（reportTestStatus
     * 现在只经 TestRunner.publish 的 progressListener 落 UI）。 */
    TestRunner.setProgressListener(this::appendUiLog);
    registerRunTestReceiver();
  }

  private void registerRunTestReceiver() {
    IntentFilter filter = new IntentFilter(ACTION_RUN_TEST);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(runTestReceiver, filter, Context.RECEIVER_EXPORTED);
    } else {
      registerReceiver(runTestReceiver, filter);
    }
    runTestReceiverRegistered = true;
  }

  /**
   * 界面滚动日志: 顶部是当前进度快照, 下面按"最新在前"显示最近若干行。
   * 视图只有几行高, 倒序保证当前用例始终可见(TextView 不会自动滚到底)。
   */
  private void appendUiLog(String line) {
    Runnable update = () -> {
      if (textView == null) {
        return;
      }
      uiLog.addLast(line);
      while (uiLog.size() > UI_LOG_LINES) {
        uiLog.removeFirst();
      }
      StringBuilder text = new StringBuilder();
      String snapshot = TestRunner.snapshot();
      if (!snapshot.isEmpty()) {
        text.append(snapshot).append('\n');
      }
      java.util.Iterator<String> newestFirst = uiLog.descendingIterator();
      while (newestFirst.hasNext()) {
        text.append(newestFirst.next()).append('\n');
      }
      textView.setText(text);
    };
    if (Looper.myLooper() == Looper.getMainLooper()) {
      update.run();
    } else if (textView != null) {
      textView.post(update);
    }
  }


  private static native String registerAlbatrossLib(Class<?> albatross, int version);

  static int albatrossInitFlags = Albatross.FLAG_CALL_CHAIN;

  void initAlbatross() {
    if (isLoad)
      return;
    isLoad = true;
    try {
      System.loadLibrary("api");
      String res = registerAlbatrossLib(Albatross.class, ALBATROSS_NATIVE_VERSION);
      if (res != null) {
        new AlertDialog.Builder(this)
            .setTitle("加载异常")
            .setMessage(res)
            .setPositiveButton("退出", (dialog, which) -> {
              System.exit(0);
            })
            .show();
        return;
      }
      Albatross.init(albatrossInitFlags);
    } catch (Throwable e) {
      if (BuildConfig.DEBUG)
        Albatross.loadLibrary("albatross_base", albatrossInitFlags);
      else
        throw e;
    }
    boolean res = Albatross.initRpcClass(UnixRpcServer.class);
    assert res;
    String packageName = Albatross.currentPackageName();
    String processName = Albatross.currentProcessName();
    String profileFile = Albatross.getProfileFilePath();
    Albatross.log("[*] " + packageName + ":" + processName + ":" + profileFile);
    assert (Albatross.currentApplication() == getApplication());
    AppMetaInfo.fetchFromContext(this);
  }

  public void initByLoad(View view) {
    if (BuildConfig.DEBUG) {
      System.loadLibrary("albatross_base");
      isLoad = true;
    }
  }

  public void load(View view) {
    if (!isLoad) {
      initAlbatross();
      return;
    }
    if (!BuildConfig.DEBUG)
      return;
    if (!App.test()) {
      throw new RuntimeException("will be caught");
    }
  }


  public void crash(View view) {
    throw new RuntimeException("should call load twice,then exception will be caught");
  }

  public void gcTest(View view) {
    testGc();
  }


  public void compile(View view) throws NoSuchMethodException {
    initAlbatross();
    long isCompile = Albatross.entryPointFromQuickCompiledCode(
        AlbatrossDemoMainActivity.class.getDeclaredMethod(
            "crash", View.class));
    int v = Albatross.compileClass(AlbatrossDemoMainActivity.class, ExecutionOption.JIT_OPTIMIZED);
    textView.setText(
        "compile:" + v + " isCompile:" + isCompile + " field:" + !Albatross.containsFlags(
            Albatross.FLAG_FIELD_INVALID
        ));
  }

  public void debug(View view) {
    if (Debug.isDebuggerConnected()) {
      textView.setText("debugger:" + BuildConfig.DEBUG);
    } else {
      textView.setText("no debugger:" + BuildConfig.DEBUG);
    }
  }


  public void disableLog(View view) {
    initAlbatross();
    Albatross.disableLog();
    Albatross.log("silence log");
  }

  static int callerCount = 0;


  /**
   * .registers 7
   * <p>
   * .param p1, "view" # Landroid/view/View;
   * <p>
   * .line 180
   * 00003c44: 7100 b700 0000          0000: invoke-static       {}, Lqing/albatross/core/Albatross;->getCallerClass()Ljava/lang/Class; # method@00b7
   * 00003c4a: 0c00                    0003: move-result-object  v0
   * .line 181
   * .local v0, "caller":Ljava/lang/Class;, "Ljava/lang/Class<*>;"
   * 00003c4c: 5451 2d00               0004: iget-object         v1, p0, Lqing/albatross/demo/AlbatrossDemoMainActivity;->textView:Landroid/widget/TextView; # field@002d
   * 00003c50: 2202 3100               0006: new-instance        v2, Ljava/lang/StringBuilder; # type@0031
   * 00003c54: 7010 2600 0200          0008: invoke-direct       {v2}, Ljava/lang/StringBuilder;-><init>()V # method@0026
   * 00003c5a: 1a03 c301               000b: const-string        v3, "caller:" # string@01c3
   * 00003c5e: 6e20 2a00 3200          000d: invoke-virtual      {v2, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder; # method@002a
   * 00003c64: 0c02                    0010: move-result-object  v2
   * 00003c66: 6e10 1800 0000          0011: invoke-virtual      {v0}, Ljava/lang/Class;->getName()Ljava/lang/String; # method@0018
   * 00003c6c: 0c03                    0014: move-result-object  v3
   * 00003c6e: 6e20 2a00 3200          0015: invoke-virtual      {v2, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder; # method@002a
   * 00003c74: 0c02                    0018: move-result-object  v2
   * 00003c76: 1a03 1400               0019: const-string        v3, ":" # string@0014
   * 00003c7a: 6e20 2a00 3200          001b: invoke-virtual      {v2, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder; # method@002a
   * 00003c80: 0c02                    001e: move-result-object  v2
   * 00003c82: 6003 2900               001f: sget                v3, Lqing/albatross/demo/AlbatrossDemoMainActivity;->callerCount:I # field@0029
   * 00003c86: d804 0301               0021: add-int/lit8        v4, v3, 0x1
   * 00003c8a: 6704 2900               0023: sput                v4, Lqing/albatross/demo/AlbatrossDemoMainActivity;->callerCount:I # field@0029
   * 00003c8e: 6e20 2700 3200          0025: invoke-virtual      {v2, v3}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder; # method@0027
   * 00003c94: 0c02                    0028: move-result-object  v2
   * 00003c96: 6e10 2c00 0200          0029: invoke-virtual      {v2}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String; # method@002c
   * 00003c9c: 0c02                    002c: move-result-object  v2
   * 00003c9e: 6e20 0c00 2100          002d: invoke-virtual      {v1, v2}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V # method@000c
   * .line 182
   * .end local v0 # "caller":Ljava/lang/Class;
   * 00003ca4: 0e00                    0030: return-void
   */


  public void getCaller(View view) {
    Class<?> caller = Albatross.getCallerClass();
    textView.setText("caller:" + caller.getName() + ":" + callerCount++);
  }

  @SuppressLint("BlockedPrivateApi")
  public void exceptionCreate(View view) {
    initAlbatross();
    try {
      Method method = StringBuilder.class.getDeclaredMethod("append", String.class);
      textView.setText("append:" + Albatross.entryPointFromQuickCompiledCode(method));
      if (Albatross.hookClass(URLH.class) == Albatross.CLASS_ALREADY_HOOK) {
        new Thread(new Runnable() {
          @Override
          public void run() {
            HttpURLConnection connection = null;
            try {
              URL url = new URL("https://www.baidu.com");
              connection = (HttpURLConnection) url.openConnection();
              connection.setRequestMethod("GET");
              InputStream in = connection.getInputStream();
              BufferedReader bufr = new BufferedReader(new InputStreamReader(in));
              StringBuilder response = new StringBuilder();
              String line;
              while ((line = bufr.readLine()) != null) {
                response.append(line);
              }
              Albatross.log("connect:" + line);
            } catch (Exception e) {
              e.printStackTrace();
            } finally {
              if (connection != null) {
                connection.disconnect();
              }
            }
          }
        }).start();
      }
    } catch (AlbatrossErr | NoSuchMethodException e) {
      throw new RuntimeException(e);
    }
  }

  public void handlerHook(View view) throws AlbatrossErr {
    initAlbatross();
    if (Albatross.hookClass(HandlerHook.class) == Albatross.CLASS_ALREADY_HOOK) {
      RuntimeException testHook = new RuntimeException("testHook");
      textView.setText("testHook throw exception：" + testHook);
      throw testHook;
    } else {
      textView.setText("hook HandlerHook");
    }
  }

  public void CompileO(View view) {
    initAlbatross();
    Albatross.setExecConfiguration(ExecutionOption.JIT_OPTIMIZED, ExecutionOption.JIT_OPTIMIZED, ExecutionOption.RECOMPILE_OPTIMIZED);
  }


  public void infer(View view) throws AlbatrossErr {
    initAlbatross();
    ClassInfer.test(true);
  }

  public void field(View view) throws AlbatrossErr {
    initAlbatross();
    FieldTest.test(true);
  }

  public void testMain(View view) throws AlbatrossException {
    initAlbatross();
    Albatross.hookClass(TestMain.TestMainH.class);
    TestMain testMain = new TestMain(2, 2);
    //to short,arm may crash
    testMain.testCall(3);
    assert testMain.z == 5;
  }

  InstructionListener listener = null;

  public void instruction(View view) throws NoSuchMethodException {
    if (listener == null) {
      Method getCaller = AlbatrossDemoMainActivity.class.getDeclaredMethod("getCaller", View.class);
      listener = new InstructionListener() {
        @Override
        public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
          assert dexPc <= 100;
          assert dexPc >= 0;
          assert method == getCaller;
          assert self == AlbatrossDemoMainActivity.this;
          assert invocationContext.numberOfVRegs() == 7;
          Albatross.log("[" + dexPc + "] " + invocationContext.smaliString());
          Object receiver = invocationContext.getParamObject(0, AlbatrossDemoMainActivity.class);
          assert receiver == self;
          View v = invocationContext.getParamObject(1, View.class);
          if (dexPc == 4) {
//          00003c44: 7100 b700 0000          0000: invoke-static       {}, Lqing/albatross/core/Albatross;->getCallerClass()Ljava/lang/Class; # method@00b7
//          00003c4a: 0c00                    0003: move-result-object  v0
            invocationContext.setVRegObject(0, AlbatrossDemoMainActivity.class);
          }
        }
      };
      assert Albatross.hookInstruction(getCaller, 0, 100, listener);
    } else {
      listener.unHook();
      listener = null;
    }
  }


  InstructionListener onCreate = null;

  public void hookOnCreate(View view) throws NoSuchMethodException, AlbatrossErr {
    if (onCreate == null) {
      Method getCaller = Activity.class.getDeclaredMethod("onCreate", Bundle.class);
      onCreate = new InstructionListener() {
        @Override
        public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
          assert self.getClass().equals(SecondActivity.class);
          Albatross.log("[" + dexPc + "] " + invocationContext.smaliString());
        }
      };
      assert Albatross.hookInstruction(getCaller, 0, 200, onCreate);
      assert !Albatross.hookInstruction(getCaller, 0, 200, onCreate);
    } else {
      onCreate.unHook();
      onCreate = null;
    }
    startActivityForResult(new Intent(this, SecondActivity.class), 1);
  }


  public void onResume() {
    textView.setText(getApplicationInfo().packageName + ":" + System.currentTimeMillis() + ",testing by continuously clicking the \"load\" button,确保so库是最新的");
    super.onResume();
  }


  public void nativeTest(View view) {
    NativeBackupTest.test();
    NativeInstructionHookTest.test();
  }


}
