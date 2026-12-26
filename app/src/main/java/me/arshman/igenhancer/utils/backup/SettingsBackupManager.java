package me.arshman.igenhancer.utils.backup;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import me.arshman.igenhancer.utils.feature.FeatureFlags;

public class SettingsBackupManager {

    private static final int VERSION = 2;

    /** Serialises every public non-final FeatureFlag into a versioned JSON string. */
    public static String toJson() throws JSONException {
        JSONObject s = new JSONObject();

        for (Field field : FeatureFlags.class.getDeclaredFields()) {
            int mod = field.getModifiers();
            if (!Modifier.isPublic(mod) || !Modifier.isStatic(mod) || Modifier.isFinal(mod)) {
                continue;
            }
            try {
                String name = field.getName();
                Class<?> type = field.getType();
                if (type == boolean.class) {
                    s.put(name, field.getBoolean(null));
                } else if (type == int.class) {
                    s.put(name, field.getInt(null));
                } else if (type == float.class) {
                    s.put(name, (double) field.getFloat(null));
                } else if (type == double.class) {
                    s.put(name, String.valueOf(field.getDouble(null)));
                } else if (type == String.class) {
                    Object val = field.get(null);
                    s.put(name, val != null ? (String) val : "");
                }
            } catch (IllegalAccessException ignored) {}
        }

        JSONObject root = new JSONObject();
        root.put("version", VERSION);
        root.put("settings", s);
        return root.toString(2);
    }

    /**
     * Applies a backup JSON string to the in-memory FeatureFlags.
     * Supports both the versioned {"version":N,"settings":{...}} format (v1 & v2)
     * and a flat {key:value} format for forward-compatibility.
     * Unknown keys are silently ignored so older backups work on newer builds.
     */
    public static void fromJson(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        JSONObject s = root.has("settings") ? root.getJSONObject("settings") : root;

        for (Field field : FeatureFlags.class.getDeclaredFields()) {
            int mod = field.getModifiers();
            if (!Modifier.isPublic(mod) || !Modifier.isStatic(mod) || Modifier.isFinal(mod)) {
                continue;
            }
            String name = field.getName();
            if (!s.has(name) || s.isNull(name)) continue;

            try {
                Object raw = s.get(name);
                Class<?> type = field.getType();
                if (type == boolean.class) {
                    if (raw instanceof Boolean) {
                        field.setBoolean(null, (Boolean) raw);
                    } else if (raw instanceof String) {
                        field.setBoolean(null, Boolean.parseBoolean((String) raw));
                    }
                } else if (type == int.class) {
                    if (raw instanceof Number) {
                        field.setInt(null, ((Number) raw).intValue());
                    } else if (raw instanceof String) {
                        field.setInt(null, Integer.parseInt((String) raw));
                    }
                } else if (type == float.class) {
                    if (raw instanceof Number) {
                        field.setFloat(null, ((Number) raw).floatValue());
                    } else if (raw instanceof String) {
                        field.setFloat(null, Float.parseFloat((String) raw));
                    }
                } else if (type == double.class) {
                    field.setDouble(null, parseDouble(raw, field.getDouble(null)));
                } else if (type == String.class) {
                    field.set(null, String.valueOf(raw));
                }
            } catch (Throwable ignored) {}
        }
    }

    private static double parseDouble(Object raw, double fallback) {
        if (raw instanceof Number) return ((Number) raw).doubleValue();
        if (raw instanceof String) {
            try {
                return Double.parseDouble((String) raw);
            } catch (Throwable ignored) {}
        }
        return fallback;
    }
}
