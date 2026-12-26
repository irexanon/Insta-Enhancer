package me.arshman.igenhancer.utils.core;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Map;

/**
 * Exported read-only ContentProvider that exposes the companion app's
 * {@code instaeclipse_cache} preferences bundle and user-picked custom font/emoji
 * files to Instagram's process on cold start and live sync (working reliably across
 * Android 11+ SELinux/LSPatch setups where XSharedPreferences is unavailable).
 */
public class PrefsSyncProvider extends ContentProvider {

    public static final String METHOD_GET_ALL = "get_all";
    public static final String KEY_VALUES = "values";
    public static final String KEY_SYNC_TS = "_ie_sync_ts";
    public static final String KEY_HAS_CUSTOM_FONT = "has_custom_font";
    public static final String KEY_HAS_CUSTOM_EMOJI = "has_custom_emoji";
    public static final String PATH_CUSTOM_FONT = "/custom_font";
    public static final String PATH_CUSTOM_EMOJI = "/custom_emoji";
    public static final String FILE_CUSTOM_FONT = "ie_custom_font.ttf";
    public static final String FILE_CUSTOM_EMOJI = "ie_custom_emoji.ttf";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context ctx = getContext();
        if (ctx == null || !METHOD_GET_ALL.equals(method)) {
            return null;
        }
        SharedPreferences cache = ctx.getSharedPreferences("instaeclipse_cache", Context.MODE_PRIVATE);
        Map<String, ?> all = cache.getAll();

        Bundle values = new Bundle();
        long syncTs = 0L;
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (key == null || val == null) continue;
            if (KEY_SYNC_TS.equals(key) && val instanceof Number) {
                syncTs = ((Number) val).longValue();
                continue;
            }
            if (val instanceof Boolean) {
                values.putBoolean(key, (Boolean) val);
            } else if (val instanceof Integer) {
                values.putInt(key, (Integer) val);
            } else if (val instanceof Float) {
                values.putFloat(key, (Float) val);
            } else if (val instanceof Long) {
                values.putLong(key, (Long) val);
            } else if (val instanceof String) {
                values.putString(key, (String) val);
            }
        }

        Bundle out = new Bundle();
        out.putBundle(KEY_VALUES, values);
        out.putLong(KEY_SYNC_TS, syncTs);

        File fontFile = new File(ctx.getFilesDir(), FILE_CUSTOM_FONT);
        File emojiFile = new File(ctx.getFilesDir(), FILE_CUSTOM_EMOJI);
        out.putBoolean(KEY_HAS_CUSTOM_FONT, fontFile.isFile() && fontFile.length() > 0L);
        out.putLong("custom_font_size", fontFile.isFile() ? fontFile.length() : 0L);
        out.putBoolean(KEY_HAS_CUSTOM_EMOJI, emojiFile.isFile() && emojiFile.length() > 0L);
        out.putLong("custom_emoji_size", emojiFile.isFile() ? emojiFile.length() : 0L);
        return out;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && (mode.contains("w") || mode.contains("t") || mode.contains("a"))) {
            throw new SecurityException("PrefsSyncProvider is read-only");
        }
        Context ctx = getContext();
        if (ctx == null || uri == null) {
            throw new FileNotFoundException("Unavailable context or uri");
        }
        String path = uri.getPath();
        File target;
        if (PATH_CUSTOM_FONT.equals(path)) {
            target = new File(ctx.getFilesDir(), FILE_CUSTOM_FONT);
        } else if (PATH_CUSTOM_EMOJI.equals(path)) {
            target = new File(ctx.getFilesDir(), FILE_CUSTOM_EMOJI);
        } else {
            throw new FileNotFoundException("Unknown asset path: " + path);
        }
        if (!target.exists() || !target.isFile() || target.length() <= 0L) {
            throw new FileNotFoundException("Asset does not exist: " + path);
        }
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return "application/octet-stream";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
