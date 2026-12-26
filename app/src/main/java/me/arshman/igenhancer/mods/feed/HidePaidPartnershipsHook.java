package me.arshman.igenhancer.mods.feed;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.utils.core.DexKitCache;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureStatusTracker;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Hides Branded Content & Paid Partnership posts across Instagram Home Feed and Reels/Clips.
 *
 * Uses verified IG v457+ com.instagram.feed.media.Media getters resolved dynamically via DexKit:
 *  - is_paid_partnership () -> Boolean
 *  - sponsor_tags () -> List
 *  - branded_content_project_metadata () -> BrandedContentProjectMetadataIntf
 *  - branded_content_ads_boost_post_tokens () -> List
 */
public class HidePaidPartnershipsHook {

    private static final String MEDIA_CLASS = "com.instagram.feed.media.Media";
    private static final String CACHE_KEY_FEED_PARSER = "FeedItemParserClass";
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();

    private static volatile boolean sMediaGettersResolved = false;
    private static volatile Class<?> sMediaClassRef = null;
    private static volatile Method sIsPaidPartnershipMethod = null;
    private static volatile Method sSponsorTagsMethod = null;
    private static volatile Method sBrandedProjectMethod = null;
    private static volatile Method sBrandedBoostTokensMethod = null;

    public void install(DexKitBridge bridge, ClassLoader classLoader) {
        if (!FeatureFlags.hidePaidPartnerships) return;
        if (bridge == null || classLoader == null) return;

        resolveMediaGetters(bridge, classLoader);
        if (!hasAnyDetector()) {
            ModuleLog.line("(InstaEclipse | HidePaidPartnerships): ❌ Could not resolve Media paid-partnership getters");
            FeatureStatusTracker.setBroken("HidePaidPartnerships");
            return;
        }

        int feedHooks = installFeedItemFilter(bridge, classLoader);
        int clipsHooks = installClipsFilter(bridge, classLoader);

        if (feedHooks > 0 || clipsHooks > 0) {
            FeatureStatusTracker.setHooked("HidePaidPartnerships");
            ModuleLog.line("(InstaEclipse | HidePaidPartnerships): ✅ Hooked feed=" + feedHooks + " clips=" + clipsHooks);
        } else {
            FeatureStatusTracker.setBroken("HidePaidPartnerships");
            ModuleLog.line("(InstaEclipse | HidePaidPartnerships): ❌ No feed or clips targets hooked");
        }
    }

    private static boolean hasAnyDetector() {
        return sIsPaidPartnershipMethod != null
                || sSponsorTagsMethod != null
                || sBrandedProjectMethod != null
                || sBrandedBoostTokensMethod != null;
    }

    private static void resolveMediaGetters(DexKitBridge bridge, ClassLoader classLoader) {
        if (sMediaGettersResolved && hasAnyDetector()) return;
        sMediaClassRef = XposedHelpers.findClassIfExists(MEDIA_CLASS, classLoader);
        if (sMediaClassRef == null) return;

        sIsPaidPartnershipMethod = findZeroArgMediaGetter(bridge, classLoader, "is_paid_partnership", Boolean.class);
        sSponsorTagsMethod = findZeroArgMediaGetter(bridge, classLoader, "sponsor_tags", List.class);
        sBrandedProjectMethod = findZeroArgMediaGetter(bridge, classLoader, "branded_content_project_metadata", null);
        sBrandedBoostTokensMethod = findZeroArgMediaGetter(bridge, classLoader, "branded_content_ads_boost_post_tokens", List.class);

        sMediaGettersResolved = true;
        ModuleLog.line("(InstaEclipse | HidePaidPartnerships): Media getters resolved:"
                + " paid=" + (sIsPaidPartnershipMethod != null ? sIsPaidPartnershipMethod.getName() : "none")
                + " sponsor=" + (sSponsorTagsMethod != null ? sSponsorTagsMethod.getName() : "none")
                + " project=" + (sBrandedProjectMethod != null ? sBrandedProjectMethod.getName() : "none")
                + " boost=" + (sBrandedBoostTokensMethod != null ? sBrandedBoostTokensMethod.getName() : "none"));
    }

    private static Method findZeroArgMediaGetter(DexKitBridge bridge, ClassLoader classLoader,
                                                 String stringAnchor, Class<?> expectedReturnType) {
        try {
            List<MethodData> found = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create()
                            .declaredClass(MEDIA_CLASS)
                            .usingStrings(stringAnchor)
                            .paramCount(0)));
            for (MethodData md : found) {
                try {
                    if ("<clinit>".equals(md.getName()) || "<init>".equals(md.getName())) continue;
                    Method m = md.getMethodInstance(classLoader);
                    if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() == void.class) continue;
                    if (expectedReturnType != null && !expectedReturnType.isAssignableFrom(m.getReturnType())) {
                        continue;
                    }
                    m.setAccessible(true);
                    return m;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** Pure helper for unit testing and runtime evaluation of paid-partnership metadata signals. */
    public static boolean isPaidPartnershipSignals(Boolean isPaidPartnership,
                                                   Collection<?> sponsorTags,
                                                   Object brandedProjectMetadata,
                                                   Collection<?> brandedBoostTokens) {
        if (Boolean.TRUE.equals(isPaidPartnership)) return true;
        if (sponsorTags != null && !sponsorTags.isEmpty()) return true;
        if (brandedProjectMetadata != null) return true;
        return brandedBoostTokens != null && !brandedBoostTokens.isEmpty();
    }

    public static boolean isPaidPartnershipMedia(Object media) {
        if (media == null) return false;
        if (sMediaClassRef != null && !sMediaClassRef.isInstance(media)) return false;
        try {
            Boolean isPaid = null;
            if (sIsPaidPartnershipMethod != null) {
                Object v = sIsPaidPartnershipMethod.invoke(media);
                if (v instanceof Boolean b) isPaid = b;
            }
            Collection<?> sponsors = null;
            if (isPaid != Boolean.TRUE && sSponsorTagsMethod != null) {
                Object v = sSponsorTagsMethod.invoke(media);
                if (v instanceof Collection<?> c) sponsors = c;
            }
            Object project = null;
            if (isPaid != Boolean.TRUE && (sponsors == null || sponsors.isEmpty()) && sBrandedProjectMethod != null) {
                project = sBrandedProjectMethod.invoke(media);
            }
            Collection<?> boostTokens = null;
            if (isPaid != Boolean.TRUE && (sponsors == null || sponsors.isEmpty())
                    && project == null && sBrandedBoostTokensMethod != null) {
                Object v = sBrandedBoostTokensMethod.invoke(media);
                if (v instanceof Collection<?> c) boostTokens = c;
            }
            return isPaidPartnershipSignals(isPaid, sponsors, project, boostTokens);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private int installFeedItemFilter(DexKitBridge bridge, ClassLoader classLoader) {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!FeatureFlags.hidePaidPartnerships) return;
                Object result = param.getResult();
                if (result == null) return;
                Object media = extractMediaField(result);
                if (media != null && isPaidPartnershipMedia(media)) {
                    param.setResult(null);
                }
            }
        };

        String targetClass = null;
        if (DexKitCache.isCacheValid()) {
            targetClass = DexKitCache.loadString(CACHE_KEY_FEED_PARSER);
        }
        if (targetClass == null) {
            try {
                List<MethodData> methods = bridge.findMethod(FindMethod.create().matcher(
                        MethodMatcher.create().usingStrings("clips_netego", "suggested_users", "Unknown FeedItem Type")));
                if (methods.isEmpty()) {
                    methods = bridge.findMethod(FindMethod.create().matcher(
                            MethodMatcher.create().usingStrings("clips_netego", "media_or_ad")));
                }
                if (!methods.isEmpty()) {
                    targetClass = methods.get(0).getClassName();
                    DexKitCache.saveString(CACHE_KEY_FEED_PARSER, targetClass);
                }
            } catch (Throwable ignored) {}
        }
        if (targetClass == null) return 0;

        int hooked = 0;
        try {
            Class<?> clazz = Class.forName(targetClass, false, classLoader);
            for (Method m : clazz.getDeclaredMethods()) {
                if (!m.isBridge()) continue;
                String sig = targetClass + "." + m.getName() + ":" + m.getParameterCount() + ":hide_paid_feed";
                if (HOOKED_SIGS.add(sig)) {
                    XposedBridge.hookMethod(m, hook);
                }
                hooked++;
            }
        } catch (Throwable ignored) {}
        return hooked;
    }

    private int installClipsFilter(DexKitBridge bridge, ClassLoader classLoader) {
        int hooked = 0;
        try {
            List<MethodData> parsers = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("clips_items")));
            for (MethodData md : parsers) {
                if (hooked >= 12) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (m.getReturnType().isPrimitive() || m.getReturnType() == void.class) continue;
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":hide_paid_clips";
                    if (!HOOKED_SIGS.add(sig)) {
                        hooked++;
                        continue;
                    }
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.hidePaidPartnerships) return;
                            Object resp = param.getResult();
                            if (resp == null) return;
                            if (resp instanceof List<?> list) {
                                List<?> filtered = filterPaidPartnershipList(list);
                                if (filtered != list) param.setResult(filtered);
                                return;
                            }
                            for (Field f : resp.getClass().getDeclaredFields()) {
                                if (Modifier.isStatic(f.getModifiers()) || !List.class.isAssignableFrom(f.getType())) continue;
                                try {
                                    f.setAccessible(true);
                                    Object val = f.get(resp);
                                    if (val instanceof List<?> list && list.size() > 1) {
                                        List<?> filtered = filterPaidPartnershipList(list);
                                        if (filtered != list) {
                                            f.set(resp, filtered);
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }

            List<MethodData> clipsLists = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("clips_feed_items")));
            for (MethodData md : clipsLists) {
                if (hooked >= 18) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":hide_paid_clips_list";
                    if (!HOOKED_SIGS.add(sig)) {
                        hooked++;
                        continue;
                    }
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.hidePaidPartnerships) return;
                            if (param.getResult() instanceof List<?> list && list.size() > 1) {
                                List<?> filtered = filterPaidPartnershipList(list);
                                if (filtered != list) param.setResult(filtered);
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return hooked;
    }

    private static List<?> filterPaidPartnershipList(List<?> list) {
        if (list == null || list.isEmpty()) return list;
        List<Object> kept = new ArrayList<>(list.size());
        boolean changed = false;
        for (Object item : list) {
            Object media = extractMediaField(item);
            if (media != null && isPaidPartnershipMedia(media)) {
                changed = true;
                continue;
            }
            kept.add(item);
        }
        return (changed && !kept.isEmpty()) ? kept : list;
    }

    private static Object extractMediaField(Object obj) {
        if (obj == null) return null;
        if (sMediaClassRef != null && sMediaClassRef.isInstance(obj)) return obj;
        Class<?> cls = obj.getClass();
        int checked = 0;
        while (cls != null && cls != Object.class && checked < 18) {
            for (Field f : cls.getDeclaredFields()) {
                if (checked++ >= 18 || Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                if ((sMediaClassRef != null && f.getType() == sMediaClassRef)
                        || "Media".equals(f.getType().getSimpleName())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(obj);
                        if (v != null) return v;
                    } catch (Throwable ignored) {}
                }
            }
            cls = cls.getSuperclass();
        }
        return null;
    }
}
