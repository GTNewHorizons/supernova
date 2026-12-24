package com.mitchej123.supernova.light;

import com.mitchej123.supernova.util.CoordinateUtils;
import com.mitchej123.supernova.util.WorldUtil;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;

final class HeldChanges {

    interface Target {

        void queueChanges(int cx, int cz, IntOpenHashSet positions, Boolean[] sections);
    }

    private final Long2ObjectLinkedOpenHashMap<InitialLightCoordinator.Changes> byChunk = new Long2ObjectLinkedOpenHashMap<>();
    private final Target target;

    HeldChanges(final Target target) {
        this.target = target;
    }

    synchronized void add(final int x, final int y, final int z) {
        final InitialLightCoordinator.Changes changes = this.changes(x >> 4, z >> 4);
        if (changes.positions == null) changes.positions = new IntOpenHashSet();
        changes.positions.add((x & 15) | ((z & 15) << 4) | (y << 8));
    }

    synchronized void addSection(final int cx, final int sectionY, final int cz, final boolean empty) {
        final InitialLightCoordinator.Changes changes = this.changes(cx, cz);
        if (changes.sections == null) changes.sections = new Boolean[WorldUtil.getTotalSections()];
        changes.sections[sectionY - WorldUtil.getMinSection()] = empty;
    }

    // The hand-over stays inside the monitor, or a change is briefly in neither place and the chunk looks settled.
    synchronized void release(final long key) {
        final InitialLightCoordinator.Changes changes = this.byChunk.remove(key);
        if (changes != null) this.handOver(key, changes);
    }

    synchronized void releaseAll() {
        if (this.byChunk.isEmpty()) return;
        for (final Long2ObjectMap.Entry<InitialLightCoordinator.Changes> entry : this.byChunk.long2ObjectEntrySet()) {
            this.handOver(entry.getLongKey(), entry.getValue());
        }
        this.byChunk.clear();
    }

    synchronized void drop(final long key) {
        this.byChunk.remove(key);
    }

    private InitialLightCoordinator.Changes changes(final int cx, final int cz) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        InitialLightCoordinator.Changes changes = this.byChunk.get(key);
        if (changes == null) {
            changes = new InitialLightCoordinator.Changes();
            this.byChunk.put(key, changes);
        }
        return changes;
    }

    private void handOver(final long key, final InitialLightCoordinator.Changes changes) {
        this.target.queueChanges(CoordinateUtils.getChunkX(key), CoordinateUtils.getChunkZ(key), changes.positions, changes.sections);
    }
}
