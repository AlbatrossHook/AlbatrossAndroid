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

package qing.albatross.demo.server;

import qing.albatross.server.Broadcast;

public interface DemoApi {

  byte callApi(String arg);

  String callReturnObject(int i);

  @Broadcast
  String broadcast(String data);

  @Broadcast
  short jsonObject(String dict, String list);

  @Broadcast
  byte broadcastLongArgTest(double d1, String s2, byte b3, long l4, double d5, byte b6, String s7, int i8, double i9, byte b10, float s11);


  byte receiveLongArgTest(double d1, String s2, byte b3, long l4, double d5, byte b6, String s7, int i8, double i9, byte b10, float s11);

  @Broadcast
  int sendPrimary(String s, int i);

  @Broadcast
  byte sendLongString(String s);

  @Broadcast
  void sendNoReturn(long i);

  void throwException(String s);

  String startActivity(String pkgName, String activity, int uid);

  @Broadcast
  void rawData(byte[] bs);

}
