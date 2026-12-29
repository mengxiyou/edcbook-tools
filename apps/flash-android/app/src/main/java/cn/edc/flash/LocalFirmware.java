package cn.edc.flash;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.*;
import java.security.MessageDigest;
import java.util.Locale;

import static cn.edc.flash.FirmwareImage.require;

/** 只读一次用户选中的文档。后续校验、确认和重试均使用同一份应用私有副本。 */
final class LocalFirmware {
    final String name, sha256;

    private LocalFirmware(String name, String sha256) {
        this.name = name;
        this.sha256 = sha256;
    }

    static LocalFirmware read(ContentResolver resolver, Uri uri, File destination, EspFlasher.Progress progress)
            throws IOException {
        require(uri != null && ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()), "请通过系统文件选择器选择完整 BIN");
        String name = "";
        long size = -1;
        String[] columns = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        try (Cursor c = resolver.query(uri, columns, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int s = c.getColumnIndex(OpenableColumns.SIZE);
                if (n >= 0 && !c.isNull(n)) name = displayName(c.getString(n));
                if (s >= 0 && !c.isNull(s)) size = c.getLong(s);
            }
        } catch (RuntimeException ignored) { /* 文件提供方可以不返回元数据。 */ }

        // 文件提供方的异常可能包含私有路径或 URI。
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException();
            return new LocalFirmware(name, copy(in, size, destination, progress));
        } catch (InvalidSize e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new IOException("读取固件失败，请检查文件访问权限和剩余空间");
        }
    }

    static String displayName(String value) {
        int start = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\')) + 1;
        String name = value.substring(start).replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", "").trim();
        return name.length() <= 120 ? name : name.substring(0, 90) + "…" + name.substring(name.length() - 24);
    }

    private static final class InvalidSize extends IOException {
        InvalidSize(String message) { super(message); }
    }

    static String copy(InputStream in, long expected, File destination, EspFlasher.Progress progress) throws IOException {
        if (expected > FirmwareImage.MAX_SIZE) throw new InvalidSize("固件不能超过 128 MiB");
        MessageDigest sha = FirmwareImage.digest("SHA-256");
        byte[] buffer = new byte[32768];
        int total = 0, shown = -1;
        try (OutputStream out = new FileOutputStream(destination)) {
            for (int n; (n = in.read(buffer)) != -1;) {
                EspFlasher.interrupted();
                if (n <= 0) throw new IOException();
                if (n > FirmwareImage.MAX_SIZE - total) throw new InvalidSize("固件不能超过 128 MiB");
                total += n;
                if (expected >= 0 && total > expected) throw new InvalidSize("文件大小已变化，请重新选择");
                out.write(buffer, 0, n);
                sha.update(buffer, 0, n);
                int percent = expected > 0 ? (int) (100L * total / expected) : -1;
                if (percent != shown) progress.update("读取本地固件", percent);
                shown = percent;
            }
        }
        if (total == 0 || (expected >= 0 && total != expected)) throw new InvalidSize("固件为空或读取不完整");
        StringBuilder hex = new StringBuilder(64);
        for (byte b : sha.digest()) hex.append(String.format(Locale.ROOT, "%02x", b));
        return hex.toString();
    }
}
