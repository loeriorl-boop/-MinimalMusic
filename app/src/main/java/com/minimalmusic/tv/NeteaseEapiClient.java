package com.minimalmusic.tv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** Minimal NetEase EAPI transport used by the native QR login flow. */
public final class NeteaseEapiClient {
    private static final String KEY = "e82ckenh8dichen8";
    private static final String DOMAIN = "https://interfacepc.music.163.com";
    private final SharedPreferences prefs;

    public NeteaseEapiClient(Context context) {
        prefs = context.getSharedPreferences("netease_session", Context.MODE_PRIVATE);
    }

    public JSONObject qrKey() throws Exception {
        JSONObject data = new JSONObject();
        data.put("type", 3);
        return post("/api/login/qrcode/unikey", data);
    }

    public JSONObject qrCheck(String key) throws Exception {
        JSONObject data = new JSONObject();
        data.put("key", key);
        data.put("type", 3);
        return post("/api/login/qrcode/client/login", data);
    }

    private JSONObject post(String path, JSONObject data) throws Exception {
        long now = System.currentTimeMillis();
        String deviceId = prefs.getString("eapi_device_id", "");
        if (deviceId.isEmpty()) {
            deviceId = UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
            prefs.edit().putString("eapi_device_id", deviceId).apply();
        }
        JSONObject header = new JSONObject();
        header.put("osver", "7.1.2");
        header.put("deviceId", deviceId);
        header.put("os", "android");
        header.put("appver", "8.20.20.231215173437");
        header.put("versioncode", "140");
        header.put("mobilename", "MinimalMusic TV");
        header.put("buildver", String.valueOf(now / 1000L));
        header.put("resolution", "1920x1080");
        header.put("__csrf", "");
        header.put("channel", "xiaomi");
        header.put("requestId", now + "_" + String.format(Locale.US, "%04d", new Random().nextInt(1000)));
        data.put("header", header);
        data.put("e_r", false);

        String cookie = prefs.getString("cookie", "");
        String nuid = prefs.getString("eapi_nuid", "");
        if (nuid.isEmpty()) {
            nuid = UUID.randomUUID().toString().replace("-", "").toLowerCase(Locale.ROOT);
            prefs.edit().putString("eapi_nuid", nuid).apply();
        }
        StringBuilder cookieBuilder = new StringBuilder();
        if (!cookie.isEmpty()) cookieBuilder.append(cookie).append("; ");
        cookieBuilder.append("__remember_me=true; ntes_kaola_ad=1; _ntes_nuid=").append(nuid)
            .append("; _ntes_nnid=").append(nuid).append(",").append(now)
            .append("; WNMCID=").append(prefs.getString("eapi_wnmcid", ""))
            .append("; WEVNSM=1.0.0; os=android; osver=7.1.2; appver=8.20.20.231215173437; channel=xiaomi; deviceId=").append(deviceId);
        if (cookieBuilder.indexOf("WNMCID=") >= 0 && prefs.getString("eapi_wnmcid", "").isEmpty()) {
            String wn = UUID.randomUUID().toString().replace("-", "").substring(0, 6) + "." + now + ".01.0";
            prefs.edit().putString("eapi_wnmcid", wn).apply();
            int wi = cookieBuilder.indexOf("WNMCID=");
            int we = cookieBuilder.indexOf("; ", wi);
            cookieBuilder.replace(wi + 7, we < 0 ? cookieBuilder.length() : we, wn);
        }
        String cookieHeader = cookieBuilder.toString();

        String json = data.toString();
        String signSource = "nobody" + path + "use" + json + "md5forencrypt";
        String digest = md5(signSource);
        String plain = path + "-36cd479b6b5-" + json + "-36cd479b6b5-" + digest;
        String encrypted = aesHex(plain);
        byte[] body = ("params=" + URLEncoder.encode(encrypted, "UTF-8")).getBytes("UTF-8");

        HttpURLConnection c = (HttpURLConnection) new URL(DOMAIN + "/eapi" + path.substring(4)).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setRequestProperty("User-Agent", "NeteaseMusic/9.5.61.260802021928(9005061);Dalvik/2.1.0 (Linux; U; Android 7.1.2; MinimalMusic TV Build/N2G48B)");
        c.setRequestProperty("Referer", "https://music.163.com/");
        c.setRequestProperty("Cookie", cookieHeader);
        try (OutputStream out = c.getOutputStream()) { out.write(body); }
        int status = c.getResponseCode();
        InputStream stream = status >= 200 && status < 300 ? c.getInputStream() : c.getErrorStream();
        if (stream == null) throw new IOException("网易云 HTTP " + status);
        String response;
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            response = new String(out.toByteArray(), "UTF-8");
        } finally {
            List<String> set = c.getHeaderFields().get("Set-Cookie");
            if (set != null) {
                StringBuilder merged = new StringBuilder(prefs.getString("cookie", ""));
                for (String item : set) {
                    String pair = item.split(";", 2)[0].trim();
                    if (pair.contains("=")) {
                        String name = pair.substring(0, pair.indexOf('='));
                        String[] old = merged.toString().split(";\\s*");
                        StringBuilder next = new StringBuilder();
                        for (String p : old) if (!p.startsWith(name + "=")) {
                            if (next.length() > 0) next.append("; ");
                            next.append(p);
                        }
                        if (next.length() > 0) next.append("; ");
                        next.append(pair);
                        merged = next;
                    }
                }
                prefs.edit().putString("cookie", merged.toString()).putLong("saved_at", System.currentTimeMillis()).apply();
            }
            c.disconnect();
        }
        JSONObject result;
        try { result = new JSONObject(response); }
        catch (Exception e) { throw new IOException("网易云返回无法解析的 EAPI 响应：" + response.substring(0, Math.min(160, response.length()))); }
        return result;
    }

    private static String md5(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes("UTF-8"));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) out.append(String.format(Locale.US, "%02x", b & 255));
        return out.toString();
    }

    private static String aesHex(String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY.getBytes("UTF-8"), "AES"));
        byte[] bytes = cipher.doFinal(value.getBytes("UTF-8"));
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format(Locale.US, "%02X", b & 255));
        return out.toString();
    }
}
