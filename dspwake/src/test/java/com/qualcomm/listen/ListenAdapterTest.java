package com.qualcomm.listen;

import org.junit.Test;
import static org.junit.Assert.*;

public class ListenAdapterTest {
    @Test public void nativeResultIsFinalEvenOnRejection() {
        for (int status : new int[]{0, -25, 14, 544468}) {
            assertEquals(status, ListenAdapter.call(() -> status, () -> {
                throw new AssertionError("unexpected second call");
            }));
        }
    }

    @Test public void triesLegacyNameOnLinkFailure() {
        assertEquals(42, ListenAdapter.call(() -> { throw new UnsatisfiedLinkError(); }, () -> 42));
    }

    @Test public void keepsBothLinkErrorsWhenNeitherSymbolExists() {
        UnsatisfiedLinkError current = new UnsatisfiedLinkError("current");
        UnsatisfiedLinkError legacy = new UnsatisfiedLinkError("legacy");
        UnsatisfiedLinkError failure = assertThrows(UnsatisfiedLinkError.class, () ->
                ListenAdapter.call(() -> { throw current; }, () -> { throw legacy; }));
        assertSame(current, failure);
        assertArrayEquals(new Throwable[]{legacy}, failure.getSuppressed());
    }

    @Test public void doesNotRetryOtherFailures() {
        assertThrows(IllegalArgumentException.class, () ->
                ListenAdapter.call(() -> { throw new IllegalArgumentException(); }, () -> 42));
    }
}
