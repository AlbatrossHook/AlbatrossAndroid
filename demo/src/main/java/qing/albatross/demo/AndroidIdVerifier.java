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

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Android ID 多通道读取与交叉校验工具。
 *
 * <p>用途：同一个进程内分别走 framework API、SettingsProvider query/call、Settings 缓存反射、
 * shell 命令等路径读取 {@link Settings.Secure#ANDROID_ID}，用于发现常见 Hook/篡改造成的不一致。</p>
 *
 * <p>说明：该工具只能做“篡改迹象”判断，不能作为绝对可信证明。系统 ROM、权限、hidden API 限制、
 * shell 不可用等都会导致部分通道失败；失败会记录到 errors，不会直接判定为篡改。</p>
 */
public final class AndroidIdVerifier {

  private static final String KEY_ANDROID_ID = Settings.Secure.ANDROID_ID;
  private static final Uri SECURE_URI = Settings.Secure.CONTENT_URI;
  private static final Uri SECURE_CALL_URI = Uri.parse("content://settings/secure");
  private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{16}$");
  private static final Pattern CONTENT_VALUE_PATTERN = Pattern.compile("(?:^|[\\s,])value=([^,\\s}]+)");
  private static final long SHELL_TIMEOUT_MS = 1500L;
  private static final String SOURCE_SECURE_GET_STRING = "secure_getString";
  private static final String SOURCE_PROVIDER_CALL = "secure_provider_call";
  private static final String SOURCE_PROVIDER_QUERY = "secure_provider_query";
  private static final String SOURCE_PROVIDER_ITEM_URI = "secure_provider_query_item_uri";
  private static final String SOURCE_CACHE_REFLECT = "secure_name_value_cache_reflect";
  private static final String SOURCE_SHELL_SETTINGS_GET = "shell_settings_get";
  private static final String SOURCE_SHELL_CONTENT_QUERY = "shell_content_query";

  private AndroidIdVerifier() {
  }

  /**
   * 读取全部可用通道并给出交叉校验结果。
   */
  public static CheckResult verify(Context context) {
    LinkedHashMap<String, String> values = new LinkedHashMap<>();
    LinkedHashMap<String, String> errors = new LinkedHashMap<>();

    if (context == null) {
      errors.put("context", "context == null");
      return buildResult(values, errors);
    }

    Context appContext = context.getApplicationContext() == null ? context : context.getApplicationContext();
    ContentResolver resolver = appContext.getContentResolver();

    // 先走官方 API，顺便让 Settings.Secure 的 NameValueCache 有机会被填充。
    read(SOURCE_SECURE_GET_STRING, values, errors, new Reader() {
      @Override
      public String read() {
        return Settings.Secure.getString(resolver, KEY_ANDROID_ID);
      }
    });

    read(SOURCE_PROVIDER_CALL, values, errors, new Reader() {
      @Override
      public String read() {
        return readByProviderCall(resolver);
      }
    });

    read(SOURCE_PROVIDER_QUERY, values, errors, new Reader() {
      @Override
      public String read() {
        return readByProviderQuery(resolver);
      }
    });

    read(SOURCE_PROVIDER_ITEM_URI, values, errors, new Reader() {
      @Override
      public String read() {
        return readByProviderItemUri(resolver);
      }
    });

    read(SOURCE_CACHE_REFLECT, values, errors, new Reader() {
      @Override
      public String read() throws Exception {
        return readFromSecureNameValueCache();
      }
    });

    read(SOURCE_SHELL_SETTINGS_GET, values, errors, new Reader() {
      @Override
      public String read() throws Exception {
        return readByShellSettingsGet();
      }
    });

    read(SOURCE_SHELL_CONTENT_QUERY, values, errors, new Reader() {
      @Override
      public String read() throws Exception {
        return readByShellContentQuery();
      }
    });

    return buildResult(values, errors);
  }

  /**
   * 只返回官方 API 读到的 Android ID；需要轻量获取时使用。
   */
  public static String getAndroidId(Context context) {
    if (context == null) return null;
    return Settings.Secure.getString(context.getContentResolver(), KEY_ANDROID_ID);
  }

  private static void read(String source, Map<String, String> values, Map<String, String> errors, Reader reader) {
    try {
      String value = normalize(reader.read());
      if (!TextUtils.isEmpty(value)) {
        values.put(source, value);
      } else {
        errors.put(source, isAuxiliarySource(source) ? "unavailable: empty value" : "empty value");
      }
    } catch (Throwable t) {
      errors.put(source, t.getClass().getSimpleName() + ": " + safeMessage(t));
    }
  }

  private static String readByProviderCall(ContentResolver resolver) {
    Bundle args = new Bundle();
    Bundle result = resolver.call(SECURE_CALL_URI, "GET_secure", KEY_ANDROID_ID, args);
    if (result == null) return null;

    String value = result.getString("value");
    if (!TextUtils.isEmpty(value)) return value;

    // 兼容不同 ROM 的返回 key。
    for (String key : result.keySet()) {
      Object obj = result.get(key);
      if (obj instanceof String && !TextUtils.isEmpty((String) obj)) {
        return (String) obj;
      }
    }
    return null;
  }

  private static String readByProviderQuery(ContentResolver resolver) {
    Cursor cursor = null;
    try {
      cursor = resolver.query(
          SECURE_URI,
          new String[]{"name", "value"},
          "name=?",
          new String[]{KEY_ANDROID_ID},
          null
      );
      if (cursor != null && cursor.moveToFirst()) {
        return getCursorValue(cursor);
      }
      return null;
    } finally {
      if (cursor != null) cursor.close();
    }
  }

  private static String readByProviderItemUri(ContentResolver resolver) {
    Cursor cursor = null;
    try {
      cursor = resolver.query(
          Uri.withAppendedPath(SECURE_URI, KEY_ANDROID_ID),
          null,
          null,
          null,
          null
      );
      if (cursor != null && cursor.moveToFirst()) {
        return getCursorValue(cursor);
      }
      return null;
    } finally {
      if (cursor != null) cursor.close();
    }
  }

  private static String getCursorValue(Cursor cursor) {
    int valueIndex = cursor.getColumnIndex("value");
    if (valueIndex >= 0) return cursor.getString(valueIndex);

    int nameIndex = cursor.getColumnIndex("name");
    if (nameIndex >= 0) {
      for (int i = 0; i < cursor.getColumnCount(); i++) {
        if (i != nameIndex) {
          String value = cursor.getString(i);
          if (!TextUtils.isEmpty(value) && !KEY_ANDROID_ID.equals(value)) return value;
        }
      }
    }
    return null;
  }

  @SuppressWarnings("unchecked")
  private static String readFromSecureNameValueCache() throws Exception {
    Field cacheField = Settings.Secure.class.getDeclaredField("sNameValueCache");
    cacheField.setAccessible(true);
    Object cache = cacheField.get(null);
    if (cache == null) return null;

    Field valuesField = findField(cache.getClass(), "mValues");
    if (valuesField == null) return null;
    valuesField.setAccessible(true);
    Object values = valuesField.get(cache);
    if (values instanceof Map) {
      Object value = ((Map<String, ?>) values).get(KEY_ANDROID_ID);
      return value == null ? null : String.valueOf(value);
    }
    return null;
  }

  private static Field findField(Class<?> clazz, String name) {
    Class<?> current = clazz;
    while (current != null) {
      try {
        return current.getDeclaredField(name);
      } catch (NoSuchFieldException ignored) {
        current = current.getSuperclass();
      }
    }
    return null;
  }

  private static String readByShellSettingsGet() throws Exception {
    return shell(new String[]{"settings", "get", "secure", KEY_ANDROID_ID});
  }

  private static String readByShellContentQuery() throws Exception {
    String output = shell(new String[]{
        "content", "query",
        "--uri", "content://settings/secure",
        "--where", "name='" + KEY_ANDROID_ID + "'"
    });
    Matcher matcher = CONTENT_VALUE_PATTERN.matcher(output);
    if (matcher.find()) return matcher.group(1);
    return output;
  }

  private static String shell(String[] command) throws IOException, InterruptedException {
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    boolean finished;
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
      finished = process.waitFor(SHELL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    } else {
      finished = waitForBeforeO(process, SHELL_TIMEOUT_MS);
    }
    if (!finished) {
      process.destroy();
      throw new IOException("timeout after " + SHELL_TIMEOUT_MS + "ms");
    }

    String output = readAll(process.getInputStream()).trim();
    int exitCode = process.exitValue();
    if (exitCode != 0) {
      if (isPermissionDeniedOutput(output)) {
        throw new IOException("permission denied: exit=" + exitCode + ", output=" + firstLine(output));
      }
      throw new IOException("exit=" + exitCode + ", output=" + abbreviate(output, 300));
    }
    return output;
  }

  private static boolean isPermissionDeniedOutput(String output) {
    if (output == null) return false;
    String lower = output.toLowerCase(Locale.US);
    return lower.contains("securityexception")
        || lower.contains("permission denial")
        || lower.contains("requires android.permission");
  }

  private static String firstLine(String output) {
    if (output == null) return "";
    int index = output.indexOf('\n');
    return abbreviate(index >= 0 ? output.substring(0, index) : output, 200);
  }

  private static String abbreviate(String value, int maxLength) {
    if (value == null || value.length() <= maxLength) return value;
    return value.substring(0, maxLength) + "...";
  }

  private static boolean waitForBeforeO(Process process, long timeoutMs) throws InterruptedException {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline) {
      try {
        process.exitValue();
        return true;
      } catch (IllegalThreadStateException ignored) {
        Thread.sleep(30L);
      }
    }
    return false;
  }

  private static String readAll(InputStream inputStream) throws IOException {
    BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream));
    StringBuilder sb = new StringBuilder();
    String line;
    while ((line = reader.readLine()) != null) {
      if (sb.length() > 0) sb.append('\n');
      sb.append(line);
    }
    return sb.toString();
  }

  private static CheckResult buildResult(LinkedHashMap<String, String> rawValues,
                                         LinkedHashMap<String, String> errors) {
    LinkedHashMap<String, String> values = new LinkedHashMap<>();
    LinkedHashMap<String, List<String>> allValueSources = new LinkedHashMap<>();
    LinkedHashMap<String, List<String>> coreValueSources = new LinkedHashMap<>();
    for (Map.Entry<String, String> entry : rawValues.entrySet()) {
      String normalized = normalize(entry.getValue());
      if (TextUtils.isEmpty(normalized)) continue;
      values.put(entry.getKey(), normalized);
      addValueSource(allValueSources, normalized, entry.getKey());
      if (isCoreSource(entry.getKey())) {
        addValueSource(coreValueSources, normalized, entry.getKey());
      }
    }

    // 普通 App 环境下，shell 命令和 Settings 内部缓存反射经常不可用。
    // 因此共识值优先由稳定的 App 内读取链路决定；辅助链路只有“成功且不一致”时才作为可疑信号。
    String consensus = chooseConsensus(coreValueSources.isEmpty() ? allValueSources : coreValueSources);
    List<String> reasons = new ArrayList<>();

    if (coreValueSources.isEmpty()) {
      reasons.add("核心通道没有成功读取 Android ID");
    }
    if (coreValueSources.size() > 1) {
      reasons.add("核心通道返回了不一致的 Android ID: " + coreValueSources);
    }
    if (!TextUtils.isEmpty(consensus)) {
      for (Map.Entry<String, String> entry : values.entrySet()) {
        if (!consensus.equals(entry.getValue())) {
          if (isCoreSource(entry.getKey()) || isAuxiliarySource(entry.getKey())) {
            reasons.add(entry.getKey() + " 与核心共识值不一致: " + entry.getValue());
          }
        }
      }
    }
    if (!TextUtils.isEmpty(consensus) && !isLikelyValidAndroidId(consensus)) {
      reasons.add("核心共识值格式异常: " + consensus);
    }
    for (Map.Entry<String, String> entry : values.entrySet()) {
      if (!isLikelyValidAndroidId(entry.getValue())) {
        reasons.add(entry.getKey() + " 返回值格式异常: " + entry.getValue());
      }
    }

    boolean suspicious = !reasons.isEmpty();

    return new CheckResult(values, errors, consensus, suspicious, reasons);
  }

  private static void addValueSource(LinkedHashMap<String, List<String>> valueSources,
                                     String value,
                                     String source) {
    List<String> sources = valueSources.get(value);
    if (sources == null) {
      sources = new ArrayList<>();
      valueSources.put(value, sources);
    }
    sources.add(source);
  }

  private static boolean isCoreSource(String source) {
    return SOURCE_SECURE_GET_STRING.equals(source)
        || SOURCE_PROVIDER_CALL.equals(source)
        || SOURCE_PROVIDER_QUERY.equals(source)
        || SOURCE_PROVIDER_ITEM_URI.equals(source);
  }

  private static boolean isAuxiliarySource(String source) {
    return SOURCE_CACHE_REFLECT.equals(source)
        || SOURCE_SHELL_SETTINGS_GET.equals(source)
        || SOURCE_SHELL_CONTENT_QUERY.equals(source);
  }

  private static String chooseConsensus(LinkedHashMap<String, List<String>> valueSources) {
    String consensus = null;
    int maxCount = 0;
    for (Map.Entry<String, List<String>> entry : valueSources.entrySet()) {
      int count = entry.getValue().size();
      if (count > maxCount) {
        consensus = entry.getKey();
        maxCount = count;
      }
    }
    return consensus;
  }

  private static String normalize(String value) {
    if (value == null) return null;
    String v = value.trim();
    if (v.length() == 0) return null;

    // shell/content query 可能返回 value=xxxx 或 value=xxxx\n，优先提取 value 字段。
    Matcher matcher = CONTENT_VALUE_PATTERN.matcher(v);
    if (matcher.find()) v = matcher.group(1).trim();

    if ("null".equalsIgnoreCase(v) || "(null)".equalsIgnoreCase(v)) return null;
    return v.toLowerCase(Locale.US);
  }

  private static boolean isLikelyValidAndroidId(String value) {
    if (TextUtils.isEmpty(value)) return false;
    if ("9774d56d682e549c".equalsIgnoreCase(value)) return false; // 历史 bug 默认值。
    return HEX_64_PATTERN.matcher(value).matches();
  }

  private static String safeMessage(Throwable t) {
    String message = t.getMessage();
    return message == null ? "" : message;
  }

  private interface Reader {
    String read() throws Exception;
  }

  /**
   * Android ID 校验结果。
   */
  public static final class CheckResult {
    /**
     * 每个通道成功读取到的值。
     */
    public final Map<String, String> values;
    /**
     * 每个失败通道的错误原因。
     */
    public final Map<String, String> errors;
    /**
     * 多数值；平票时取最先成功读取的值。
     */
    public final String consensusAndroidId;
    /**
     * true 表示存在篡改/Hook/环境异常迹象。
     */
    public final boolean suspicious;
    /**
     * 判定原因。
     */
    public final List<String> reasons;

    private CheckResult(Map<String, String> values,
                        Map<String, String> errors,
                        String consensusAndroidId,
                        boolean suspicious,
                        List<String> reasons) {
      this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
      this.errors = Collections.unmodifiableMap(new LinkedHashMap<>(errors));
      this.consensusAndroidId = consensusAndroidId;
      this.suspicious = suspicious;
      this.reasons = Collections.unmodifiableList(new ArrayList<>(dedupe(reasons)));
    }

    public boolean isTrusted() {
      return !suspicious;
    }

    public String toReportString() {
      StringBuilder sb = new StringBuilder();
      sb.append("AndroidIdCheck{suspicious=").append(suspicious)
          .append(", consensusAndroidId=").append(consensusAndroidId)
          .append('}');
      sb.append("\nvalues=").append(values);
      if (!errors.isEmpty()) sb.append("\nerrors=").append(errors);
      if (!reasons.isEmpty()) sb.append("\nreasons=").append(reasons);
      return sb.toString();
    }

    @Override
    public String toString() {
      return toReportString();
    }
  }

  private static List<String> dedupe(List<String> source) {
    Set<String> set = new LinkedHashSet<>(source);
    return new ArrayList<>(set);
  }
}
