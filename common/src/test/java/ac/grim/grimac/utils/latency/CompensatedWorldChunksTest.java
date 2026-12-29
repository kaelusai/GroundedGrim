package ac.grim.grimac.utils.latency;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.blockeffects.CompensatedGeysers;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.ChunkSectionCache;
import ac.grim.grimac.utils.chunks.Column;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_16.Chunk_v1_9;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.PaletteType;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import io.netty.channel.Channel;
import io.netty.channel.DefaultEventLoop;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CompensatedWorldChunksTest {

    private static Map<Long, ?> cacheEntries;

    @BeforeAll
    static void initialize() throws ReflectiveOperationException {
        GrimPlayerFixture.initializePacketEvents();
        Field entriesField = ChunkSectionCache.class.getDeclaredField("entries");
        entriesField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Long, ?> map = (Map<Long, ?>) entriesField.get(null);
        cacheEntries = map;
    }

    @AfterEach
    void clearStaticEntries() {
        cacheEntries.clear();
    }

    private static Chunk_v1_9 nonEmptySection(int uniqueX, int uniqueY) {
        DataPalette palette = PaletteType.CHUNK.create();
        palette.palette.stateToId(0);
        Chunk_v1_9 section = new Chunk_v1_9(0, palette);
        int stoneId = WrappedBlockState.getDefaultState(CompensatedWorld.blockVersion, StateTypes.STONE).getGlobalId();
        section.set(uniqueX & 15, uniqueY & 15, 0, stoneId);
        assertFalse(section.isEmpty());
        return section;
    }

    @Test
    void worldChangeReleasesNonEmptyEntriesFromCacheAndAllowsReuse() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        GrimPlayerFixture.set(player, "compensatedGeysers", mock(CompensatedGeysers.class));
        CompensatedWorld world = new CompensatedWorld(player);

        ChunkSectionCache.SharedRef ref = ChunkSectionCache.internRef(nonEmptySection(1, 2));
        assertTrue(cacheEntries.containsKey(ref.key()));

        Column previous = new Column(-1, 2, new BaseChunk[]{ref.section()}, new long[]{ref.key()}, 0);
        world.chunks.put(CompensatedWorld.chunkPositionToLong(-1, 2), previous);
        assertTrue(world.isChunkLoaded(-1, 2));

        world.clearChunks();
        assertEquals(0L, previous.sectionKeys()[0]);
        assertFalse(cacheEntries.containsKey(ref.key()));
        assertFalse(world.isChunkLoaded(-1, 2));
        assertNull(world.getChunk(-1, 2));

        Column next = new Column(-1, 2, new BaseChunk[1], new long[1], 0);
        world.addToCache(next, -1, 2, null);
        assertSame(next, world.getChunk(-1, 2));
        world.removeChunkLater(-1, 2);
        assertFalse(world.isChunkLoaded(-1, 2));
    }

    @Test
    void closeAndClearChunksRejectsLateInsertionsAndPreventsDoubleRelease() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        GrimPlayerFixture.set(player, "compensatedGeysers", mock(CompensatedGeysers.class));
        CompensatedWorld world = new CompensatedWorld(player);

        // Two players share the same non-empty section (refs == 2)
        ChunkSectionCache.SharedRef ref1 = ChunkSectionCache.internRef(nonEmptySection(3, 4));
        ChunkSectionCache.SharedRef ref2 = ChunkSectionCache.internRef(nonEmptySection(3, 4));
        assertEquals(ref1.key(), ref2.key());

        Column column = new Column(0, 0, new BaseChunk[]{ref1.section()}, new long[]{ref1.key()}, 0);
        world.chunks.put(CompensatedWorld.chunkPositionToLong(0, 0), column);

        world.closeAndClearChunks();
        assertTrue(world.isClosed());
        assertFalse(world.isChunkLoaded(0, 0));
        // Second release on the same column must be a no-op so the second holder keeps its entry alive
        ChunkSectionCache.releaseColumnSections(column);
        assertTrue(cacheEntries.containsKey(ref1.key()));

        // A late addToCache after disconnect must not repopulate the map
        Column late = new Column(5, 5, new BaseChunk[1], new long[1], 0);
        world.addToCache(late, 5, 5, null);
        assertFalse(world.isChunkLoaded(5, 5));

        ChunkSectionCache.release(ref2.key(), ref2.section());
        assertFalse(cacheEntries.containsKey(ref1.key()));
    }

    @Test
    void detachAndReleaseDoNotDoubleDecrementSharedRef() {
        ChunkSectionCache.SharedRef ref1 = ChunkSectionCache.internRef(nonEmptySection(7, 8));
        ChunkSectionCache.SharedRef ref2 = ChunkSectionCache.internRef(nonEmptySection(7, 8));
        Column column = new Column(0, 0, new BaseChunk[]{ref1.section()}, new long[]{ref1.key()}, 0);

        BaseChunk detached = ChunkSectionCache.detachSectionForWrite(column, 0, ref1.section());
        assertNotSame(ref1.section(), detached);
        assertEquals(0L, column.sectionKeys()[0]);
        assertTrue(cacheEntries.containsKey(ref1.key()));

        // Calling release after detach must not decrement the other holder's ref
        ChunkSectionCache.releaseColumnSections(column);
        assertTrue(cacheEntries.containsKey(ref1.key()));

        ChunkSectionCache.release(ref2.key(), ref2.section());
        assertFalse(cacheEntries.containsKey(ref1.key()));
    }

    @Test
    void releaseClearsSectionSlotSoDetachNeverReturnsReleasedSharedSection() {
        ChunkSectionCache.SharedRef ref1 = ChunkSectionCache.internRef(nonEmptySection(9, 10));
        ChunkSectionCache.SharedRef ref2 = ChunkSectionCache.internRef(nonEmptySection(9, 10));
        Column column = new Column(0, 0, new BaseChunk[]{ref1.section()}, new long[]{ref1.key()}, 0);

        ChunkSectionCache.releaseColumnSections(column);
        assertEquals(0L, column.sectionKeys()[0]);
        assertNull(column.chunks()[0]);
        assertNull(ChunkSectionCache.detachSectionForWrite(column, 0, ref1.section()));
        assertTrue(cacheEntries.containsKey(ref1.key()));

        ChunkSectionCache.release(ref2.key(), ref2.section());
        assertFalse(cacheEntries.containsKey(ref1.key()));
    }

    @Test
    void latencyUtilsPreservesMonotonicQueueOrderAndSkipsUnregisteredChannel() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        player.lastTransactionReceived.set(9);
        LatencyUtils latencyUtils = new LatencyUtils(player);

        List<Integer> executed = new ArrayList<>();
        latencyUtils.addRealTimeTask(12, () -> executed.add(12));
        latencyUtils.addRealTimeTask(10, () -> executed.add(10));

        latencyUtils.handleNettySyncTransaction(10);
        assertEquals(List.of(10), executed);

        latencyUtils.handleNettySyncTransaction(12);
        assertEquals(List.of(10, 12), executed);

        // An unregistered Netty Channel must not execute already-acked tasks inline on the caller thread
        Channel unregistered = mock(Channel.class);
        when(unregistered.isRegistered()).thenReturn(false);
        User user = mock(User.class);
        when(user.getChannel()).thenReturn(unregistered);
        GrimPlayerFixture.set(player, "user", user);
        player.lastTransactionReceived.set(20);

        AtomicBoolean ranInline = new AtomicBoolean(false);
        latencyUtils.addRealTimeTask(20, () -> ranInline.set(true));
        assertFalse(ranInline.get());
    }

    @Test
    void latencyUtilsMarshalsOffThreadTasksToEventLoopWhileKeepingInLoopFifo() throws Exception {
        DefaultEventLoop eventLoop = new DefaultEventLoop();
        try {
            Channel channel = mock(Channel.class);
            when(channel.isRegistered()).thenReturn(true);
            when(channel.eventLoop()).thenReturn(eventLoop);

            User user = mock(User.class);
            when(user.getChannel()).thenReturn(channel);

            GrimPlayer player = GrimPlayerFixture.player();
            GrimPlayerFixture.set(player, "user", user);
            LatencyUtils latencyUtils = new LatencyUtils(player);
            player.lastTransactionSent.set(10);
            player.lastTransactionReceived.set(10);

            AtomicReference<Thread> loopThread = new AtomicReference<>();
            CountDownLatch loopKnown = new CountDownLatch(1);
            eventLoop.execute(() -> {
                loopThread.set(Thread.currentThread());
                loopKnown.countDown();
            });
            assertTrue(loopKnown.await(5, TimeUnit.SECONDS));

            // Off-thread addRealTimeTask must NOT run inline on the caller thread
            AtomicReference<Thread> taskThread = new AtomicReference<>();
            CountDownLatch ranOnLoop = new CountDownLatch(1);
            latencyUtils.addRealTimeTask(10, () -> {
                taskThread.set(Thread.currentThread());
                ranOnLoop.countDown();
            });
            assertTrue(ranOnLoop.await(5, TimeUnit.SECONDS));
            assertSame(loopThread.get(), taskThread.get());
            assertNotSame(Thread.currentThread(), taskThread.get());

            // In-loop addRealTimeTask must run inline immediately to preserve FIFO with subsequent writes
            List<String> order = new ArrayList<>();
            CountDownLatch fifoDone = new CountDownLatch(1);
            eventLoop.execute(() -> {
                latencyUtils.addRealTimeTask(10, () -> order.add("first"));
                order.add("second");
                fifoDone.countDown();
            });
            assertTrue(fifoDone.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("first", "second"), order);
        } finally {
            eventLoop.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
    }

    @Test
    void concurrentLookupsUpdatesAndWorldClearsNeverHangOrThrow() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        GrimPlayerFixture.set(player, "compensatedGeysers", mock(CompensatedGeysers.class));
        CompensatedWorld world = new CompensatedWorld(player);

        ExecutorService pool = Executors.newFixedThreadPool(3);
        AtomicBoolean stop = new AtomicBoolean(false);
        try {
            Future<?> writer = pool.submit(() -> {
                for (int i = 0; i < 2000; i++) {
                    int cx = i & 63;
                    int cz = (i >> 3) & 63;
                    Column col = new Column(cx, cz, new BaseChunk[1], new long[1], 0);
                    world.addToCache(col, cx, cz, null);
                    if ((i & 7) == 0) {
                        world.removeChunkLater(cx, cz);
                    }
                }
                stop.set(true);
            });

            Future<?> reader = pool.submit(() -> {
                int i = 0;
                while (!stop.get()) {
                    world.getChunk(i & 63, (i >> 3) & 63);
                    world.isChunkLoaded((i + 1) & 63, (i >> 3) & 63);
                    i++;
                }
            });

            Future<?> clearer = pool.submit(() -> {
                while (!stop.get()) {
                    world.clearChunks();
                    ChunkSectionCache.releaseSharedSections(world);
                }
            });

            writer.get(10, TimeUnit.SECONDS);
            reader.get(10, TimeUnit.SECONDS);
            clearer.get(10, TimeUnit.SECONDS);
        } finally {
            stop.set(true);
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
