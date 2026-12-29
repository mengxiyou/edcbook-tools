package cn.edc.flash;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class ShareSourceTest {
    // Synthetic identifiers above the exact integer range of a double.
    private static final String FIRMWARE = "1000000000000000001";
    private static final String BOUND = "2000000000000000001";
    private static final String NEWER = "2000000000000000002";

    private static JSONObject version(String id, String name) throws JSONException {
        return new JSONObject().put("versionId", id).put("versionName", name);
    }

    private static JSONObject metadata() throws JSONException {
        return new JSONObject()
                .put("firmwareId", FIRMWARE)
                .put("firmwareName", "EDC Book")
                .put("currentVersion", version(NEWER, "newer"))
                .put("defaultVersionId", BOUND)
                .put("publicVersions", new JSONArray().put(version(BOUND, "shared")));
    }

    private static ShareSource.Share resolve(String code, JSONObject webData) throws Exception {
        String desktop = "https://m5burner-api.m5stack.com/api/firmware/share/" + code;
        String burn = ShareSource.WEB + "/firmware-shares/" + code + "/burn";
        List<String> requests = new ArrayList<>();
        ShareSource.Share share = ShareSource.resolve(code, url -> {
            requests.add(url);
            if (url.equals(desktop)) throw new ShareSource.ServiceError(400, new JSONObject());
            assertEquals(burn, url);
            return new JSONObject().put("code", 200).put("data", webData);
        });
        assertEquals(Arrays.asList(desktop, burn), requests);
        return share;
    }

    @Test public void publicShortCodeDownloadsTheVersionBoundByTheShare() throws Exception {
        ShareSource.Share share = resolve("xY3z4A", metadata());
        assertEquals("shared", share.version);
        assertEquals(BOUND, share.versionId);
        assertEquals(ShareSource.WEB + "/firmwares/" + FIRMWARE + "/versions/" + BOUND
                + "/download", share.url);
    }

    @Test public void privateCodeDownloadsThroughTheShare() throws Exception {
        String code = "A01bC234dEF5678z";
        JSONObject data = metadata();
        data.remove("defaultVersionId");
        data.remove("publicVersions");
        ShareSource.Share share = resolve(code, data);
        assertEquals(NEWER, share.versionId);
        assertEquals(ShareSource.WEB + "/firmware-shares/" + code + "/download", share.url);
    }

    @Test public void missingBoundVersionStopsBeforeDownload() throws Exception {
        JSONObject data = metadata().put("publicVersions", new JSONArray());
        IOException error = assertThrows(IOException.class, () -> resolve("xY3z4A", data));
        assertEquals("分享绑定的版本不可用", error.getMessage());
    }

    @Test public void desktopShareKeepsCaseAndRestrictsBothDownloadHosts() throws Exception {
        List<String> requests = new ArrayList<>();
        ShareSource.Share share = ShareSource.resolve("Demo-test_7", url -> {
            requests.add(url);
            return new JSONObject().put("status", 1).put("data", new JSONObject()
                    .put("file", "Demo_1.2-AB.bin").put("name", "Fixture").put("version", "1.2"));
        });
        assertEquals(Arrays.asList("https://m5burner-api.m5stack.com/api/firmware/share/Demo-test_7"), requests);
        assertEquals("Fixture", share.name);
        assertEquals("1.2", share.version);
        assertEquals("https://m5burner.oss-cn-shenzhen.aliyuncs.com/firmware/Demo_1.2-AB.bin", share.url);
        assertEquals("https://m5burner-cdn.m5stack.com/firmware/Demo_1.2-AB.bin", share.alternate);
    }

    @Test public void invalidCodesNeverStartLookup() {
        for (String code : new String[]{null, "", "a b", "a/b", "foo?bar", "a\nb", "A".repeat(129)}) {
            assertThrows(IOException.class, () -> ShareSource.resolve(code, url -> {
                throw new AssertionError("unexpected request");
            }));
        }
    }

    @Test public void malformedFileAndVersionCannotBecomeDownloadPaths() throws Exception {
        for (String file : new String[]{"", "../image.bin", "/absolute", "a\\b", "a?b", "https://example.org"}) {
            assertThrows(IOException.class, () -> ShareSource.resolve("desktop_only", url ->
                    new JSONObject().put("status", 1).put("data", new JSONObject().put("file", file))));
        }
        assertThrows(IOException.class, () -> resolve("xY3z4A", metadata().put("firmwareId", "../")));
        JSONObject data = metadata().put("defaultVersionId", "../")
                .put("publicVersions", new JSONArray().put(version("../", "bad")));
        assertThrows(IOException.class, () -> resolve("xY3z4A", data));
    }

    @Test public void revokedShareStopsAfterTheTwoMetadataRequests() {
        List<String> requests = new ArrayList<>();
        IOException error = assertThrows(IOException.class, () -> ShareSource.resolve("xY3z4A", url -> {
            requests.add(url);
            throw new ShareSource.ServiceError(requests.size() == 1 ? 404 : 410, new JSONObject());
        }));
        assertEquals(2, requests.size());
        assertEquals("分享码已撤销或过期", error.getMessage());
    }

    @Test public void rejectedWebSignatureOffersLocalFileForBothCodeLengths() {
        for (String code : new String[]{"xY3z4A", "A01bC234dEF5678z"}) {
            List<String> requests = new ArrayList<>();
            ShareSource.ServiceError error = assertThrows(ShareSource.ServiceError.class,
                    () -> ShareSource.resolve(code, url -> {
                        requests.add(url);
                        if (requests.size() == 1) throw new ShareSource.ServiceError(400, new JSONObject());
                        throw new ShareSource.ServiceError(403, new JSONObject().put("data",
                                new JSONObject().put("errorCode", "REQUEST_SIGNATURE_INVALID")));
                    }));
            assertEquals(2, requests.size());
            assertTrue(error.requiresOfficialClient());
            assertFalse(error.captcha());
            assertTrue(error.getMessage().contains("完整 BIN"));
            assertFalse(error.getMessage().contains(code));
        }
    }

    @Test public void otherRejectionsDoNotOfferAnOfficialLink() throws Exception {
        for (String code : new String[]{"", "FORBIDDEN", "CAPTCHA_REQUIRED", "SHARE_REVOKED"}) {
            ShareSource.ServiceError error = new ShareSource.ServiceError(403, new JSONObject().put("data",
                    new JSONObject().put("errorCode", code)));
            assertFalse(error.requiresOfficialClient());
        }
        assertFalse(ShareSource.webCode("aBc-12"));
        assertFalse(ShareSource.webCode("123456?foo=1"));
    }
}
