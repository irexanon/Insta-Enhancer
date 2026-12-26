package me.arshman.igenhancer.utils.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class PrefsSyncProviderTest {

    private Context context;
    private PrefsSyncProvider provider;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        provider = Robolectric.setupContentProvider(PrefsSyncProvider.class, CommonUtils.PREFS_SYNC_AUTHORITY);
    }

    @Test
    public void callGetAll_returnsCachedPrefsAndAssetMetadata() throws Exception {
        SharedPreferences cache = context.getSharedPreferences("instaeclipse_cache", Context.MODE_PRIVATE);
        long syncTs = 1765432100000L;
        cache.edit()
                .clear()
                .putBoolean("isAdBlockEnabled", true)
                .putInt("forceReelQuality", 1080)
                .putFloat("fontScale", 1.25f)
                .putString("customShareDomain", "vxinstagram.com")
                .putLong(PrefsSyncProvider.KEY_SYNC_TS, syncTs)
                .commit();

        byte[] fontBytes = "FAKE_TTF_FONT_DATA".getBytes(StandardCharsets.UTF_8);
        File fontFile = new File(context.getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_FONT);
        try (FileOutputStream fos = new FileOutputStream(fontFile)) {
            fos.write(fontBytes);
        }

        File emojiFile = new File(context.getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_EMOJI);
        if (emojiFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            emojiFile.delete();
        }

        Uri authorityUri = Uri.parse("content://" + CommonUtils.PREFS_SYNC_AUTHORITY);
        Bundle result = context.getContentResolver().call(authorityUri, PrefsSyncProvider.METHOD_GET_ALL, null, null);
        assertNotNull(result);
        assertEquals(syncTs, result.getLong(PrefsSyncProvider.KEY_SYNC_TS));
        assertTrue(result.getBoolean(PrefsSyncProvider.KEY_HAS_CUSTOM_FONT));
        assertEquals(fontBytes.length, result.getLong("custom_font_size"));
        assertFalse(result.getBoolean(PrefsSyncProvider.KEY_HAS_CUSTOM_EMOJI));
        assertEquals(0L, result.getLong("custom_emoji_size"));

        Bundle values = result.getBundle(PrefsSyncProvider.KEY_VALUES);
        assertNotNull(values);
        assertTrue(values.getBoolean("isAdBlockEnabled"));
        assertEquals(1080, values.getInt("forceReelQuality"));
        assertEquals(1.25f, values.getFloat("fontScale"), 0.001f);
        assertEquals("vxinstagram.com", values.getString("customShareDomain"));

        assertNull(provider.call("unknown_method", null, null));
    }

    @Test
    public void openFile_streamsFontAndEmojiAndRejectsWrites() throws Exception {
        byte[] fontBytes = new byte[]{0x00, 0x01, 0x00, 0x00, 0x41, 0x42, 0x43};
        byte[] emojiBytes = new byte[]{0x4F, 0x54, 0x54, 0x4F, 0x11, 0x22};

        File fontFile = new File(context.getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_FONT);
        try (FileOutputStream fos = new FileOutputStream(fontFile)) {
            fos.write(fontBytes);
        }
        File emojiFile = new File(context.getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_EMOJI);
        try (FileOutputStream fos = new FileOutputStream(emojiFile)) {
            fos.write(emojiBytes);
        }

        Uri fontUri = Uri.parse("content://" + CommonUtils.PREFS_SYNC_AUTHORITY + PrefsSyncProvider.PATH_CUSTOM_FONT);
        try (InputStream in = context.getContentResolver().openInputStream(fontUri)) {
            assertNotNull(in);
            assertArrayEquals(fontBytes, readAll(in));
        }

        Uri emojiUri = Uri.parse("content://" + CommonUtils.PREFS_SYNC_AUTHORITY + PrefsSyncProvider.PATH_CUSTOM_EMOJI);
        try (InputStream in = context.getContentResolver().openInputStream(emojiUri)) {
            assertNotNull(in);
            assertArrayEquals(emojiBytes, readAll(in));
        }

        boolean blockedWrite = false;
        try (ParcelFileDescriptor ignored = provider.openFile(fontUri, "w")) {
            // expected SecurityException
        } catch (SecurityException expected) {
            blockedWrite = true;
        }
        assertTrue("Expected SecurityException for write mode", blockedWrite);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[256];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
