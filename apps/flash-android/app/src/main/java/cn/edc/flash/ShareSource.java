package cn.edc.flash;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;

import static cn.edc.flash.FirmwareImage.require;

/** The two M5Burner share services have separate namespaces and download contracts. */
final class ShareSource {
    static final String WEB = "https://burner.m5stack.com/api/v1";
    private static final String DESKTOP = "https://m5burner-api.m5stack.com/api/firmware/share/";
    private static final String OSS = "https://m5burner.oss-cn-shenzhen.aliyuncs.com/firmware/";
    private static final String CDN = "https://m5burner-cdn.m5stack.com/firmware/";
    private static final int MAX_JSON = 1024 * 1024;

    static final class Share {
        final String name, version, url, alternate, firmwareId, versionId;
        Share(String name, String version, String url, String alternate, String firmwareId, String versionId) {
            this.name = name;
            this.version = version;
            this.url = url;
            this.alternate = alternate;
            this.firmwareId = firmwareId;
            this.versionId = versionId;
        }
    }

    static final class ServiceError extends IOException {
        final int status;
        final String code;
        ServiceError(int status, JSONObject json) {
            this(status, errorCode(json));
        }
        private static String errorCode(JSONObject json) {
            JSONObject data = json.optJSONObject("data");
            return data == null ? "" : data.optString("errorCode");
        }
        private ServiceError(int status, String code) {
            super(message(status, code));
            this.status = status;
            this.code = code;
        }
        boolean missing() { return status == 400 || status == 404 || status == 410; }
        boolean requiresOfficialClient() { return signatureRejected(status, code); }
        boolean captcha() { return code.contains("CAPTCHA"); }
        private static boolean signatureRejected(int status, String code) {
            return status == 403 && code.equals("REQUEST_SIGNATURE_INVALID");
        }
        private static String message(int status, String code) {
            if (signatureRejected(status, code))
                return "M5 拒绝了直接下载（403）。可在 App 内使用官方网页烧录，或选择完整 BIN。";
            if (status == 410 || code.contains("REVOKED")) return "分享码已撤销或过期";
            if (code.contains("CAPTCHA")) return "下载验证已过期或点选顺序有误";
            if (status == 400 || status == 404) return "分享码无效，或固件已下架";
            return "M5Burner 请求失败（" + status + "）";
        }
    }

    static boolean validCode(String code) {
        return code != null && code.matches("[A-Za-z0-9_-]{1,128}");
    }

    static boolean webCode(String code) {
        return code != null && (code.length() == 6 || code.length() == 16) && code.matches("[A-Za-z0-9]+");
    }

    interface Metadata {
        JSONObject get(String url) throws IOException, JSONException;
    }

    Share resolve(String code) throws IOException, JSONException {
        return resolve(code, url -> json(url, null));
    }

    static Share resolve(String code, Metadata metadata) throws IOException, JSONException {
        require(validCode(code), "请输入分享码，保留大小写");
        IOException first;
        try {
            JSONObject legacy = metadata.get(DESKTOP + code);
            JSONObject data = legacy.optJSONObject("data");
            if (legacy.optInt("status") == 1 && data != null) {
                String file = data.optString("file", "");
                require(file.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,200}"), "分享返回的固件文件名无效");
                return new Share(data.optString("name"), data.optString("version"), OSS + file, CDN + file, "", "");
            }
            first = new ServiceError(404, legacy);
        } catch (IOException ex) { first = ex; }
        if (!webCode(code)) throw first;
        try {
            String route = WEB + "/firmware-shares/" + code;
            JSONObject data = webData(metadata.get(route + "/burn"));
            JSONObject version = data.getJSONObject("currentVersion");
            String bound = data.optString("defaultVersionId", version.getString("versionId"));
            if (!bound.equals(version.getString("versionId"))) {
                JSONArray versions = data.optJSONArray("publicVersions");
                version = null;
                for (int i = 0; versions != null && i < versions.length(); i++)
                    if (bound.equals(versions.getJSONObject(i).optString("versionId"))) version = versions.getJSONObject(i);
                require(version != null, "分享绑定的版本不可用");
            }
            String fid = data.getString("firmwareId");
            require(fid.matches("[0-9]+") && bound.matches("[0-9]+"), "分享版本信息无效");
            String downloadUrl = code.length() == 6
                    ? WEB + "/firmwares/" + fid + "/versions/" + bound + "/download"
                    : route + "/download";
            return new Share(data.optString("firmwareName"), version.optString("versionName"),
                    downloadUrl, null, fid, bound);
        } catch (ServiceError ex) {
            if (ex.missing() && !(first instanceof ServiceError && ((ServiceError) first).missing())) throw first;
            throw ex;
        }
    }

    JSONObject challenge(Share share) throws IOException, JSONException {
        return webData(json(WEB + "/firmware-burn/captcha", new JSONObject()
                .put("firmwareId", share.firmwareId).put("versionId", share.versionId)));
    }

    String verify(JSONObject challenge, JSONArray clicks) throws IOException, JSONException {
        return webData(json(WEB + "/firmware-burn/captcha/verify", new JSONObject()
                .put("captchaToken", challenge.getString("captchaToken")).put("clicks", clicks)))
                .getString("captchaToken");
    }

    void download(Share share, String verifiedToken, File destination, EspFlasher.Progress progress)
            throws IOException, JSONException {
        String url = share.url;
        if (verifiedToken != null) url += "?captchaToken=" + URLEncoder.encode(verifiedToken, "UTF-8");
        try {
            binary(url, destination, progress);
        } catch (IOException first) {
            EspFlasher.interrupted();
            if (share.alternate == null) throw first;
            progress.update("切换固件下载节点", -1);
            binary(share.alternate, destination, progress);
        }
    }

    private static void binary(String url, File dest, EspFlasher.Progress progress) throws IOException, JSONException {
        HttpURLConnection c = open(url, null);
        try {
            int status = c.getResponseCode();
            String type = String.valueOf(c.getContentType()).toLowerCase(Locale.ROOT);
            if (status != 200 || type.contains("json")) {
                JSONObject error = responseJson(c);
                throw new ServiceError(error.optInt("code", status), error);
            }
            long expected = c.getContentLengthLong();
            require(expected != 0 && expected <= FirmwareImage.MAX_SIZE, "下载文件大小无效");
            String checksum = c.getHeaderField("Content-MD5");
            MessageDigest md5 = FirmwareImage.digest("MD5");
            try (InputStream in = c.getInputStream(); OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                byte[] bytes = new byte[32768];
                int total = 0, shown = -1;
                for (int n; (n = in.read(bytes)) >= 0;) {
                    EspFlasher.interrupted();
                    require(n <= FirmwareImage.MAX_SIZE - total, "下载文件超出大小限制");
                    total += n;
                    out.write(bytes, 0, n);
                    md5.update(bytes, 0, n);
                    int percent = expected > 0 ? (int) (100L * total / expected) : -1;
                    if (percent != shown) progress.update("下载固件", percent);
                    shown = percent;
                }
                require(total > 0 && (expected < 0 || total == expected), "下载不完整，请重试");
                if (checksum != null) require(Base64.getEncoder().encodeToString(md5.digest()).equals(checksum.trim()),
                        "下载文件与服务端 MD5 不符");
            }
        } finally { c.disconnect(); }
    }

    private static JSONObject webData(JSONObject response) throws IOException, JSONException {
        int code = response.optInt("code", -1);
        if (code != 200 && code != 201) throw new ServiceError(code, response);
        return response.getJSONObject("data");
    }

    private static JSONObject json(String url, JSONObject post) throws IOException, JSONException {
        HttpURLConnection c = open(url, post);
        try {
            int status = c.getResponseCode();
            JSONObject body = responseJson(c);
            if (status / 100 != 2) throw new ServiceError(status, body);
            return body;
        } finally { c.disconnect(); }
    }

    private static JSONObject responseJson(HttpURLConnection c) throws IOException, JSONException {
        boolean error = c.getResponseCode() >= 400;
        try (InputStream in = error ? c.getErrorStream() : c.getInputStream()) {
            if (in == null) return new JSONObject();
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) >= 0;) {
                require(body.size() + n <= MAX_JSON, "服务端回复过大");
                body.write(b, 0, n);
            }
            String value = new String(body.toByteArray(), StandardCharsets.UTF_8).trim();
            if (error && !value.startsWith("{")) return new JSONObject();
            return new JSONObject(value);
        }
    }

    private static HttpURLConnection open(String url, JSONObject post) throws IOException {
        URL target = new URL(url);
        for (int hop = 0; hop < 6; hop++) {
            EspFlasher.interrupted();
            String host = target.getHost().toLowerCase(Locale.ROOT);
            require(target.getProtocol().equals("https") && target.getUserInfo() == null
                    && (target.getPort() == -1 || target.getPort() == 443)
                    && (host.endsWith(".m5stack.com") || host.equals("m5burner.oss-cn-shenzhen.aliyuncs.com")),
                    "固件下载地址无效");
            HttpURLConnection c = (HttpURLConnection) target.openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(12000);
                c.setReadTimeout(30000);
                c.setRequestProperty("Accept-Encoding", "identity");
                c.setRequestProperty("language", "CN");
                if (post != null) {
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    try (OutputStream out = c.getOutputStream()) {
                        out.write(post.toString().getBytes(StandardCharsets.UTF_8));
                    }
                }
                int status = c.getResponseCode();
                if (status < 300 || status >= 400) return c;
                String location = c.getHeaderField("Location");
                require(location != null && post == null, "服务端返回了无效跳转");
                target = new URL(target, location);
            } catch (IOException | RuntimeException e) { c.disconnect(); throw e; }
            c.disconnect();
        }
        throw new IOException("固件下载跳转次数过多");
    }
}
