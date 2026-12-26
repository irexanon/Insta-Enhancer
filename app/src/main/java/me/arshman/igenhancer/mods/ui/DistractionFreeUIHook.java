package me.arshman.igenhancer.mods.ui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.res.Resources;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.recyclerview.widget.RecyclerView;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Distraction Free — view-level & local-cache removal for Stories, Reels, Home Feed, and Explore.
 *
 * Blocking only network requests leaves IG's locally-cached posts/explore items visible on cold
 * start (via ColdStartFeedCache / MainFeedCacheDataSource / Explore disk cache). This class:
 *  1) Hooks ColdStartFeedCache & MainFeedCacheDataSource so cached Home Feed posts never load when
 *     disableFeed is enabled.
 *  2) Collapses the real Views for Stories (reels_tray_container), Reels (clips_tab), Home Feed
 *     post items (keeping Stories tray visible unless disableStories is also ON), and the Explore
 *     media grid (keeping the Search bar visible & usable so Explore is 100% blank).
 */
public class DistractionFreeUIHook {

    private static volatile boolean idsResolved = false;
    private static int trayId = 0;      // reels_tray_container (story tray)
    private static int clipsTabId = 0;  // clips_tab (Reels bottom-nav tab)
    private static int feedTabId = 0;   // feed_tab (Home bottom-nav tab)
    private static int searchTabId = 0; // search_tab (Explore/Search bottom-nav tab)

    private static final Set<View> watchedDecors = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();

    private static boolean anyFlag() {
        return FeatureFlags.disableStories
                || FeatureFlags.disableReels
                || FeatureFlags.disableFeed
                || FeatureFlags.disableExplore;
    }

    /**
     * Hooks IG's local cold-start / main feed cache classes so cached posts cannot bypass
     * Disable Feed. Idempotent via HOOKED_SIGS and safe if classes are absent on older builds.
     */
    public static void installCacheHooks(ClassLoader classLoader) {
        if (classLoader == null) return;
        // 1. ColdStartFeedCache — skip loading cold-start disk cache when disableFeed is ON
        try {
            Class<?> coldCache = Class.forName("com.instagram.mainfeed.network.ColdStartFeedCache", false, classLoader);
            for (Method m : coldCache.getDeclaredMethods()) {
                if (m.getReturnType() != void.class) continue;
                int pLen = m.getParameterTypes().length;
                if (pLen > 1) continue;
                if (pLen == 1 && m.getParameterTypes()[0] != coldCache) continue;
                String sig = coldCache.getName() + "." + m.getName() + ":" + pLen + ":df_cold_cache";
                if (!HOOKED_SIGS.add(sig)) continue;
                m.setAccessible(true);
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (FeatureFlags.disableFeed) {
                            param.setResult(null);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {}

        // 2. MainFeedCacheDataSource — block adding cached FeedItems or returning cached feed lists
        try {
            Class<?> ds = Class.forName("com.instagram.mainfeed.network.MainFeedCacheDataSource", false, classLoader);
            for (Method m : ds.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] pts = m.getParameterTypes();
                // Void item-adder methods like A0E(FeedItem) or A0G(String, List, int, boolean, boolean)
                boolean takesListOrItem = false;
                if (m.getReturnType() == void.class) {
                    if (pts.length == 1 && pts[0].getName().startsWith("X.")) {
                        takesListOrItem = true;
                    } else {
                        for (Class<?> pt : pts) {
                            if (java.util.List.class.isAssignableFrom(pt)) {
                                takesListOrItem = true;
                                break;
                            }
                        }
                    }
                }
                if (!takesListOrItem) continue;
                String sig = ds.getName() + "." + m.getName() + ":" + pts.length + ":df_main_cache";
                if (!HOOKED_SIGS.add(sig)) continue;
                m.setAccessible(true);
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (FeatureFlags.disableFeed) {
                            param.setResult(null);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    @SuppressLint("DiscouragedApi")
    private static void ensureIds(Activity a) {
        if (idsResolved) return;
        try {
            Resources res = a.getResources();
            String pkg = a.getPackageName();
            trayId = res.getIdentifier("reels_tray_container", "id", pkg);
            clipsTabId = res.getIdentifier("clips_tab", "id", pkg);
            feedTabId = res.getIdentifier("feed_tab", "id", pkg);
            searchTabId = res.getIdentifier("search_tab", "id", pkg);
            idsResolved = true;
            ModuleLog.line("(IE|DistractUI) resolved: tray=" + trayId + " clipsTab=" + clipsTabId);
        } catch (Throwable ignored) {}
    }

    /** Collapse the enabled targets in this activity, and keep them collapsed via a one-time
     *  global-layout listener on the window decor. Called on every main/modal resume. */
    public static void watchActivity(final Activity a) {
        if (a == null || !anyFlag()) return;
        try {
            ensureIds(a);
            sweep(a);
            final View decor = a.getWindow() != null ? a.getWindow().getDecorView() : null;
            if (decor == null || !watchedDecors.add(decor)) return;
            decor.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
                if (anyFlag()) sweep(a);
            });
        } catch (Throwable ignored) {}
    }

    private static void sweep(Activity a) {
        try {
            View root = a.getWindow() != null ? a.getWindow().getDecorView() : null;
            if (!(root instanceof ViewGroup rootGroup)) return;
            if (FeatureFlags.disableStories && trayId != 0) collapseAllById(rootGroup, trayId);
            if (FeatureFlags.disableReels && clipsTabId != 0) collapseAllById(rootGroup, clipsTabId);

            if (FeatureFlags.disableFeed) {
                boolean onHomeTab = isTabSelected(rootGroup, feedTabId);
                if (onHomeTab) {
                    blankHomeFeed(rootGroup);
                }
            }
            if (FeatureFlags.disableExplore) {
                boolean onExploreTab = isTabSelected(rootGroup, searchTabId);
                if (onExploreTab) {
                    blankExploreGrid(rootGroup);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isTabSelected(ViewGroup root, int tabId) {
        if (tabId == 0) return false;
        View tab = root.findViewById(tabId);
        if (tab == null || !tab.isShown()) return false;
        if (tab.isSelected()) return true;
        if (tab instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (vg.getChildAt(i).isSelected()) return true;
            }
        }
        return false;
    }

    /**
     * Blank out Home Feed posts (including cached posts already bound in memory) while keeping
     * the top action bar, bottom nav bar, and (unless disableStories is ON) the Stories tray.
     */
    private static void blankHomeFeed(ViewGroup root) {
        int screenH = root.getHeight();
        if (screenH <= 0) return;
        ArrayDeque<View> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (!v.isShown()) continue;
            if (v instanceof RecyclerView rv) {
                // Only target the large vertical main-feed list (never the horizontal stories tray!)
                RecyclerView.LayoutManager lm = rv.getLayoutManager();
                boolean isHorizontal = lm != null && lm.canScrollHorizontally() && !lm.canScrollVertically();
                if (!isHorizontal && rv.getHeight() >= screenH / 3) {
                    if (FeatureFlags.disableStories) {
                        if (rv.getVisibility() != View.INVISIBLE) {
                            rv.setVisibility(View.INVISIBLE);
                        }
                    } else {
                        for (int i = 0; i < rv.getChildCount(); i++) {
                            View child = rv.getChildAt(i);
                            if (containsStoryTray(child)) continue;
                            if (child.getVisibility() != View.GONE) {
                                child.setVisibility(View.GONE);
                                ViewGroup.LayoutParams lp = child.getLayoutParams();
                                if (lp != null && lp.height != 0) {
                                    lp.height = 0;
                                    child.setLayoutParams(lp);
                                }
                            }
                        }
                    }
                }
                continue;
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) stack.push(vg.getChildAt(i));
            }
        }
    }

    private static boolean containsStoryTray(View v) {
        if (v == null) return false;
        if (trayId != 0 && v.getId() == trayId) return true;
        if (v instanceof RecyclerView rv) {
            RecyclerView.LayoutManager lm = rv.getLayoutManager();
            if (lm != null && lm.canScrollHorizontally() && !lm.canScrollVertically()) {
                return true;
            }
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsStoryTray(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    /**
     * Blank out the Explore media grid (including locally cached Explore posts) while keeping the
     * Search bar fully visible & interactive. If the user is actively typing a search query in an
     * EditText, leave the search results RecyclerView visible so account search still works!
     */
    private static void blankExploreGrid(ViewGroup root) {
        if (hasActiveSearchInput(root)) return;
        int screenH = root.getHeight();
        if (screenH <= 0) return;
        ArrayDeque<View> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (!v.isShown()) continue;
            if (v instanceof RecyclerView rv) {
                RecyclerView.LayoutManager lm = rv.getLayoutManager();
                boolean isHorizontal = lm != null && lm.canScrollHorizontally() && !lm.canScrollVertically();
                if (!isHorizontal && rv.getHeight() >= screenH / 3) {
                    if (rv.getVisibility() != View.INVISIBLE) {
                        rv.setVisibility(View.INVISIBLE);
                    }
                }
                continue;
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) stack.push(vg.getChildAt(i));
            }
        }
    }

    private static boolean hasActiveSearchInput(ViewGroup root) {
        ArrayDeque<View> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (!v.isShown()) continue;
            if (v instanceof EditText et) {
                if (et.isFocused() || (et.getText() != null && et.getText().length() > 0)) {
                    return true;
                }
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) stack.push(vg.getChildAt(i));
            }
        }
        return false;
    }

    private static void collapseAllById(ViewGroup root, int id) {
        ArrayDeque<View> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View v = stack.pop();
            if (v.getId() == id && v.getVisibility() != View.GONE) collapse(v);
            if (v instanceof ViewGroup vg)
                for (int i = 0; i < vg.getChildCount(); i++) stack.push(vg.getChildAt(i));
        }
    }

    private static void collapse(View v) {
        if (v == null) return;
        v.setVisibility(View.GONE);
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null) { lp.height = 0; lp.width = 0; v.setLayoutParams(lp); }
    }
}
