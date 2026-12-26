package me.arshman.igenhancer.mods.ui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.res.Resources;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import android.widget.EditText;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureStatusTracker;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Removes Meta AI entry points (GitHub #179) by collapsing the Meta AI XML layouts as they inflate.
 * Anchored on STABLE public resource names (never obfuscated X.* ids, no version gate); new names
 * first, legacy last; any name that doesn't resolve on the running build is skipped. Covers the DM
 * composer Meta AI buttons and the "Ask Meta AI" search-results plugin. The network side (stopping
 * Meta AI from replying) is handled in IGNetworkInterceptor under the same flag.
 */
public class RemoveMetaAIHook {

    private static final String[] TARGET_LAYOUTS = {
            // DM composer Meta AI buttons
            "direct_composer_meta_ai_invocation_button",
            "direct_composer_meta_ai_discovery_button",
            "direct_composer_bar_meta_ai_v2",
            "direct_composer_overflow_button_meta_ai_v2",
            "direct_composer_meta_ai_voice_button_v2",
            "direct_composer_meta_ai_voice_button",
            "direct_composer_meta_ai_composer_upsell",
            "direct_composer_meta_ai_nux_disclaimer",
            // In-thread AI summary pill + prompt pills / NUX banners
            "direct_in_thread_ai_summary_pill",
            "layout_meta_ai_large_ask_pill",
            "layout_meta_ai_prompt_pill",
            "layout_meta_ai_suggested_prompts",
            "layout_meta_ai_scrollable_prompts",
            "layout_meta_ai_scrollable_prompts_h_scroll",
            "layout_meta_ai_chat_history_nux_banner",
            "layout_meta_ai_in_thread_blocking_nux",
            // Search SERP "Ask Meta AI" HCM card (447 real names; the *_search_plugin_* names are stale)
            "layout_meta_ai_hcm",
            "layout_meta_ai_hcm_shimmer",
    };

    private static volatile boolean idsResolved = false;
    private static final Set<Integer> targetLayoutIds = new HashSet<>();
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();
    private static long lastMenuLog = 0;

    @SuppressLint("DiscouragedApi")
    private static void ensureIds(View anyView) {
        if (idsResolved) return;
        try {
            Resources res = anyView.getResources();
            String pkg = anyView.getContext().getPackageName();
            for (String name : TARGET_LAYOUTS) {
                int id = res.getIdentifier(name, "layout", pkg);
                if (id != 0) targetLayoutIds.add(id);
            }
            idsResolved = true;
            ModuleLog.line("(IE|RemoveMetaAI) resolved " + targetLayoutIds.size() + " Meta AI layouts");
        } catch (Throwable ignored) {}
    }

    public void install(ClassLoader classLoader) {
        XC_MethodHook inflateHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!FeatureFlags.removeMetaAI) return;
                try {
                    if (!(param.args[0] instanceof Integer)) return;
                    int resource = (int) param.args[0];
                    View result = (View) param.getResult();
                    if (result == null) return;
                    // PROBE: surface any inflated layout whose name mentions meta/ai, to confirm the
                    // Meta AI surfaces are XML-inflated (vs Litho/Compose, which this hook can't catch).
                    try {
                        String rn = result.getResources().getResourceEntryName(resource);
                        if (rn != null && (rn.contains("meta") || rn.contains("_ai_") || rn.endsWith("_ai")))
                            ModuleLog.line("(IE|RemoveMetaAI|PROBE) inflated: " + rn);
                    } catch (Throwable ignored) {}
                    ensureIds(result);
                    if (targetLayoutIds.isEmpty() || !targetLayoutIds.contains(resource)) return;

                    // inflate(int, ViewGroup, boolean): when attachToRoot, the inflated layout is the
                    // root's last child; otherwise the returned view IS the inflated layout.
                    View target = result;
                    boolean attached = param.args.length >= 3
                            ? Boolean.TRUE.equals(param.args[2]) : param.args[1] != null;
                    if (attached && param.args[1] != null && result instanceof ViewGroup) {
                        ViewGroup root = (ViewGroup) result;
                        if (root.getChildCount() > 0) target = root.getChildAt(root.getChildCount() - 1);
                    }
                    if (containsEditText(target)) {
                        collapseMetaAiDescendants(target);
                    } else {
                        collapse(target);
                    }
                    FeatureStatusTracker.setHooked("RemoveMetaAI");
                } catch (Throwable ignored) {}
            }
        };

        try {
            if (HOOKED_SIGS.add("LayoutInflater.inflate(3):meta_ai")) {
                XposedHelpers.findAndHookMethod(LayoutInflater.class, "inflate",
                        int.class, ViewGroup.class, boolean.class, inflateHook);
            }
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ inflate(3) hook: " + t.getMessage());
        }
        try {
            if (HOOKED_SIGS.add("LayoutInflater.inflate(2):meta_ai")) {
                XposedHelpers.findAndHookMethod(LayoutInflater.class, "inflate",
                        int.class, ViewGroup.class, inflateHook);
            }
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ inflate(2) hook: " + t.getMessage());
        }
        FeatureStatusTracker.setHooked("RemoveMetaAI");
        ModuleLog.line("(IE|RemoveMetaAI) ✅ installed");
    }

    /**
     * Removes the Meta AI surfaces in Reels and on video posts. Anchored on stable marker
     * strings verified against the exact installed build (447.0.0.21.81) — the earlier
     * "..._render"→null anchors sat on trace-scope companion stubs that the live Litho path
     * never invokes, so nothing fired. These target the data/eligibility layer instead, which
     * runs on the normal path and carries stable strings. Needs the DexKit bridge.
     */
    public void installReels(DexKitBridge bridge, ClassLoader classLoader) {
        installReelsCardEligibility(bridge, classLoader); // in-feed reels Meta AI card
        installVideoAttribution(bridge, classLoader);     // Meta AI attribution subtitle (video posts)
        installReelsOverflowGate(bridge, classLoader);    // reel ⋮ "Ask Meta AI" entrypoint
        installMenuOptionFilter(bridge, classLoader);     // GEN_AI MediaOption rows in overflow menus
        installSearchSerpMetaAiHcm(bridge, classLoader);  // "Ask Meta AI" card in search results (446+)
        installReelContentDeepDive(bridge, classLoader);  // reel "Ask Meta AI about this" (Content Deep Dive)
    }

    /**
     * Reel "Ask Meta AI about this" — the Content Deep Dive prompt/entry (446+, Litho; appears in the
     * reel more-options sheet and as a pill). It is NOT a MediaOption row, so the menu-option filter
     * can't reach it. Kill it at the data layer instead: force its eligibility gate
     * (ClipsMediaInfoComponent.shouldShowContentDeepDivePrompt) to false and no-op its prompt-data
     * fetcher — with no eligibility and no prompt data, neither the pill nor the menu entry is built.
     * Anchored on stable trace-marker strings (classes are obfuscated). Both are gated on the flag.
     */
    private void installReelContentDeepDive(DexKitBridge bridge, ClassLoader cl) {
        // Gate: shouldShowContentDeepDivePrompt(...) -> force false. Return type may be boolean OR
        // boxed Boolean, so decide at runtime from the hooked method's actual return type (never
        // clobber a non-boolean return).
        XC_MethodHook forceFalse = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!FeatureFlags.removeMetaAI) return;
                try {
                    Class<?> rt = ((java.lang.reflect.Method) p.method).getReturnType();
                    if (rt == boolean.class || rt == Boolean.class) p.setResult(false);
                } catch (Throwable ignored) {}
            }
        };
        hookByMarker(bridge, cl, forceFalse,
                "android_purge_26_q3_ClipsMediaInfoComponent_shouldShowContentDeepDivePrompt",
                "cdd-should-show", null);
        // Also blank the Content Deep Dive UI-state builder (getUiState) — belt and braces if the
        // gate lives elsewhere: with an empty/blanked ui-state the pill/entry has nothing to show.
        XC_MethodHook blankUiState = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!FeatureFlags.removeMetaAI) return;
                Object r = p.getResult();
                if (r == null) return;
                try {
                    for (java.lang.reflect.Field f : r.getClass().getDeclaredFields()) {
                        if (f.getType() != String.class || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        f.setAccessible(true);
                        if (f.get(r) != null) f.set(r, "");
                    }
                } catch (Throwable ignored) {}
            }
        };
        hookByMarker(bridge, cl, blankUiState,
                "android_purge_26_q3_ContentDeepDiveUseCase_getUiState", "cdd-uistate", null);
        // Fetcher: skip fetching prompt data so there is nothing to render.
        XC_MethodHook skip = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (FeatureFlags.removeMetaAI) p.setResult(null);
            }
        };
        hookByMarker(bridge, cl, skip,
                "android_purge_26_q3_ClipsContentDeepDivePromptFetcher_fetchContentDeepDivePromptDataForMediaIds",
                "cdd-fetch", null);

        // The reel ⋮ more-options menu adds the Meta AI ("GenAI info") row via
        // ClipsOrganicMediaItemViewMoreOptionsController.maybeAddGenAIInfoRow(...). Skip that method
        // so the row is never appended. Only skip if it's void (a side-effecting row-adder) — never
        // clobber a method that returns a value the caller uses.
        XC_MethodHook skipIfVoid = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!FeatureFlags.removeMetaAI) return;
                try {
                    if (((java.lang.reflect.Method) p.method).getReturnType() == void.class) p.setResult(null);
                } catch (Throwable ignored) {}
            }
        };
        hookByMarker(bridge, cl, skipIfVoid,
                "android_purge_26_q3_ClipsOrganicMediaItemViewMoreOptionsController_maybeAddGenAIInfoRow",
                "reel-menu-genai-row", null);
        // IG v457: LX/0Bg0;.A0H(LX/06Ia, String)V logs "genai_transparency_menu_item_impression".
        // Restrict strictly to paramCount(2) so LX/0Bg0;.A0B(...)V (the main Reels menu builder) is never skipped.
        try {
            int n = 0;
            for (MethodData md : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .paramCount(2)
                    .returnType("void")
                    .usingStrings("genai_transparency_menu_item_impression")))) {
                try {
                    java.lang.reflect.Method m = md.getMethodInstance(cl);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":2:reel-menu-genai-v457";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, skipIfVoid);
                    n++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(IE|RemoveMetaAI) reel-menu-genai-v457: " + n + " method(s)");
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ reel-menu-genai-v457: " + t.getMessage());
        }
    }

    /** Hook every method carrying a trace-marker string; if returnTypeFilter is non-null, only hook
     *  methods with that return type (guards the force-false against non-boolean overloads). */
    private void hookByMarker(DexKitBridge bridge, ClassLoader cl, XC_MethodHook hook,
                              String marker, String label, String returnTypeFilter) {
        int n = 0;
        try {
            MethodMatcher mm = MethodMatcher.create().usingStrings(marker);
            if (returnTypeFilter != null) mm = mm.returnType(returnTypeFilter);
            for (MethodData md : bridge.findMethod(FindMethod.create().matcher(mm))) {
                try {
                    java.lang.reflect.Method m = md.getMethodInstance(cl);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":" + label;
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, hook);
                    n++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ " + label + ": " + t.getMessage());
        }
        ModuleLog.line("(IE|RemoveMetaAI) " + label + ": " + n + " method(s)");
    }

    /**
     * Search-results "Ask Meta AI" HCM card (IG 446+, Litho-rendered — not XML-inflatable). The
     * card's data comes from ClipsTopSerpDataSource.createDefaultMetaAIHcmFetchResults(...); if that
     * produces no results, no card is shown. We anchor on the method's stable trace-marker string
     * (the class itself is obfuscated) and empty its result at runtime. Only collection/map results
     * are cleared; anything else is left untouched (and its type logged) so we never break the SERP.
     */
    private void installSearchSerpMetaAiHcm(DexKitBridge bridge, ClassLoader cl) {
        XC_MethodHook neuter = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!FeatureFlags.removeMetaAI) return;
                Object r = p.getResult();
                if (r == null) return;
                try {
                    if (r instanceof java.util.Collection) { ((java.util.Collection<?>) r).clear(); }
                    else if (r instanceof java.util.Map) { ((java.util.Map<?, ?>) r).clear(); }
                    else if (r instanceof Object[]) { p.setResult(java.util.Arrays.copyOf((Object[]) r, 0)); }
                    else { ModuleLog.probe("(IE|RemoveMetaAI) serp-hcm result type=" + r.getClass().getName()); }
                } catch (Throwable ignored) {}
            }
        };
        int n = 0;
        try {
            for (MethodData md : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .usingStrings("android_purge_26_q2_ClipsTopSerpDataSource_createDefaultMetaAIHcmFetchResults")))) {
                try {
                    java.lang.reflect.Method m = md.getMethodInstance(cl);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":serp_hcm";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, neuter);
                    n++;
                } catch (Throwable ignored) {}
            }
            // Verified IG v457 Search SERP Meta AI HCM ItemDefinition (e.g. X.0U3P.A0g / A0j)
            XC_MethodHook collapseHolder = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!FeatureFlags.removeMetaAI) return;
                    try {
                        Object vh = p.getResult();
                        if (vh == null && p.args != null && p.args.length > 0) vh = p.args[0];
                        if (vh == null) return;
                        View itemView = null;
                        if (vh instanceof View v) {
                            itemView = v;
                        } else {
                            try {
                                Object iv = XposedHelpers.getObjectField(vh, "itemView");
                                if (iv instanceof View v) itemView = v;
                            } catch (Throwable ignored) {
                                for (java.lang.reflect.Field f : vh.getClass().getFields()) {
                                    if (View.class.isAssignableFrom(f.getType())) {
                                        Object iv = f.get(vh);
                                        if (iv instanceof View v) { itemView = v; break; }
                                    }
                                }
                            }
                        }
                        if (itemView != null) collapse(itemView);
                    } catch (Throwable ignored) {}
                }
            };
            for (String hcmMarker : new String[]{"MetaAIHCMDefinitionCreationCount", "MetaAIHCMDefinitionRebindCount"}) {
                for (MethodData md : bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings(hcmMarker)))) {
                    try {
                        java.lang.reflect.Method m = md.getMethodInstance(cl);
                        String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":serp_hcm_v457";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        XposedBridge.hookMethod(m, collapseHolder);
                        n++;
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ search-serp-hcm: " + t.getMessage());
        }
        ModuleLog.line("(IE|RemoveMetaAI) search-serp-hcm: " + n + " method(s)");
    }

    /**
     * In-feed Reels Meta AI card. The card is injected by MetaAiClipsEligibilityFetcher: its
     * fetch method builds the eligible-candidate list and hands it to the generic feed injector.
     * Skipping that method (return void) means no candidates → the unit is never injected.
     * Anchored on the fetcher's stable trace markers; the method only reads+clears sets, so a
     * no-op is side-effect-safe.
     */
    private void installReelsCardEligibility(DexKitBridge bridge, ClassLoader cl) {
        XC_MethodHook skip = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (FeatureFlags.removeMetaAI) p.setResult(null); // void → skip candidate build/inject
            }
        };
        String[] anchors = {
                "android_purge_26_q3_MetaAiClipsEligibilityFetcher_fetchEligibility",
                "android_purge_26_q3_MetaAiClipsEligibilityFetcher_onClipsItemsRequestFinished",
                "android_purge_26_q3_MetaAiClipsEligibilityFetcher_onClipsItemsRequestSuccess", // IG 446+
        };
        int n = 0;
        java.util.Set<String> hooked = new HashSet<>();
        for (String a : anchors) {
            try {
                for (MethodData md : bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings(a)))) {
                    String key = md.getDescriptor();
                    if (!hooked.add(key)) continue; // both markers live on the same method
                    try {
                        java.lang.reflect.Method m = md.getMethodInstance(cl);
                        String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":reels_card";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        XposedBridge.hookMethod(m, skip);
                        n++;
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable t) {
                ModuleLog.line("(IE|RemoveMetaAI) ⚠️ reels-card anchor " + a + ": " + t.getMessage());
            }
        }
        // Verified IG v457 MetaAIReels action handler / card CTA anchor
        try {
            for (MethodData md : bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .usingStrings("android_purge_26_q3_MetaAIReelsActionHandler_onCtaTapped")))) {
                try {
                    java.lang.reflect.Method m = md.getMethodInstance(cl);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":reels_card_cta";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (FeatureFlags.removeMetaAI && ((java.lang.reflect.Method) p.method).getReturnType() == void.class) {
                                p.setResult(null);
                            }
                        }
                    });
                    n++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        ModuleLog.line("(IE|RemoveMetaAI) reels-card eligibility: " + n + " method(s)");
    }

    /**
     * Meta AI attribution subtitle on video posts (the "… Meta AI" row on the media). It is
     * built by MetaAIVideoAttributionSubtitleUseCase.getUiState(Media)->uiState. We can't null
     * the result (a downstream final field would NPE), so we blank the UI-state's String fields
     * — the row then renders no Meta AI text. Anchored on the use-case's stable marker string.
     */
    private void installVideoAttribution(DexKitBridge bridge, ClassLoader cl) {
        XC_MethodHook blank = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!FeatureFlags.removeMetaAI) return;
                Object r = p.getResult();
                if (r == null) return;
                try {
                    for (java.lang.reflect.Field f : r.getClass().getDeclaredFields()) {
                        if (f.getType() != String.class) continue;
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        f.setAccessible(true);
                        if (f.get(r) != null) f.set(r, "");
                    }
                } catch (Throwable ignored) {}
            }
        };
        int n = 0;
        try {
            for (MethodData md : bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .usingStrings("android_purge_26_q3_MetaAIVideoAttributionSubtitleUseCase_getUiState")))) {
                try {
                    java.lang.reflect.Method m = md.getMethodInstance(cl);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":video_attr";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, blank);
                    n++;
                } catch (Throwable ignored) {}
            }
            // Verified IG v457 MetaAIVideoAttribution data-class (e.g. X.02P6) anchored via its toString()
            for (MethodData md : bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("toString")
                            .usingStrings("MetaAIVideoAttribution(metaAIVideoAttributionSubtitleUiState=")))) {
                try {
                    Class<?> attrCls = md.getDeclaredClass().getInstance(cl);
                    for (java.lang.reflect.Constructor<?> c : attrCls.getDeclaredConstructors()) {
                        String sig = attrCls.getName() + ".<init>:" + c.getParameterCount() + ":video_attr_v457";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        XposedBridge.hookMethod(c, new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                if (!FeatureFlags.removeMetaAI || p.thisObject == null) return;
                                try {
                                    for (java.lang.reflect.Field f : p.thisObject.getClass().getDeclaredFields()) {
                                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                        f.setAccessible(true);
                                        Object inner = f.get(p.thisObject);
                                        if (inner == null) continue;
                                        if (inner instanceof String) {
                                            f.set(p.thisObject, "");
                                        } else {
                                            for (java.lang.reflect.Field sf : inner.getClass().getDeclaredFields()) {
                                                if (sf.getType() == String.class
                                                        && !java.lang.reflect.Modifier.isStatic(sf.getModifiers())) {
                                                    sf.setAccessible(true);
                                                    if (sf.get(inner) != null) sf.set(inner, "");
                                                }
                                            }
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        });
                        n++;
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ video-attribution: " + t.getMessage());
        }
        ModuleLog.line("(IE|RemoveMetaAI) video-attribution: " + n + " method(s)");
    }

    // Meta-AI-reels-entrypoint eligibility gate. The reel more-options "blue circle" Meta AI
    // entrypoint (and its sibling contextual entrypoints) is built only when this boolean returns
    // true; the sheet builder checks it and skips the whole entrypoint block otherwise, and the
    // header binder re-checks it at render. It is a boolean(UserSession) that reads exactly two
    // MobileConfig ids — anchored on those (both present + co-located in this build), never an
    // obfuscated name. The standard rows (Download / Copy Link / Save / Copy Caption) are built in
    // a different method that doesn't consult this gate, so they're unaffected.
    private static final long META_AI_GATE_ID_1 = 0x81111100005b47L;
    private static final long META_AI_GATE_ID_2 = 0x81106e000057c2L;

    private void installReelsOverflowGate(DexKitBridge bridge, ClassLoader classLoader) {
        XC_MethodHook forceFalse = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (FeatureFlags.removeMetaAI) param.setResult(false);
            }
        };
        int n = hookGate(bridge, classLoader, forceFalse, new Number[]{META_AI_GATE_ID_1, META_AI_GATE_ID_2});
        if (n == 0) n = hookGate(bridge, classLoader, forceFalse, new Number[]{META_AI_GATE_ID_1});
        if (n == 0) n = hookGate(bridge, classLoader, forceFalse, new Number[]{META_AI_GATE_ID_2});
        ModuleLog.line("(IE|RemoveMetaAI) reels-overflow gate: " + n + " method(s)");
    }

    private int hookGate(DexKitBridge bridge, ClassLoader cl, XC_MethodHook hook, Number[] ids) {
        int n = 0;
        try {
            MethodMatcher m = MethodMatcher.create()
                    .returnType("boolean")
                    .paramTypes("com.instagram.common.session.UserSession")
                    .usingNumbers(ids);
            for (MethodData md : bridge.findMethod(FindMethod.create().matcher(m))) {
                try {
                    java.lang.reflect.Method method = md.getMethodInstance(cl);
                    String sig = method.getDeclaringClass().getName() + "." + method.getName() + ":" + method.getParameterCount() + ":meta_gate";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(method, hook);
                    n++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ overflow gate: " + t.getMessage());
        }
        return n;
    }

    /**
     * Drops the Meta AI item ("Ask Meta AI" / GenAI info) from the reel/post overflow (⋮) menus.
     * Those menus are built from lists of com.instagram.feed.media.mediaoption.MediaOption$Option;
     * we hook the list builders (anchored by their referenced enum fields) and remove any option
     * whose enum name is a Meta-AI one. Stable-field anchored — no obfuscated X.* names.
     */
    private void installMenuOptionFilter(DexKitBridge bridge, ClassLoader cl) {
        final String od = "Lcom/instagram/feed/media/mediaoption/MediaOption$Option;";
        XC_MethodHook filter = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!FeatureFlags.removeMetaAI) return;
                Object r = param.getResult();
                if (!(r instanceof List)) return;
                try {
                    List<?> src = (List<?>) r;
                    long now = System.currentTimeMillis();
                    if (now - lastMenuLog > 1500) {
                        lastMenuLog = now;
                        StringBuilder sb = new StringBuilder();
                        for (Object o : src) sb.append(o).append(",");
                        ModuleLog.line("(IE|RemoveMetaAI|PROBE) menu opts=[" + sb + "]");
                    }
                    List<Object> keep = new java.util.ArrayList<>(src.size());
                    boolean changed = false;
                    for (Object o : src) {
                        if (o != null && isMetaAiOption(o.toString())) { changed = true; continue; }
                        keep.add(o);
                    }
                    if (!changed) return;
                    try { ((List<Object>) src).clear(); ((List<Object>) src).addAll(keep); } // mutate in place if possible
                    catch (Throwable mutateFail) { param.setResult(keep); }               // else replace
                } catch (Throwable ignored) {}
            }
        };
        // Any option-list builder that references the GEN_AI_INFO enum field is, by construction, a
        // menu that can contain the Meta AI item — post overflow, reel ⋮, or otherwise. Anchoring on
        // that single stable field (rather than a specific neighbour-field combo) catches every
        // surface across builds; IG 446 moved the reel ⋮ menu to a different builder than the old
        // PLAYBACK_CONTROLS+UNSAVE ArrayList, which is why the narrow reel matcher missed it.
        // Anchor on every Meta-AI menu enum constant: GEN_AI_INFO (post overflow), GEN_AI, and
        // CONTENT_DEEP_DIVE — the reel ⋮ "Ask Meta AI about this" entry (its prompt string is
        // meta_ai_content_deep_dive_prompt_v2), which neither GEN_AI anchor caught.
        for (String constName : new String[]{"GEN_AI_INFO", "GEN_AI", "CONTENT_DEEP_DIVE"}) {
            String field = od + "->" + constName + ":" + od;
            hookBuilder(bridge, cl, filter, FindMethod.create().matcher(MethodMatcher.create()
                    .returnType("java.util.List").addUsingField(field)), "list-" + constName);
            hookBuilder(bridge, cl, filter, FindMethod.create().matcher(MethodMatcher.create()
                    .returnType("java.util.ArrayList").addUsingField(field)), "arraylist-" + constName);
        }
        // Reel options list (ArrayList referencing PLAYBACK_CONTROLS + UNSAVE) — kept for builds
        // where the reel menu builder does not statically reference GEN_AI_INFO.
        hookBuilder(bridge, cl, filter, FindMethod.create().matcher(MethodMatcher.create()
                .returnType("java.util.ArrayList")
                .addUsingField(od + "->PLAYBACK_CONTROLS:" + od)
                .addUsingField(od + "->UNSAVE:" + od)), "reel-options");

        // IG v457+: Reel & Post overflow menus add rows individually via LX/0BgQ;.A0c(Context, MediaOption$Option, ...)
        // and A0d(Context, MediaOption$Option, ...). Drop any call whose MediaOption$Option arg is a Meta AI item.
        try {
            XC_MethodHook dropMetaAiRow = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.removeMetaAI || param.args == null) return;
                    for (Object a : param.args) {
                        if (a != null && "com.instagram.feed.media.mediaoption.MediaOption$Option".equals(a.getClass().getName())) {
                            if (isMetaAiOption(a.toString())) {
                                param.setResult(null);
                                return;
                            }
                        }
                    }
                }
            };
            int rowAdders = 0;
            for (MethodData md : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .returnType("void")
                    .addParamType("android.content.Context")
                    .addParamType("com.instagram.feed.media.mediaoption.MediaOption$Option")))) {
                try {
                    java.lang.reflect.Method m = md.getMethodInstance(cl);
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length < 3 || pts.length > 7) continue;
                    if (!android.content.Context.class.isAssignableFrom(pts[0])) continue;
                    if (!"com.instagram.feed.media.mediaoption.MediaOption$Option".equals(pts[1].getName())) continue;
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + pts.length + ":row_adder_v457";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, dropMetaAiRow);
                    rowAdders++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(IE|RemoveMetaAI) option-row-adder filter: " + rowAdders + " method(s)");
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ option-row-adder: " + t.getMessage());
        }
    }

    private void hookBuilder(DexKitBridge bridge, ClassLoader cl, XC_MethodHook hook, FindMethod q, String label) {
        try {
            int n = 0;
            for (MethodData md : bridge.findMethod(q)) {
                try {
                    java.lang.reflect.Method m = md.getMethodInstance(cl);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":" + label;
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, hook);
                    n++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(IE|RemoveMetaAI) " + label + " filter: " + n + " method(s)");
        } catch (Throwable t) {
            ModuleLog.line("(IE|RemoveMetaAI) ⚠️ " + label + ": " + t.getMessage());
        }
    }

    private static boolean isMetaAiOption(String name) {
        String n = name.toUpperCase();
        return n.contains("GEN_AI") || n.contains("GENAI") || n.contains("META_AI")
                || n.contains("METAAI") || n.contains("ASK_META")
                || n.contains("CONTENT_DEEP_DIVE"); // reel ⋮ "Ask Meta AI about this" (446+)
    }

    private static boolean containsEditText(View v) {
        if (v == null) return false;
        if (v instanceof EditText) return true;
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsEditText(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static void collapseMetaAiDescendants(View v) {
        if (v == null || v instanceof EditText) return;
        int id = v.getId();
        if (id != View.NO_ID && (id >>> 24) != 0x01) {
            try {
                String entry = v.getResources().getResourceEntryName(id);
                if (entry != null) {
                    String low = entry.toLowerCase(Locale.US);
                    if ((low.contains("meta_ai") || low.contains("metaai")) && !containsEditText(v)) {
                        collapse(v);
                        return;
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                collapseMetaAiDescendants(vg.getChildAt(i));
            }
        }
    }

    private static void collapse(View v) {
        if (v == null) return;
        v.setVisibility(View.GONE);
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null) { lp.height = 0; lp.width = 0; v.setLayoutParams(lp); }
    }

    // ── Reel/post action-sheet "About this reel" Content Deep Dive section (view-level) ──────────

    private static final java.util.Set<View> watchedSheetDecors =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /** Arm a one-time global-layout listener that collapses the Content Deep Dive section whenever
     *  a reel/post action sheet is shown. Called from UIHookManager.setupHooks on every resume. */
    public static void watchActionSheet(Activity a) {
        if (a == null || !FeatureFlags.removeMetaAI) return;
        try {
            final View decor = a.getWindow() != null ? a.getWindow().getDecorView() : null;
            if (decor == null || !watchedSheetDecors.add(decor)) return;
            decor.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
                if (FeatureFlags.removeMetaAI) sweepActionSheet(decor);
            });
        } catch (Throwable ignored) {}
    }

    @SuppressLint("DiscouragedApi")
    private static void sweepActionSheet(View root) {
        try {
            Resources res = root.getResources();
            String pkg = root.getContext().getPackageName();
            int composerId = res.getIdentifier("row_thread_composer_container", "id", pkg);
            int sheetId = res.getIdentifier("action_sheet_container", "id", pkg);
            if (composerId == 0) return;
            java.util.List<View> composers = new java.util.ArrayList<>();
            findViewsById(root, composerId, composers);
            for (View composer : composers) {
                // Only inside an action sheet — never the DM thread composer.
                if (sheetId != 0 && findAncestorById(composer, sheetId) == null) continue;
                View recycler = findAncestorOfClass(composer, "RecyclerView");
                if (!(recycler instanceof ViewGroup rv)) { collapse(composer); continue; }
                // Find the recycler item (direct child of the RecyclerView) that holds the composer.
                View item = composer;
                while (item.getParent() != rv && item.getParent() instanceof View p) item = p;
                if (item.getParent() != rv) { collapse(composer); continue; }
                int idx = rv.indexOfChild(item);
                collapse(item); // the "Ask Meta AI…" composer row
                // Collapse the section's header + summary directly above it: contiguous
                // non-clickable, text-bearing items. Stop at the first interactive (action) row.
                for (int i = idx - 1; i >= 0 && i >= idx - 3; i--) {
                    View sib = rv.getChildAt(i);
                    if (sib == null || sib.getVisibility() == View.GONE) continue;
                    if (isInteractive(sib) || !containsVisibleText(sib)) break;
                    collapse(sib);
                }
                FeatureStatusTracker.setHooked("RemoveMetaAI");
            }
        } catch (Throwable ignored) {}
    }

    private static void findViewsById(View v, int id, java.util.List<View> out) {
        if (v == null) return;
        if (v.getId() == id) out.add(v);
        if (v instanceof ViewGroup vg)
            for (int i = 0; i < vg.getChildCount(); i++) findViewsById(vg.getChildAt(i), id, out);
    }

    private static View findAncestorById(View v, int id) {
        for (android.view.ViewParent p = v.getParent(); p instanceof View pv; p = pv.getParent())
            if (pv.getId() == id) return pv;
        return null;
    }

    private static View findAncestorOfClass(View v, String simpleNameContains) {
        for (android.view.ViewParent p = v.getParent(); p instanceof View pv; p = pv.getParent())
            if (pv.getClass().getName().contains(simpleNameContains)) return pv;
        return null;
    }

    /** True if the subtree has any clickable/focusable control (i.e. an action row, not text). */
    private static boolean isInteractive(View v) {
        if (v == null) return false;
        if ((v.isClickable() || v.isLongClickable()) && !(v instanceof android.widget.TextView)) return true;
        if (v instanceof android.widget.Button || v instanceof android.widget.ImageButton
                || v instanceof android.widget.Switch) return true;
        if (v instanceof ViewGroup vg)
            for (int i = 0; i < vg.getChildCount(); i++) if (isInteractive(vg.getChildAt(i))) return true;
        return false;
    }

    private static boolean containsVisibleText(View v) {
        if (v == null || v.getVisibility() == View.GONE) return false;
        if (v instanceof android.widget.TextView tv) {
            CharSequence t = tv.getText();
            return t != null && t.length() > 0;
        }
        if (v instanceof ViewGroup vg)
            for (int i = 0; i < vg.getChildCount(); i++) if (containsVisibleText(vg.getChildAt(i))) return true;
        return false;
    }
}
