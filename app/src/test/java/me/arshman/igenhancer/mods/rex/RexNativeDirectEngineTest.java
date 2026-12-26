package me.arshman.igenhancer.mods.rex;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class RexNativeDirectEngineTest {

    static class FakeThreadKeyNonNumericFirst {
        @SuppressWarnings("unused")
        String label = "direct_v2_alias";
        @SuppressWarnings("unused")
        String threadId = "340282366841710301234567890123456789012";
    }

    static class FakeSuperKey {
        @SuppressWarnings("unused")
        String inheritedTag = "inbox";
        @SuppressWarnings("unused")
        long numericThreadId = 3402823668417103099L;
    }

    static class FakeChildKey extends FakeSuperKey {
        @SuppressWarnings("unused")
        String shortCode = "abc";
    }

    @Test
    public void extractThreadId_prefersNumericOverEarlierNonNumericString() {
        FakeThreadKeyNonNumericFirst key = new FakeThreadKeyNonNumericFirst();
        assertEquals("340282366841710301234567890123456789012",
                RexThreadKeyUtils.extractThreadId(key));
    }

    @Test
    public void extractThreadId_readsInheritedLongNumericThreadId() {
        FakeChildKey key = new FakeChildKey();
        assertEquals("3402823668417103099",
                RexThreadKeyUtils.extractThreadId(key));
    }

    @Test
    public void extractThreadId_handlesNullAndPrimitivesSafely() {
        assertNull(RexThreadKeyUtils.extractThreadId(null));
        assertEquals("340282366841710", RexThreadKeyUtils.extractThreadId(340282366841710L));
        assertNull(RexThreadKeyUtils.extractThreadId(42L));
    }
}
