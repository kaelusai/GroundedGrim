package ac.grim.grimac.utils.nmsutil;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.latency.CompensatedWorld;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_16.Chunk_v1_9;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.PaletteType;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CollisionQueryTest {
    @BeforeAll
    static void initialize() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @Test
    void ordinaryMovementStillFindsBlocksAcrossNegativeChunkBoundaries() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        BaseChunk[] sections = new BaseChunk[24];
        DataPalette palette = PaletteType.CHUNK.create();
        palette.palette.stateToId(0); // Untouched cells have palette index zero.
        sections[4] = new Chunk_v1_9(0, palette);
        sections[4].set(15, 0, 0, WrappedBlockState.getDefaultState(
                CompensatedWorld.blockVersion, StateTypes.STONE).getGlobalId());
        assertFalse(sections[4].isEmpty());
        when(player.compensatedWorld.getChunk(-1, 0))
                .thenReturn(new Column(-1, 0, sections, new long[24], 0));
        SimpleCollisionBox box = new SimpleCollisionBox(-0.2, 0.1, 0.1, 0.2, 1.8, 0.9);
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        Collisions.getCollisionBoxes(player, box, boxes, false);
        assertEquals(1, boxes.size());
        assertTrue(boxes.get(0).isIntersected(box));
        assertTrue(Collisions.getCollisionBoxes(player, box, null, true));
        verify(player, never()).timedOut();
    }

    @Test
    void volumeUsesPaddedHorizontalBoundsAndClippedHeight() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        // 128 * 128 * 64 cells after clipping the bottom to -64, exactly at the limit.
        SimpleCollisionBox box = new SimpleCollisionBox(1.5, -200, 1.5, 126.5, -1.5, 126.5);
        assertFalse(Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld, times(64)).getChunk(anyInt(), anyInt());
        verify(player, never()).timedOut();

        box.maxY += 1;
        assertThrows(IllegalStateException.class, () -> Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld, times(64)).getChunk(anyInt(), anyInt());
        verify(player).timedOut();
    }

    @Test
    void outsideBuildHeightNeedsNoChunkLookups() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        SimpleCollisionBox box = new SimpleCollisionBox(-1, 330, -1, 1, 332, 1);
        assertFalse(Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
        verify(player, never()).timedOut();
    }

    @Test
    void missingChunksStillCountTowardsTheWorkLimit() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        // Only three cells wide and three high, but spans 4097 chunks.
        SimpleCollisionBox box = new SimpleCollisionBox(1.5, 1.5, 1.5, 65535.5, 1.5, 1.5);
        assertThrows(IllegalStateException.class,
                () -> Collisions.getCollisionBoxes(player, box, new ArrayList<>(), false));
        verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
        verify(player).timedOut();
    }

    @Test
    void emptyPaddedWidthCannotMaskAnOversizedOuterLoop() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        // After padding, minX = 16 and maxX = 15, so the chunk count alone would be zero.
        SimpleCollisionBox box = new SimpleCollisionBox(17.5, 0, 0, 14.5, 1, 65536);
        assertThrows(IllegalStateException.class, () -> Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
        verify(player).timedOut();
    }

    @Test
    void tallDimensionsHaveAnIndependentHeightLimit() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        when(player.compensatedWorld.getMaxHeight()).thenReturn(8192);
        SimpleCollisionBox box = new SimpleCollisionBox(1.5, 1.5, 1.5, 1.5, 4094.5, 1.5);
        assertFalse(Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld).getChunk(0, 0);

        box.maxY++;
        assertThrows(IllegalStateException.class, () -> Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld).getChunk(anyInt(), anyInt());
        verify(player).timedOut();
    }

    @Test
    void invalidBoundsStopBeforeTheFirstLookup() throws ReflectiveOperationException {
        for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            GrimPlayer player = GrimPlayerFixture.player();
            SimpleCollisionBox box = new SimpleCollisionBox(value, 0, 0, value, 1, 1);
            assertThrows(IllegalStateException.class, () -> Collisions.getCollisionBoxes(player, box, null, true));
            verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
            verify(player).timedOut();
        }
    }

    @Test
    void disconnectFailureStillClosesTheConnection() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "user", mock(User.class));
        RuntimeException failure = new IllegalStateException("disconnect failed");
        doThrow(failure).when(player).timedOut();
        SimpleCollisionBox box = new SimpleCollisionBox(-2.0E9, -64, -2.0E9, 2.0E9, 320, 2.0E9);
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> Collisions.getCollisionBoxes(player, box, null, true)));
        verify(player.user).closeConnection();
        verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
    }
}
