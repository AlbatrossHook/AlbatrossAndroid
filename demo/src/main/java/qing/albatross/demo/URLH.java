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

package qing.albatross.demo;

import java.io.IOException;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;

import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;


@TargetClass(URL.class)
public class URLH {


  static String getExceptionDesc(Exception e) {
    Albatross.log(e.toString(), e);
    return "desc:" + e.toString();
//    Albatross.log("getExceptionDesc", e);
//    return "demo";
  }
  static String getExceptionDesc() {
//    Albatross.log(e.toString(), e);
//    return "desc:" + e.toString();
    Albatross.log("getExceptionDesc", new Exception("openConnection"));
    return "demo";
  }

  public static  String exceptionName  = "openConnectionStatic";

//  @MethodBackup
//  static native URLConnection openConnection(URL url);
  @MethodBackup
  @MethodHook//(hookerExec = CompileOption.COMPILE_DECOMPILE)
  private static URLConnection openConnection(URL url) throws IOException {
    getExceptionDesc(new Exception(exceptionName));
    return openConnection(url);
  }


  @MethodBackup
  @MethodHook
  static URLConnection openConnection(URL url, Proxy proxy) throws IOException {
    getExceptionDesc(new Exception("openConnection2"));
    return openConnection(url, proxy);
  }
}
