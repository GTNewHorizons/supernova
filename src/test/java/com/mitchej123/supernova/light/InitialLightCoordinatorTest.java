package com.mitchej123.supernova.light;

import com.mitchej123.supernova.light.InitialLightCoordinator.Generation;
import com.mitchej123.supernova.light.InitialLightCoordinator.Publisher;
import com.mitchej123.supernova.light.engine.MCBootstrap;
import com.mitchej123.supernova.util.CoordinateUtils;
import net.minecraft.world.chunk.Chunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.mitchej123.supernova.light.InitialLightCoordinator.BLOCK;
import static com.mitchej123.supernova.light.InitialLightCoordinator.SKY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InitialLightCoordinatorTest {

    private static final int CX = 3;
    private static final int CZ = 5;
    private static final long KEY = CoordinateUtils.getChunkKey(CX, CZ);


    private static final class RecordingPublisher implements Publisher {

        final ConcurrentHashMap<Chunk, Boolean> usable = new ConcurrentHashMap<>();
        final ConcurrentHashMap<Chunk, Boolean> ready = new ConcurrentHashMap<>();
        final AtomicInteger publishes = new AtomicInteger();
        int copies;
        int failingCopies;
        RuntimeException readyFailure;
        Runnable duringCopy = () -> {};

        @Override
        public void beginGeneration(Chunk chunk) {
            usable.put(chunk, false);
            ready.put(chunk, false);
        }

        @Override
        public void markUsable(Chunk chunk) {
            usable.put(chunk, true);
        }

        @Override
        public void syncToVanilla(Chunk chunk) {
            duringCopy.run();
            if (++copies <= failingCopies) throw new IllegalStateException("copy");
        }

        @Override
        public void markReady(Chunk chunk) {
            ready.put(chunk, true);
            publishes.incrementAndGet();
            if (readyFailure != null) throw readyFailure;
        }

        boolean isReady(Chunk chunk) {
            return Boolean.TRUE.equals(ready.get(chunk));
        }
    }

    private LightQueue skyQueue;
    private LightQueue blockQueue;
    private RecordingPublisher publisher;
    private ConcurrentHashMap<Long, Chunk> loaded;
    private InitialLightCoordinator coordinator;

    @BeforeEach
    void setup() {
        skyQueue = new LightQueue();
        blockQueue = new LightQueue();
        publisher = new RecordingPublisher();
        loaded = new ConcurrentHashMap<>();
        coordinator = new InitialLightCoordinator(skyQueue, blockQueue, publisher, loaded::get);
    }

    private void propagate(LightQueue queue, int lane) {
        final ChunkTasks task = queue.removeFirstInitialLightTask();
        assertNotNull(task, "propagation task must be queued");
        coordinator.completePropagation(task, lane);
        queue.completeTask(task);
    }

    private void reconcileEdges(LightQueue queue, int lane) {
        final ChunkTasks task = queue.removeFirstTask();
        assertNotNull(task, "edge task must be queued once every lane has propagated");
        coordinator.completeEdges(task, lane);
        queue.completeTask(task);
    }

    private Chunk loadedChunk() {
        final Chunk chunk = MCBootstrap.allocate(Chunk.class);
        loaded.put(KEY, chunk);
        return chunk;
    }

    @Test
    void publishesOnlyAfterBothLanesFinishBothPhases() {
        final Chunk chunk = loadedChunk();
        coordinator.queue(CX, CZ, chunk);

        propagate(skyQueue, SKY);
        assertFalse(publisher.isReady(chunk), "one lane propagated is not enough");
        assertFalse(Boolean.TRUE.equals(publisher.usable.get(chunk)), "usable waits for every lane too");

        propagate(blockQueue, BLOCK);
        assertTrue(publisher.usable.get(chunk), "both lanes propagated; neighbors may seed from it");
        assertFalse(publisher.isReady(chunk), "but seams are not reconciled yet");

        reconcileEdges(skyQueue, SKY);
        assertFalse(publisher.isReady(chunk));

        reconcileEdges(blockQueue, BLOCK);
        assertTrue(publisher.isReady(chunk));
        assertEquals(1, publisher.publishes.get());
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2 })
    void failedLightCopyStillPublishes(int failingCopies) {
        final Chunk chunk = loadedChunk();
        publisher.failingCopies = failingCopies;
        final Generation generation = coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        propagate(blockQueue, BLOCK);
        reconcileEdges(skyQueue, SKY);
        reconcileEdges(blockQueue, BLOCK);

        assertEquals(2, publisher.copies);
        assertTrue(publisher.isReady(chunk));
        assertTrue(generation.done.isDone());
        assertTrue(generation.published);
        assertFalse(coordinator.hasPending(KEY));
    }

    @Test
    void relightDuringTheCopyWins() {
        final Chunk chunk = loadedChunk();
        final Generation first = coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        propagate(blockQueue, BLOCK);
        reconcileEdges(skyQueue, SKY);
        publisher.duringCopy = () -> coordinator.queue(CX, CZ, chunk);
        reconcileEdges(blockQueue, BLOCK);

        assertFalse(first.published);
        assertTrue(first.done.isDone());
        assertFalse(publisher.isReady(chunk));
        assertTrue(coordinator.hasPending(KEY), "the relight still has to run");
    }

    @Test
    void chunkUnloadedDuringTheCopyIsNotPublished() {
        final Chunk chunk = loadedChunk();
        final Generation generation = coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        propagate(blockQueue, BLOCK);
        reconcileEdges(skyQueue, SKY);
        publisher.duringCopy = () -> loaded.remove(KEY);
        reconcileEdges(blockQueue, BLOCK);

        assertFalse(generation.published);
        assertTrue(generation.done.isDone());
        assertFalse(publisher.isReady(chunk));
        assertFalse(coordinator.hasPending(KEY));
    }

    @Test
    void failureWhileMarkingReadyReleasesWaiters() {
        final Chunk chunk = loadedChunk();
        publisher.readyFailure = new IllegalStateException("render listener");
        final Generation generation = coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        propagate(blockQueue, BLOCK);
        reconcileEdges(skyQueue, SKY);

        assertSame(publisher.readyFailure, assertThrows(IllegalStateException.class, () -> reconcileEdges(blockQueue, BLOCK)));
        assertTrue(generation.done.isDone());
        assertTrue(generation.published);
        assertFalse(coordinator.hasPending(KEY));
    }

    @Test
    void chunkUnloadedBeforeTheLastLaneNeverPublishes() {
        final Chunk chunk = loadedChunk();
        coordinator.queue(CX, CZ, chunk);

        coordinator.completePropagation(skyQueue.removeFirstInitialLightTask(), SKY);
        loaded.remove(KEY);
        coordinator.completePropagation(blockQueue.removeFirstInitialLightTask(), BLOCK);

        assertEquals(0, publisher.publishes.get(), "a chunk that left the world must not be published");
        assertFalse(publisher.isReady(chunk));
        assertFalse(coordinator.hasPending(KEY), "and the generation must not leak");
    }

    @Test
    void supersededGenerationCanNeverPublish() throws Exception {
        final Chunk chunk = loadedChunk();
        final Generation first = coordinator.queue(CX, CZ, chunk);
        final ChunkTasks stale = skyQueue.removeFirstInitialLightTask();

        coordinator.queue(CX, CZ, chunk);
        first.done.get(1, TimeUnit.SECONDS);
        assertFalse(first.published, "the superseded generation resolves unpublished");

        coordinator.completePropagation(stale, SKY);
        coordinator.completePropagation(blockQueue.removeFirstInitialLightTask(), BLOCK);
        assertEquals(0, publisher.publishes.get(), "a stale lane completion must not advance the replacement");
    }

    @Test
    void removeChunkDropsTheGenerationAndResolvesItsWaiters() throws Exception {
        final Chunk chunk = loadedChunk();
        final Generation generation = coordinator.queue(CX, CZ, chunk);
        assertTrue(coordinator.hasPending(KEY));

        coordinator.removeChunk(CX, CZ);

        generation.done.get(1, TimeUnit.SECONDS);
        assertFalse(generation.published);
        assertFalse(coordinator.hasPending(KEY));
        assertEquals(0, publisher.publishes.get());
    }

    @Test
    void relightAfterUnloadStartsCleanly() {
        final Chunk chunk = loadedChunk();
        coordinator.queue(CX, CZ, chunk);
        coordinator.removeChunk(CX, CZ);

        coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        propagate(blockQueue, BLOCK);
        reconcileEdges(skyQueue, SKY);
        reconcileEdges(blockQueue, BLOCK);

        assertEquals(1, publisher.publishes.get(), "a relight queued after an unload must still be able to publish");
    }

    private static int packed(int x, int y, int z) {
        return (x & 15) | ((z & 15) << 4) | (y << 8);
    }

    private ChunkTasks changes(LightQueue queue, int x, int y, int z) {
        queue.queueBlockChange((CX << 4) + x, y, (CZ << 4) + z);
        final ChunkTasks task = queue.removeFirstBlockChangeTask();
        assertNotNull(task);
        return task;
    }

    private boolean defer(LightQueue queue, ChunkTasks task, int lane) {
        final boolean deferred = coordinator.deferChanges(task, lane);
        queue.completeTask(task);
        return deferred;
    }

    @Test
    void storedChangesReachTheLaneThatOfferedThem() {
        final Chunk chunk = loadedChunk();
        coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);

        assertTrue(defer(skyQueue, changes(skyQueue, 1, 64, 2), SKY));
        assertTrue(skyQueue.isEmpty());
        skyQueue.queueSectionChange(CX, 5, CZ, false);
        assertTrue(defer(skyQueue, skyQueue.removeFirstTask(), SKY));

        propagate(blockQueue, BLOCK);

        final ChunkTasks sky = skyQueue.removeFirstBlockChangeTask();
        assertNotNull(sky, "stored changes must be queued again");
        assertTrue(sky.edgePass);
        assertTrue(sky.changedPositions.contains(packed(1, 64, 2)));
        assertEquals(Boolean.FALSE, sky.changedSectionSet[5]);

        final ChunkTasks block = blockQueue.removeFirstTask();
        assertNull(block.changedPositions, "the block lane stored nothing");
        assertNull(block.changedSectionSet);
    }

    @Test
    void storedChangesReachTheBlockLaneWhenItPropagatesFirst() {
        final Chunk chunk = loadedChunk();
        coordinator.queue(CX, CZ, chunk);
        propagate(blockQueue, BLOCK);
        assertTrue(defer(blockQueue, changes(blockQueue, 3, 70, 4), BLOCK));
        propagate(skyQueue, SKY);

        assertTrue(blockQueue.removeFirstBlockChangeTask().changedPositions.contains(packed(3, 70, 4)));
        assertNull(skyQueue.removeFirstTask().changedPositions);
    }

    @Test
    void storedChangesMergeWithNewerQueuedOnes() {
        final Chunk chunk = loadedChunk();
        coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        skyQueue.queueBlockChange(CX << 4, 1, CZ << 4);
        skyQueue.queueSectionChange(CX, 2, CZ, false);
        skyQueue.queueSectionChange(CX, 3, CZ, false);
        assertTrue(defer(skyQueue, skyQueue.removeFirstTask(), SKY));
        skyQueue.queueBlockChange(CX << 4, 9, CZ << 4);
        skyQueue.queueSectionChange(CX, 2, CZ, true);

        propagate(blockQueue, BLOCK);

        assertEquals(1, skyQueue.size());
        final ChunkTasks task = skyQueue.removeFirstTask();
        assertTrue(task.changedPositions.contains(packed(0, 1, 0)));
        assertTrue(task.changedPositions.contains(packed(0, 9, 0)));
        assertEquals(Boolean.TRUE, task.changedSectionSet[2], "the queued state is newer than the stored one");
        assertEquals(Boolean.FALSE, task.changedSectionSet[3]);
    }

    @Test
    void supersededGenerationDropsStoredChanges() {
        final Chunk chunk = loadedChunk();
        coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        assertTrue(defer(skyQueue, changes(skyQueue, 1, 64, 2), SKY));

        coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        propagate(blockQueue, BLOCK);

        assertNull(skyQueue.removeFirstTask().changedPositions);
    }

    @Test
    void changesAfterPropagationAreNotStored() {
        final Chunk chunk = loadedChunk();
        coordinator.queue(CX, CZ, chunk);
        propagate(skyQueue, SKY);
        propagate(blockQueue, BLOCK);
        skyQueue.removeFirstTask();

        assertFalse(defer(skyQueue, changes(skyQueue, 1, 64, 2), SKY));
    }

    @Test
    void changesWithoutAGenerationAreNotStored() {
        loadedChunk();
        assertFalse(defer(skyQueue, changes(skyQueue, 1, 64, 2), SKY));
    }

    @Nested
    class LaneCountdown {

        private Generation bothLanes(long generation) {
            return new Generation(generation, SKY | BLOCK, null);
        }

        @Test
        void propagationThenEdgesAcrossBothLanes() {
            final Generation g = bothLanes(7);

            assertEquals(Generation.Result.WAITING, g.completePropagation(7, SKY));
            assertEquals(Generation.Result.PROPAGATION_DONE, g.completePropagation(7, BLOCK));
            assertEquals(Generation.Result.WAITING, g.completeEdges(7, SKY));
            assertEquals(Generation.Result.EDGES_DONE, g.completeEdges(7, BLOCK));
        }

        @Test
        void staleGenerationsAreIgnored() {
            final Generation g = bothLanes(7);

            assertEquals(Generation.Result.IGNORED, g.completePropagation(6, SKY), "a superseded relight must not advance its replacement");
            assertEquals(Generation.Result.WAITING, g.completePropagation(7, SKY));
            assertEquals(Generation.Result.IGNORED, g.completePropagation(8, BLOCK), "a generation that does not exist yet must not advance it either");
        }

        @Test
        void duplicateLaneCompletionIsIgnored() {
            final Generation g = bothLanes(7);

            assertEquals(Generation.Result.WAITING, g.completePropagation(7, SKY));
            assertEquals(Generation.Result.IGNORED, g.completePropagation(7, SKY));
            assertEquals(Generation.Result.PROPAGATION_DONE, g.completePropagation(7, BLOCK));
            assertEquals(Generation.Result.IGNORED, g.completePropagation(7, BLOCK));
        }

        @Test
        void edgesBeforePropagationAreIgnored() {
            final Generation g = bothLanes(7);

            assertEquals(Generation.Result.IGNORED, g.completeEdges(7, SKY));
            g.completePropagation(7, SKY);
            assertEquals(Generation.Result.IGNORED, g.completeEdges(7, SKY), "one lane propagated is not enough to start the edge phase");
        }

        @Test
        void concurrentLanesTransitionExactlyOnce() throws Exception {
            final int[] lanes = { SKY, SKY, BLOCK };
            final Map<Generation.Result, Integer> expected = Map.of(Generation.Result.WAITING, 1, Generation.Result.IGNORED, 1, Generation.Result.PROPAGATION_DONE, 1);
            for (int round = 0; round < 200; round++) {
                final Generation g = bothLanes(21);
                final Map<Generation.Result, Integer> seen = new EnumMap<>(Generation.Result.class);
                final CountDownLatch start = new CountDownLatch(1);
                final Thread[] threads = new Thread[lanes.length];
                for (int i = 0; i < lanes.length; i++) {
                    final int lane = lanes[i];
                    threads[i] = new Thread(() -> {
                        try {
                            start.await();
                        } catch (final InterruptedException e) {
                            return;
                        }
                        final Generation.Result result = g.completePropagation(21, lane);
                        synchronized (seen) {
                            seen.merge(result, 1, Integer::sum);
                        }
                    });
                    threads[i].start();
                }
                start.countDown();
                for (final Thread thread : threads) thread.join();

                assertEquals(expected, seen, "round " + round);
            }
        }

        /** Nether/End: no sky lane. */
        @Test
        void singleLaneWorldCompletes() {
            final Generation g = new Generation(12, BLOCK, null);

            assertEquals(Generation.Result.IGNORED, g.completePropagation(12, SKY), "a lane this world does not run must not count");
            assertEquals(Generation.Result.PROPAGATION_DONE, g.completePropagation(12, BLOCK));
            assertEquals(Generation.Result.EDGES_DONE, g.completeEdges(12, BLOCK));
        }

        @Test
        void invalidGenerationsAndLaneMasksThrow() {
            assertThrows(IllegalArgumentException.class, () -> new Generation(0, SKY, null), "0 is the not-a-generation sentinel");
            assertThrows(IllegalArgumentException.class, () -> new Generation(1, 0, null));
            assertThrows(IllegalArgumentException.class, () -> bothLanes(1).completePropagation(1, 0));
            assertThrows(IllegalArgumentException.class, () -> bothLanes(1).completePropagation(1, SKY | BLOCK), "lanes complete one at a time");
        }
    }
}
