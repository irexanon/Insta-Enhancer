package me.arshman.igenhancer.mods.rex;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * Pure Java reflection helper for extracting numeric Direct thread IDs from
 * Instagram DirectThreadKey / wrapper objects without requiring Xposed runtime classes.
 */
public final class RexThreadKeyUtils {

    private RexThreadKeyUtils() {}

    public static String extractThreadId(Object dtk) {
        if (dtk == null) return null;
        if (dtk instanceof String s) return s;
        if (dtk instanceof Number n) {
            long l = n.longValue();
            return l >= 100_000L ? String.valueOf(l) : null;
        }
        String numericBest = null;
        String firstAny = null;
        try {
            for (Class<?> c = dtk.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(dtk);
                    if (v instanceof String s && !s.isEmpty()) {
                        if (firstAny == null) firstAny = s;
                        if (s.matches("\\d{6,64}") && (numericBest == null || s.length() > numericBest.length())) {
                            numericBest = s;
                        }
                    } else if ((f.getType() == long.class || f.getType() == Long.class) && v instanceof Long l && l >= 100_000L) {
                        String ls = String.valueOf(l);
                        if (numericBest == null || ls.length() > numericBest.length()) {
                            numericBest = ls;
                        }
                    } else if (v != null && isWrapperInspectable(v.getClass().getName(), dtk.getClass().getName())) {
                        for (Field nf : v.getClass().getDeclaredFields()) {
                            if (Modifier.isStatic(nf.getModifiers())) continue;
                            nf.setAccessible(true);
                            Object nv = nf.get(v);
                            if (nv instanceof String ns && ns.matches("\\d{6,64}")) {
                                if (numericBest == null || ns.length() > numericBest.length()) numericBest = ns;
                            } else if (nv instanceof Long nl && nl >= 100_000L) {
                                String nls = String.valueOf(nl);
                                if (numericBest == null || nls.length() > numericBest.length()) numericBest = nls;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return numericBest != null ? numericBest : firstAny;
    }

    private static boolean isWrapperInspectable(String valueClass, String ownerClass) {
        if (valueClass == null) return false;
        boolean igVal = valueClass.startsWith("X.") || valueClass.startsWith("com.instagram.")
                || valueClass.startsWith("instagram.") || valueClass.startsWith("com.meta.")
                || valueClass.startsWith("com.facebook.");
        return igVal && (valueClass.contains("DirectThreadKey") || (ownerClass != null && ownerClass.startsWith("X.")));
    }
}
