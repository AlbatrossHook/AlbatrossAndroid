/*
 * Copyright 2025 QingWan (qingwanmail@foxmail.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package qing.albatross.demo.activity;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;

import qing.albatross.core.Albatross;
import qing.albatross.demo.R;
import qing.albatross.demo.TestMain;
import qing.albatross.demo.server.DemoServer;
import qing.albatross.server.JsonFormatter;

public class RpcTestActivity extends Activity implements ExtraApi {
  TextView textView;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    setContentView(R.layout.activity_rpc);
    textView = findViewById(R.id.sample_text);
  }

  protected DemoServer demoServer;

  public void socketServer(View view) {
    if (demoServer == null) {
      demoServer = new DemoServer();
      new Thread() {
        @Override
        public void run() {
          demoServer.createServer("2468", false);
          demoServer.registerApi(RpcTestActivity.this, ExtraApi.class);
        }
      }.start();
    }
  }

  public void rawData(View view) {
    if (demoServer != null) {
      demoServer.rawData(new byte[]{'q', '1', '2', '3'});
    }
  }


  public void server(View view) {
    String socketPath = "albatross_demo" + Albatross.getRuntimeISA();
    if (demoServer == null) {
      demoServer = new DemoServer();
      assert demoServer.createServer(socketPath, true) != null;
      demoServer.registerApi(this, ExtraApi.class);
    }
    textView.setText("localabstract:" + socketPath);
  }

  public void broadcast(View view) {
    if (demoServer == null)
      server(view);
    String result = demoServer.broadcast("hello");
    int sendPrimary = demoServer.sendPrimary("primary", 3);
    Map<String, Object> map = new HashMap<>();
    map.put("key", 1);
    map.put("string", "s value");
    short sh = demoServer.jsonObject(JsonFormatter.fmt(map), JsonFormatter.fmt(new Object[]{"one", true, 3}));
    textView.setText("broadcast result:" + result + "\n sendPrimary:" + sendPrimary + "\njsonObject:" + sh);
  }

  public void broadcastThread(View view) {
    if (demoServer == null)
      server(view);

    new Thread() {
      @Override
      public void run() {
        for (int i = 0; i < 3; i++) {
          TestMain.testGc();
        }
      }
    }.start();
    String result = demoServer.broadcast("hello");
    int sendPrimary = demoServer.sendPrimary("primary", 3);
    Map<String, Object> map = new HashMap<>();
    map.put("key", 1);
    map.put("string", "s value");
    short sh = demoServer.jsonObject(JsonFormatter.fmt(map), JsonFormatter.fmt(new Object[]{"one", true, 3}));
    textView.setText("broadcast result:" + result + "\n sendPrimary:" + sendPrimary + "\njsonObject:" + sh);
  }

  public void broadcastLong(View view) {
    if (demoServer == null)
      server(view);
    byte result = demoServer.broadcastLongArgTest(1.3, "2hello", (byte) 3, 4, 5.2, (byte) 6, "7arg", 8, 9, (byte) 10, 11.2f);
    textView.setText("broadcast result:" + result);
  }

  public void broadcastStr(View view) {
    if (demoServer == null)
      server(view);
    byte result = demoServer.sendLongString("{\"permissions\":[\"android.permission.ACCESS_FINE_LOCATION\",\"android.permission.ACCESS_COARSE_LOCATION\",\"android.permission.ACCESS_LOCATION_EXTRA_COMMANDS\"],\"requestId\":-2352445327731730071,\"finish\":false,\"list\":[{\"affectedPermissions\":[\"android.permission.ACCESS_FINE_LOCATION\",\"android.permission.ACCESS_COARSE_LOCATION\"],\"name\":\"android.permission-group.LOCATION\",\"state\":0,\"desc\":\"access this device\\'s location\"}],\"pkg\":\"kaamel.kabox.android.uidemo64\",\"aid\":234938715}");
    textView.setText("sendLongString:" + result);
  }

  public void broadcastVoid(View view) {
    if (demoServer == null)
      server(view);
    demoServer.sendNoReturn(12345678902545L);
    textView.setText("broadcastVoid,subscriberSize:" + demoServer.getSubscriberSize());
  }

  @Override
  public String activityCall(int i) {
    return "activity:" + i;
  }
}
