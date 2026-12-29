package ac.grim.grimac.utils.latency;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.blockeffects.CompensatedGeysers;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.ChunkSectionCache;
import ac.grim.grimac.utils.chunks.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_16.Chunk_v1_9;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.PaletteType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CompensatedWorldChunksTest {
    @BeforeAll
    static void initialize() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @Test
    void disconnectIterationAndUpdatesUseTheSamePerPlayerMonitor() throws ReflectiveOperationException {
        CompensatedWorld world = new CompensatedWorld(GrimPlayerFixture.player());
        Column column = mock(Column.class);
        when(column.chunks()).thenAnswer(invocation -> {
            assertTrue(Thread.holdsLock(world.chunks));
            return new BaseChunk[0];
        });
        world.chunks.compute(0L, (key, previous) -> {
            assertTrue(Thread.holdsLock(world.chunks));
            return column;
        });

        ChunkSectionCache.releaseSharedSections(world);
        verify(column).chunks();
        assertSame(column, world.getChunk(0, 0));
    }

    @Test
    void worldChangeReleasesCurrentColumnsAndAllowsReuse() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        GrimPlayerFixture.set(player, "compensatedGeysers", mock(CompensatedGeysers.class));
        CompensatedWorld world = new CompensatedWorld(player);
        ChunkSectionCache.SharedRef ref = ChunkSectionCache.internRef(
                new Chunk_v1_9(0, PaletteType.CHUNK.create()));
        Column previous = new Column(-1, 2, new BaseChunk[]{ref.section()}, new long[]{ref.key()}, 0);
        world.chunks.put(CompensatedWorld.chunkPositionToLong(-1, 2), previous);
        assertTrue(world.isChunkLoaded(-1, 2));

        world.clearChunks();
        assertEquals(0L, previous.sectionKeys()[0]);
        assertFalse(world.isChunkLoaded(-1, 2));
        assertNull(world.getChunk(-1, 2));

        Column next = new Column(-1, 2, new BaseChunk[1], new long[1], 0);
        world.addToCache(next, -1, 2, null);
        assertSame(next, world.getChunk(-1, 2));
        world.removeChunkLater(-1, 2);
        assertFalse(world.isChunkLoaded(-1, 2));
    }
}
