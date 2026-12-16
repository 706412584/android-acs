/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool.redteam;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

/**
 * 并发槽门测试：上限拦截、幂等 acquire/release、会话清槽、并发安全。
 */
final class RedteamSlotRegistryTest {

    @Test
    void defaultLimitIsThreeAndEnforced() {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        assertEquals(3, r.getMaxAgents());

        assertTrue(r.acquire("e1", "c1", "recon").acquired);
        assertTrue(r.acquire("e1", "c2", "assess").acquired);
        assertTrue(r.acquire("e1", "c3", "vuln-scan").acquired);
        RedteamSlotRegistry.AcquireResult denied =
                r.acquire("e1", "c4", "exploit");
        assertFalse(denied.acquired);
        assertTrue(denied.message.contains("3"));
        assertTrue(denied.message.contains("不要重试硬塞"));
    }

    @Test
    void slotsArePerEngagement() {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        assertTrue(r.acquire("e1", "c1", "recon").acquired);
        // 另一个靶标不受影响
        assertTrue(r.acquire("e2", "c9", "recon").acquired);
        assertEquals(1, r.status("e1").used);
        assertEquals(1, r.status("e2").used);
    }

    @Test
    void acquireIsIdempotentPerHolder() {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        assertTrue(r.acquire("e1", "c1", "recon").acquired);
        RedteamSlotRegistry.AcquireResult again = r.acquire("e1", "c1", "recon");
        assertTrue(again.acquired);
        assertTrue(again.alreadyHeld);
        assertEquals(1, r.status("e1").used);
    }

    @Test
    void releaseFreesSlot() {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        r.acquire("e1", "c1", "recon");
        r.acquire("e1", "c2", "assess");
        r.acquire("e1", "c3", "vuln-scan");
        assertFalse(r.acquire("e1", "c4", "exploit").acquired);
        r.release("e1", "c2", "assess");
        assertTrue(r.acquire("e1", "c4", "exploit").acquired);
    }

    @Test
    void releaseUnknownSilentlySucceeds() {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        assertDoesNotThrow(() -> r.release("eX", "cX", "ghost"));
    }

    @Test
    void releaseConversationClearsAllItsSlots() {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        r.acquire("e1", "c1", "recon");
        r.acquire("e1", "c1", "assess");
        r.acquire("e2", "c2", "recon");
        assertEquals(2, r.releaseConversation("c1"));
        assertEquals(0, r.status("e1").used);
        assertEquals(1, r.status("e2").used);
    }

    @Test
    void maxAgentsClampedToLimit() {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        r.setMaxAgents(99);
        assertEquals(10, r.getMaxAgents());
        r.setMaxAgents(0);
        assertEquals(1, r.getMaxAgents());
        r.setMaxAgents(1);
        assertEquals(1, r.getMaxAgents());
        assertTrue(r.acquire("e1", "c1", "recon").acquired);
        assertFalse(r.acquire("e1", "c2", "assess").acquired);
    }

    @Test
    void statusReportsHolders() {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        r.acquire("e1", "c1", "recon");
        RedteamSlotRegistry.Status s = r.status("e1");
        assertEquals(1, s.used);
        assertFalse(s.full());
        assertTrue(s.holders.contains("c1\u0000recon"));
        assertFalse(r.status("e-nothing").full());
        assertEquals(0, r.status("e-nothing").used);
    }

    @Test
    void concurrentAcquireRespectsLimit() throws Exception {
        RedteamSlotRegistry r = new RedteamSlotRegistry();
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        boolean[] results = new boolean[threads];
        Thread[] ts = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            ts[i] = new Thread(() -> {
                try {
                    start.await();
                    results[idx] = r.acquire("e1", "c" + idx, "agent" + idx).acquired;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
            ts[i].start();
        }
        start.countDown();
        done.await();
        int acquired = 0;
        for (boolean ok : results) {
            if (ok) {
                acquired++;
            }
        }
        assertEquals(3, acquired, "并发下也不该超过 3 个槽");
    }
}
