package me.arshman.igenhancer.utils.core;

import android.content.Context;
import android.content.SharedPreferences;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureManager;

public class SettingsManager {
    private static final String PREF_NAME = "instaeclipse_prefs";
    private static SharedPreferences prefs;

    public static void init(Context context) {
        if (prefs == null) {
            prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        }
    }

    public static void saveAllFlags() {
        if (prefs == null) return;
        SharedPreferences.Editor editor = prefs.edit();
        try {
            for (Field field : FeatureFlags.class.getDeclaredFields()) {
                int mod = field.getModifiers();
                if (!Modifier.isPublic(mod) || !Modifier.isStatic(mod) || Modifier.isFinal(mod)) {
                    continue;
                }
                String name = field.getName();
                Class<?> type = field.getType();
                if (type == boolean.class) {
                    editor.putBoolean(name, field.getBoolean(null));
                } else if (type == int.class) {
                    editor.putInt(name, field.getInt(null));
                } else if (type == float.class) {
                    editor.putFloat(name, field.getFloat(null));
                } else if (type == double.class) {
                    editor.putString(name, String.valueOf(field.getDouble(null)));
                } else if (type == String.class) {
                    Object val = field.get(null);
                    editor.putString(name, val != null ? (String) val : "");
                }
            }
        } catch (Throwable ignored) {
        }
        editor.putLong("_ie_sync_ts", System.currentTimeMillis());
        editor.apply();
        FeatureManager.refreshFeatureStatus();
    }

    public static void loadAllFlags(Context context) {
        if (prefs == null) {
            prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        }
        try {
            for (Field field : FeatureFlags.class.getDeclaredFields()) {
                int mod = field.getModifiers();
                if (!Modifier.isPublic(mod) || !Modifier.isStatic(mod) || Modifier.isFinal(mod)) {
                    continue;
                }
                String name = field.getName();
                if (!prefs.contains(name)) continue;

                Class<?> type = field.getType();
                if (type == boolean.class) {
                    boolean defVal = field.getBoolean(null);
                    field.setBoolean(null, prefs.getBoolean(name, defVal));
                } else if (type == int.class) {
                    int defVal = field.getInt(null);
                    try {
                        field.setInt(null, prefs.getInt(name, defVal));
                    } catch (ClassCastException e) {
                        field.setInt(null, Integer.parseInt(prefs.getString(name, String.valueOf(defVal))));
                    }
                } else if (type == float.class) {
                    float defVal = field.getFloat(null);
                    try {
                        field.setFloat(null, prefs.getFloat(name, defVal));
                    } catch (ClassCastException e) {
                        field.setFloat(null, Float.parseFloat(prefs.getString(name, String.valueOf(defVal))));
                    }
                } else if (type == double.class) {
                    double defVal = field.getDouble(null);
                    field.setDouble(null, readDoublePref(prefs, name, defVal));
                } else if (type == String.class) {
                    String defVal = (String) field.get(null);
                    field.set(null, prefs.getString(name, defVal != null ? defVal : ""));
                }
            }
        } catch (Throwable ignored) {
        }
        FeatureManager.refreshFeatureStatus();
    }

    private static double readDoublePref(SharedPreferences p, String key, double fallback) {
        try {
            return Double.parseDouble(p.getString(key, String.valueOf(fallback)));
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
