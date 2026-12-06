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

import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.List;

import qing.albatross.annotation.FieldRef;
import qing.albatross.annotation.FuzzyMatch;
import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossErr;

@TargetClass(className = "libcore.io.Linux")
public class LinuxH {


  @TargetClass
  public static class StructIfaddrs {
    @FieldRef
    public String ifa_name;
    @FieldRef
    public int ifa_flags;
    @FieldRef
    public InetAddress ifa_addr;
    @FieldRef
    public InetAddress ifa_netmask;
    @FieldRef
    public InetAddress ifa_broadaddr;
    @FieldRef
    public byte[] hwaddr;
  }

  @MethodBackup
  private native static @FuzzyMatch StructIfaddrs[] getifaddrs(Object self);


  @MethodHook
  private static @FuzzyMatch StructIfaddrs[] getifaddrs$Hook(Object self) {
    Albatross.log("getifaddrs");
    StructIfaddrs[] results = getifaddrs(self);
    if (results != null && results.length > 0) {
      boolean filter = false;
      int count = 0;
      for (StructIfaddrs structIfaddr : results) {
        String ifa_name = structIfaddr.ifa_name;
        if (ifa_name != null && ifa_name.contains("tun")) {
          Albatross.log("filter if:" + ifa_name);
          filter = true;
        } else {
          count++;
        }
      }
      if (filter) {
        StructIfaddrs[] replaced = new StructIfaddrs[count];
        int index = 0;
        for (StructIfaddrs structIfaddr : results) {
          String ifa_name = structIfaddr.ifa_name;
          if (ifa_name != null && ifa_name.contains("tun")) {
          } else {
            replaced[index] = structIfaddr;
            index++;
          }
        }
        return replaced;
      }
    }
    return results;
  }


  public static boolean isVpnEnabledByNetworkInterface() {
    try {
      // 遍历所有网络接口
      Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
      while (interfaces.hasMoreElements()) {
        NetworkInterface networkInterface = interfaces.nextElement();
        // VPN常见的接口名称：tun、tap、ppp、ipsec、vpn等
        String interfaceName = networkInterface.getName().toLowerCase();
        if (interfaceName.contains("tun") ||
            interfaceName.contains("tap") ||
            interfaceName.contains("ppp") ||
            interfaceName.contains("ipsec") ||
            interfaceName.contains("vpn")) {
          return true;
        }
        // 额外检查：接口是否有非本地的IP地址（可选）
        List<InterfaceAddress> addresses = networkInterface.getInterfaceAddresses();
        for (InterfaceAddress addr : addresses) {
          if (addr.getAddress().isSiteLocalAddress()) {
            continue;
          }
          interfaceName = addr.toString();
          // 非本地地址且接口名符合特征，判定为VPN
          if (interfaceName.contains("tun") || interfaceName.contains("ppp")) {
            return true;
          }
        }
      }
    } catch (Exception e) {
    }
    return false;
  }

  public static void test() throws AlbatrossErr {
    Albatross.hookClass(LinuxH.class);
    assert !isVpnEnabledByNetworkInterface();

  }

}
