package me.arshman.igenhancer.mods.misc;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Method;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import me.arshman.igenhancer.Xposed.Module;
import me.arshman.igenhancer.utils.core.DexKitCache;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.log.ModuleLog;

public class DisableStoryFlippingHook {

    private static final XC_MethodHook HOOK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
            if (FeatureFlags.disableStoryFlipping) param.setResult(null);
        }
    };

    public void handleStoryFlippingDisable(DexKitBridge bridge) {
        if (DexKitCache.isCacheValid()) {
            Method cached = DexKitCache.loadMethod("StoryFlipping", Module.hostClassLoader);
            if (cached != null) {
                XposedBridge.hookMethod(cached, HOOK);
                ModuleLog.line("(InstaEclipse | StoryFlipping): ✅ Hooked (dynamic check): " + cached.getDeclaringClass().getName() + "." + cached.getName());
                return;
            }
        }
        try {
            findAndHookMethod(bridge);
        } catch (Exception e) {
            ModuleLog.line("(InstaEclipse | StoryFlipping): ❌ Error handling Story Flipping hook: " + e.getMessage());
        }
    }

    private void findAndHookMethod(DexKitBridge bridge) {
        try {
            // Step 1: Find ReelViewerFragment story auto-advance callback (Object) -> void.
            // IG v457+ removed the Kotlin "userSession" lateinit string after switching to getSession(),
            // keeping "birthday_unit_overlay_shown" / "sponsored" in the exact same method (GAl).
            String[] anchors = {"birthday_unit_overlay_shown", "userSession", "sponsored"};
            List<MethodData> methods = java.util.Collections.emptyList();
            for (String anchor : anchors) {
                methods = bridge.findMethod(
                        FindMethod.create().matcher(
                                MethodMatcher.create()
                                        .declaredClass("instagram.features.stories.fragment.ReelViewerFragment")
                                        .paramTypes("java.lang.Object")
                                        .returnType("void")
                                        .usingStrings(anchor)
                        )
                );
                if (!methods.isEmpty()) break;
            }

            if (methods.isEmpty()) {
                ModuleLog.line("(InstaEclipse | StoryFlipping): ❌ Story auto-advance method not found on ReelViewerFragment.");
                return;
            }

            // Step 2: Hook the correct method
            for (MethodData method : methods) {
                try {
                    Method targetMethod = method.getMethodInstance(Module.hostClassLoader);
                    DexKitCache.saveMethod("StoryFlipping", targetMethod);
                    XposedBridge.hookMethod(targetMethod, HOOK);

                    ModuleLog.line("(InstaEclipse | StoryFlipping): ✅ Hooked (dynamic check): " +
                            method.getClassName() + "." + method.getName());
                    return;

                } catch (Exception e) {
                    ModuleLog.line("(InstaEclipse | StoryFlipping): ❌ Error hooking method: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            ModuleLog.line("(InstaEclipse | StoryFlipping): ❌ Error during dynamic method discovery: " + e.getMessage());
        }
    }
}
