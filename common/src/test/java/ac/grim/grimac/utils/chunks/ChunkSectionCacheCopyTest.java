package ac.grim.grimac.utils.chunks;

import ac.grim.grimac.testutil.GrimPlayerFixture;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_16.Chunk_v1_9;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.PaletteType;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.SingletonPalette;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class ChunkSectionCacheCopyTest {
    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @AfterEach
    void restoreVersion() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
    }

    @Test
    void copyingEmptyV118SectionPrimesAirAtPaletteZero() {
        int stoneId = WrappedBlockState.getDefaultState(ClientVersion.V_1_21_4, StateTypes.STONE).getGlobalId();
        Chunk_v1_18 emptySource = new Chunk_v1_18(ClientVersion.V_1_21_4, 0, 0,
                new DataPalette(new SingletonPalette(0), null, PaletteType.CHUNK), null);

        BaseChunk copied = ChunkSectionCache.copySection(emptySource);
        assertInstanceOf(Chunk_v1_18.class, copied);
        assertTrue(copied.isEmpty());

        copied.set(5, 6, 7, stoneId);
        Chunk_v1_18 modern = (Chunk_v1_18) copied;
        assertFalse(modern.isEmpty());
        assertEquals(1, modern.getBlockCount());
        assertEquals(stoneId, modern.getBlockId(5, 6, 7));
        assertEquals(0, modern.getBlockId(0, 0, 0));
        assertEquals(0, modern.getBlockId(15, 15, 15));
    }

    @Test
    void copyingEmptyV19SectionPrimesAirAtPaletteZero() {
        int stoneId = WrappedBlockState.getDefaultState(ClientVersion.V_1_21_4, StateTypes.STONE).getGlobalId();
        Chunk_v1_9 emptySource = new Chunk_v1_9(0, PaletteType.CHUNK.create());
        emptySource.set(0, 0, 0, 0);

        BaseChunk copied = ChunkSectionCache.copySection(emptySource);
        assertInstanceOf(Chunk_v1_9.class, copied);
        assertTrue(copied.isEmpty());

        copied.set(3, 4, 5, stoneId);
        assertFalse(copied.isEmpty());
        assertEquals(stoneId, copied.getBlockId(3, 4, 5));
        assertEquals(0, copied.getBlockId(0, 0, 0));
    }

    @Test
    void copyingSolidSingletonSectionPreservesBlockCountAndIsNotEmpty() {
        int stoneId = WrappedBlockState.getDefaultState(ClientVersion.V_1_21_4, StateTypes.STONE).getGlobalId();
        Chunk_v1_18 solidSource = new Chunk_v1_18(ClientVersion.V_1_21_4, 4096, 0,
                new DataPalette(new SingletonPalette(stoneId), null, PaletteType.CHUNK), null);

        Chunk_v1_18 copied = (Chunk_v1_18) ChunkSectionCache.copySection(solidSource);
        assertFalse(copied.isEmpty());
        assertEquals(4096, copied.getBlockCount());
        assertEquals(stoneId, copied.getBlockId(0, 0, 0));
        assertEquals(stoneId, copied.getBlockId(8, 8, 8));
        assertEquals(stoneId, copied.getBlockId(15, 15, 15));
    }

    @Test
    void copyingMixedSectionWithOriginNonAirPreservesExactBlockAndFluidCounts() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_26_1);
        int stoneId = WrappedBlockState.getDefaultState(ClientVersion.V_26_1, StateTypes.STONE).getGlobalId();
        int waterId = WrappedBlockState.getDefaultState(ClientVersion.V_26_1, StateTypes.WATER).getGlobalId();
        int caveAirId = WrappedBlockState.getDefaultState(ClientVersion.V_26_1, StateTypes.CAVE_AIR).getGlobalId();

        Chunk_v1_18 source = new Chunk_v1_18(ClientVersion.V_26_1, 0, 0, PaletteType.CHUNK.create(), null);
        source.set(0, 0, 0, 0);
        source.set(0, 0, 0, stoneId);
        source.set(1, 0, 0, waterId);
        source.set(2, 0, 0, caveAirId);

        Chunk_v1_18 copied = (Chunk_v1_18) ChunkSectionCache.copySection(source);
        assertEquals(2, copied.getBlockCount());
        assertEquals(1, copied.getFluidCount());
        assertFalse(copied.isEmpty());
        assertEquals(stoneId, copied.getBlockId(0, 0, 0));
        assertEquals(waterId, copied.getBlockId(1, 0, 0));
        assertEquals(caveAirId, copied.getBlockId(2, 0, 0));
        assertEquals(0, copied.getBlockId(3, 0, 0));
    }
}
