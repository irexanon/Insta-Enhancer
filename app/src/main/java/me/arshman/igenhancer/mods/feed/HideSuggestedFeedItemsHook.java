package me.arshman.igenhancer.mods.feed;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import me.arshman.igenhancer.utils.core.DexKitCache;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureStatusTracker;
import me.arshman.igenhancer.utils.log.ModuleLog;

public class HideSuggestedFeedItemsHook {

    private static final String CACHE_KEY_PARSER = "FeedItemParserClass";
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();

    public void install(DexKitBridge bridge, ClassLoader classLoader) {
        XC_MethodHook filterHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                boolean wantDisableFeed = FeatureFlags.disableFeed;
                boolean wantHideSuggestions = FeatureFlags.hideSuggestionsInFeed || FeatureFlags.hideSuggestedForYouInFeed;
                boolean wantHideThreads = FeatureFlags.hideThreadsSuggestions;
                if (!wantDisableFeed && !wantHideSuggestions && !wantHideThreads) return;

                Object result = param.getResult();
                if (result == null) return;

                // Full Disable Feed: drop every parsed FeedItem (both network AND cold-start disk cache)
                // so Home Feed stays completely blank instead of showing cached posts.
                if (wantDisableFeed) {
                    param.setResult(null);
                    return;
                }

                // Inspect the parsed FeedItem union (LX/02gI; on IG v457).
                // IMPORTANT: Never drop unknown non-Media units (such as end_of_feed_demarcator,
                // feed group containers, or headers) — dropping demarcators causes the entire
                // feed below them to disappear! Only drop explicitly identified Threads or
                // Netego/Suggestion units.
                boolean hasMedia = false;
                boolean isThreadsUnit = false;
                boolean isSuggestionNetegoUnit = false;
                boolean isDemarcatorOrContainer = false;

                for (Field f : result.getClass().getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                    String typeName = f.getType().getSimpleName();
                    try {
                        f.setAccessible(true);
                        Object val = f.get(result);
                        if (val == null) continue;

                        if (typeName.equals("Media") || val.getClass().getName().equals("com.instagram.feed.media.Media")) {
                            hasMedia = true;
                            break;
                        }
                        if (typeName.contains("Threads") || typeName.startsWith("TextApp")
                                || typeName.startsWith("XDTTextApp") || typeName.equals("Thread")) {
                            isThreadsUnit = true;
                        } else if (typeName.contains("ClipsNetego")
                                || typeName.contains("QPNativeNetego")
                                || typeName.contains("Ad4ad")
                                || typeName.contains("HatchImmersiveInFeedUnit")
                                || typeName.contains("GIXUClientData")
                                || typeName.contains("SuggestedUser")
                                || typeName.contains("Netego")) {
                            isSuggestionNetegoUnit = true;
                        } else if (val instanceof Enum<?>) {
                            String enumStr = val.toString().toUpperCase(java.util.Locale.US);
                            if (enumStr.contains("DEMARCATOR") || enumStr.contains("END_OF_FEED")
                                    || enumStr.contains("MEDIA") || enumStr.contains("HEADER")) {
                                isDemarcatorOrContainer = true;
                            } else if (enumStr.contains("THREADS") || enumStr.contains("TEXT_APP")) {
                                isThreadsUnit = true;
                            } else if (enumStr.contains("SUGGESTED_USERS")
                                    || enumStr.contains("CLIPS_NETEGO")
                                    || enumStr.contains("STORIES_NETEGO")
                                    || enumStr.contains("BLOKS_NETEGO")
                                    || enumStr.contains("AD4AD")
                                    || enumStr.contains("NETEGO")
                                    || enumStr.contains("IN_FEED_SURVEY")
                                    || enumStr.contains("FOLLOW_CHAIN")
                                    || enumStr.contains("PYMK")) {
                                isSuggestionNetegoUnit = true;
                            }
                        }
                    } catch (Throwable ignored) {}
                }

                if (hasMedia || isDemarcatorOrContainer) return; // real post or feed demarcator — never hide

                if (isThreadsUnit && wantHideThreads) {
                    param.setResult(null);
                    return;
                }
                if (isSuggestionNetegoUnit && wantHideSuggestions) {
                    param.setResult(null);
                }
            }
        };

        if (DexKitCache.isCacheValid()) {
            String cached = DexKitCache.loadString(CACHE_KEY_PARSER);
            if (cached != null) {
                try {
                    hookBridgeMethod(cached, classLoader, filterHook);
                    markHookedForEnabledFlags();
                    return;
                } catch (Throwable t) {
                    ModuleLog.line("(InstaEclipse | HideSuggested): ⚠️ Cache hook failed: " + t.getMessage());
                }
            }
        }

        try {
            List<MethodData> methods = bridge.findMethod(
                    FindMethod.create().matcher(
                            MethodMatcher.create().usingStrings(
                                    "clips_netego", "suggested_users", "Unknown FeedItem Type"
                            )
                    )
            );

            if (methods.isEmpty()) {
                methods = bridge.findMethod(
                        FindMethod.create().matcher(
                                MethodMatcher.create().usingStrings("clips_netego", "media_or_ad")
                        )
                );
            }

            if (methods.isEmpty()) {
                methods = bridge.findMethod(
                        FindMethod.create().matcher(
                                MethodMatcher.create().usingStrings("clips_netego", "stories_netego", "bloks_netego")
                        )
                );
            }

            if (methods.isEmpty()) {
                ModuleLog.line("(InstaEclipse | HideSuggested): ❌ FeedItem parser not found.");
                return;
            }

            String targetClass = methods.get(0).getClassName();
            DexKitCache.saveString(CACHE_KEY_PARSER, targetClass);
            hookBridgeMethod(targetClass, classLoader, filterHook);
            markHookedForEnabledFlags();
            ModuleLog.line("(InstaEclipse | HideSuggested): ✅ Hooked: " + targetClass);

        } catch (Throwable t) {
            ModuleLog.line("(InstaEclipse | HideSuggested): ❌ Exception: " + t.getMessage());
        }
    }

    private void hookBridgeMethod(String className, ClassLoader classLoader, XC_MethodHook hook)
            throws ClassNotFoundException {
        Class<?> clazz = Class.forName(className, false, classLoader);
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.isBridge()) {
                String sig = className + "." + m.getName() + ":" + m.getParameterTypes().length + ":hide_suggested";
                if (HOOKED_SIGS.add(sig)) {
                    XposedBridge.hookMethod(m, hook);
                }
            }
        }
    }

    // Mark the feature(s) as hooked as soon as the filter is successfully attached, rather
    // than waiting for a matching feed item to actually be filtered at runtime. The status
    // toast is built ~1.5s after the main activity's onCreate — whether a suggestion/Threads
    // unit has scrolled into the feed by then is essentially random, so gating the status on
    // that produced a false ❌ even when the hook was installed and working correctly.
    private void markHookedForEnabledFlags() {
        if (FeatureFlags.hideSuggestionsInFeed) FeatureStatusTracker.setHooked("HideSuggestionsInFeed");
        if (FeatureFlags.hideThreadsSuggestions) FeatureStatusTracker.setHooked("HideThreadsSuggestions");
    }
}
