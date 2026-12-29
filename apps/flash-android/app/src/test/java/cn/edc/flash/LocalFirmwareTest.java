package cn.edc.flash;

import android.content.ContentResolver;
import android.net.Uri;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.*;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public final class LocalFirmwareTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    private final EspFlasher.Progress noop = (stage, percent) -> {};

    @Test public void readsOnceAndFingerprintsTheExactBytesEvenWithoutSize() throws Exception {
        byte[] bytes = {'a', 'b', 'c'};
        for (long size : new long[]{-1, bytes.length}) {
            List<Integer> updates = new ArrayList<>();
            File file = temp.newFile();
            String hash = LocalFirmware.copy(new ByteArrayInputStream(bytes), size, file,
                    (stage, percent) -> updates.add(percent));
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash);
            assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
            if (size < 0) assertTrue(updates.isEmpty());
            else assertEquals(Integer.valueOf(100), updates.get(updates.size() - 1));
        }
    }

    @Test public void rejectsEmptyTruncatedGrowingAndOversizeFiles() throws Exception {
        for (int length : new int[]{0, 1, 3}) {
            assertThrows(IOException.class, () -> LocalFirmware.copy(
                    new ByteArrayInputStream(new byte[length]), 2, temp.newFile(), noop));
        }
        InputStream in = mock(InputStream.class);
        assertThrows(IOException.class, () -> LocalFirmware.copy(
                in, FirmwareImage.MAX_SIZE + 1L, temp.newFile(), noop));
        verifyNoInteractions(in);
    }

    @Test public void rejectsNonContentUrisAndRedactsProviderErrors() throws Exception {
        ContentResolver resolver = mock(ContentResolver.class);
        Uri uri = mock(Uri.class);
        when(uri.getScheme()).thenReturn("file");
        assertThrows(IOException.class, () -> LocalFirmware.read(resolver, uri, temp.newFile(), noop));
        verifyNoInteractions(resolver);
        when(uri.getScheme()).thenReturn("content");
        when(resolver.openInputStream(uri)).thenThrow(new SecurityException("content://private/document"));
        IOException error = assertThrows(IOException.class, () -> LocalFirmware.read(resolver, uri, temp.newFile(), noop));
        assertFalse(error.getMessage().contains("private"));
    }

    @Test public void neverTreatsProviderNameAsAPathOrAllowsControlCharacters() {
        assertEquals("Book.bin", LocalFirmware.displayName("../hidden\\Bo\u202eok\n.bin"));
        assertTrue(LocalFirmware.displayName("X".repeat(150) + ".bin").endsWith(".bin"));
        assertTrue(LocalFirmware.displayName("X".repeat(150)).length() <= 120);
    }
}
