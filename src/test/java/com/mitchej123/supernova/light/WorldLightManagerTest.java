package com.mitchej123.supernova.light;

import com.mitchej123.supernova.light.engine.MCBootstrap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldLightManagerTest {

    @Test
    void serverChangesAreHandedOverAsOneTaskPerLane() throws ReflectiveOperationException {
        final WorldLightManager manager = stoppedServerManager();
        for (int i = 0; i < 1000; ++i) {
            manager.queueBlockChange(i & 15, 64 + (i >> 8), i >> 4 & 15);
        }
        assertFalse(manager.hasUpdates());
        manager.releaseHeldChanges();
        for (final String name : new String[] { "skyQueue", "blockQueue" }) {
            final LightQueue queue = queue(manager, name);
            assertEquals(1, queue.size());
            assertEquals(1000, queue.removeFirstTask().changedPositions.size());
        }
    }

    @Test
    void pendingWorkQueryHandsOverOnlyThatChunk() throws ReflectiveOperationException {
        final WorldLightManager manager = stoppedServerManager();
        manager.queueBlockChange(1, 64, 1);
        manager.queueSectionChange(5, 4, 5, false);
        assertFalse(manager.hasUpdates());
        assertTrue(manager.hasChunkPendingLight(0, 0));
        assertEquals(1, queue(manager, "skyQueue").size());
        assertTrue(manager.hasUnsettledLightValues(4, 4), "a neighbor's held change counts");
        assertEquals(2, queue(manager, "skyQueue").size());
    }

    @Test
    void droppingAChunkDropsItsHeldChanges() {
        final WorldLightManager manager = stoppedServerManager();
        manager.queueBlockChange(1, 64, 1);
        assertFalse(manager.hasUpdates());
        manager.removeChunkFromQueues(0, 0);
        manager.releaseHeldChanges();
        assertFalse(manager.hasUpdates());
    }

    @Test
    void releasingWhileAnotherThreadAddsLosesNothing() throws InterruptedException {
        final IntOpenHashSet handedOver = new IntOpenHashSet();
        final HeldChanges held = new HeldChanges((cx, cz, positions, sections) -> handedOver.addAll(positions));
        final Thread adder = new Thread(() -> {
            for (int i = 0; i < 50_000; ++i) {
                held.add(i & 15, i >> 8, i >> 4 & 15);
            }
        });
        adder.start();
        while (adder.isAlive()) {
            held.releaseAll();
        }
        adder.join();
        held.releaseAll();
        assertEquals(50_000, handedOver.size());
    }

    @Test
    void swapsMayBeMisreadOnlyWhereWorkersRun() throws ReflectiveOperationException {
        final WorldLightManager manager = stoppedServerManager();
        manager.queueBlockChange(1, 64, 1);
        manager.releaseHeldChanges();
        final int before = manager.finishedTasks();
        assertFalse(manager.mayHaveMisread(0, 0, before));
        final LightQueue queue = queue(manager, "blockQueue");
        final ChunkTasks task = queue.removeFirstTask();
        assertTrue(manager.mayHaveMisread(1, 0, before));
        assertFalse(manager.mayHaveMisread(9, 0, before));
        queue.completeTask(task);
        assertTrue(manager.mayHaveMisread(0, 0, before), "the task ended after the count was taken");
        assertFalse(manager.mayHaveMisread(0, 0, manager.finishedTasks()));
    }

    /** Stopped, so no worker takes what a test is about to count. */
    private static WorldLightManager stoppedServerManager() {
        final WorldLightManager manager = new WorldLightManager(MCBootstrap.createStubWorld(false), true, true);
        manager.shutdown();
        return manager;
    }

    private static LightQueue queue(final WorldLightManager manager, final String name) throws ReflectiveOperationException {
        final Field field = WorldLightManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return (LightQueue) field.get(manager);
    }

    @Test
    void neighboringEdgeWorkBlocksSaveButDistantWorkDoesNot() {
        final WorldLightManager manager = new WorldLightManager(MCBootstrap.createStubWorld(true), true, true);
        try {
            manager.queueEdgeChecks(1, 1);
            assertTrue(manager.hasUnsettledLightValues(0, 0));
            assertFalse(manager.hasUnsettledLightValues(-1, -1));
            assertFalse(manager.awaitPendingWork(0, 0));
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void clientBudgetStopsBetweenTasksAndResumesNextTick() {
        final WorldLightManager manager = new WorldLightManager(MCBootstrap.createStubWorld(true), true, true);
        try {
            manager.queueEdgeChecks(0, 0);
            final AtomicLong clock = new AtomicLong();
            manager.drainClientLight(() -> clock.getAndAdd(3_000_000L));
            assertTrue(manager.hasChunkPendingLight(0, 0), "one of the two lanes must remain after the shared deadline");
            manager.drainClientLight(() -> clock.getAndAdd(3_000_000L));
            assertFalse(manager.hasChunkPendingLight(0, 0));
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void chunkWithPendingLightIsNotSent() {
        final WorldLightManager manager = new WorldLightManager(MCBootstrap.createStubWorld(true), true, true);
        try {
            final TestChunk chunk = new TestChunk(null, 0);
            chunk.setLightUsable(true);
            manager.registerChunk(chunk);
            assertTrue(manager.isReadyToSend(0, 0));
            manager.queueEdgeChecks(0, 0);
            assertFalse(manager.isReadyToSend(0, 0), "1.7.10 cannot correct a chunk once sent");
        } finally {
            manager.shutdown();
        }
    }
}
