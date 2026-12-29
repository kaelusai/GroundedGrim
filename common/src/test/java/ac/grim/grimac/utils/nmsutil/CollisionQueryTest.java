package ac.grim.grimac.utils.nmsutil;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.events.packets.CheckManagerListener;
import ac.grim.grimac.manager.CheckManager;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.latency.CompensatedWorld;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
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
import java.util.concurrent.atomic.AtomicInteger;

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
        palette.palette.stateToId(0);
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
    void volumeLimitAbortsWithoutForceDisconnectForFiniteHighVelocityMoves() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        // 128 * 128 * 64 cells after clipping the bottom to -64, exactly at the limit
        SimpleCollisionBox box = new SimpleCollisionBox(1.5, -200, 1.5, 126.5, -1.5, 126.5);
        assertFalse(Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld, times(64)).getChunk(anyInt(), anyInt());
        verify(player, never()).timedOut();

        box.maxY += 1;
        CollisionQueryAbortedException abort = assertThrows(CollisionQueryAbortedException.class,
                () -> Collisions.getCollisionBoxes(player, box, null, true));
        assertFalse(abort.isDisconnected());
        verify(player.compensatedWorld, times(64)).getChunk(anyInt(), anyInt());
        verify(player, never()).timedOut();
    }

    @Test
    void outsideBuildHeightSkipsLookupsForValidBoxButStillRejectsOversizedHorizontalSpan() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        SimpleCollisionBox box = new SimpleCollisionBox(-1, 330, -1, 1, 332, 1);
        assertFalse(Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
        verify(player, never()).timedOut();

        SimpleCollisionBox hugeAboveWorld = new SimpleCollisionBox(1.5, 330, 1.5, 65535.5, 332, 1.5);
        CollisionQueryAbortedException abort = assertThrows(CollisionQueryAbortedException.class,
                () -> Collisions.getCollisionBoxes(player, hugeAboveWorld, null, true));
        assertTrue(abort.isDisconnected());
        verify(player).timedOut();
    }

    @Test
    void chunkCountEnforcesExact4096BoundaryEvenForMissingChunks() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        // 4096 chunks * 16 * 3 * 3 = 589,824 cells (<= 1M), exactly at the chunk limit
        SimpleCollisionBox atLimit = new SimpleCollisionBox(1.5, 1.5, 1.5, 65519.5, 1.5, 1.5);
        assertFalse(Collisions.getCollisionBoxes(player, atLimit, new ArrayList<>(), false));
        verify(player.compensatedWorld, times(4096)).getChunk(anyInt(), anyInt());
        verify(player, never()).timedOut();

        // 4097 chunks exceeds MAX_COLLISION_CHUNKS and aborts before any lookup
        GrimPlayer player2 = GrimPlayerFixture.player();
        SimpleCollisionBox overLimit = new SimpleCollisionBox(1.5, 1.5, 1.5, 65535.5, 1.5, 1.5);
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        CollisionQueryAbortedException abort = assertThrows(CollisionQueryAbortedException.class,
                () -> Collisions.getCollisionBoxes(player2, overLimit, boxes, false));
        assertTrue(abort.isDisconnected());
        assertTrue(boxes.isEmpty());
        verify(player2.compensatedWorld, never()).getChunk(anyInt(), anyInt());
        verify(player2).timedOut();
    }

    @Test
    void invertedBoxesOnAnyAxisIncludingSmallAndVerticalInversionsAreRejected() throws ReflectiveOperationException {
        SimpleCollisionBox[] inverted = new SimpleCollisionBox[]{
                new SimpleCollisionBox(17.5, 0, 0, 14.5, 1, 65536),
                new SimpleCollisionBox(5.5, 0, 0, 5.0, 1, 1),
                new SimpleCollisionBox(0, 100, 0, 1, 50, 1),
                new SimpleCollisionBox(0, 0, 10, 1, 1, 5),
                new SimpleCollisionBox(10, 0, 10, 5, 1, 5)
        };
        for (SimpleCollisionBox box : inverted) {
            GrimPlayer player = GrimPlayerFixture.player();
            CollisionQueryAbortedException abort = assertThrows(CollisionQueryAbortedException.class,
                    () -> Collisions.getCollisionBoxes(player, box, null, true));
            assertTrue(abort.isDisconnected());
            verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
            verify(player).timedOut();
        }
    }

    @Test
    void tallDimensionsHaveAnIndependentHeightLimit() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        when(player.compensatedWorld.getMaxHeight()).thenReturn(8192);
        SimpleCollisionBox box = new SimpleCollisionBox(1.5, 1.5, 1.5, 1.5, 4094.5, 1.5);
        assertFalse(Collisions.getCollisionBoxes(player, box, null, true));
        verify(player.compensatedWorld).getChunk(0, 0);

        box.maxY++;
        CollisionQueryAbortedException abort = assertThrows(CollisionQueryAbortedException.class,
                () -> Collisions.getCollisionBoxes(player, box, null, true));
        assertTrue(abort.isDisconnected());
        verify(player.compensatedWorld).getChunk(anyInt(), anyInt());
        verify(player).timedOut();
    }

    @Test
    void invalidCoordinatesOnEachAxisStopBeforeFirstLookup() throws ReflectiveOperationException {
        double[] badValues = new double[]{
                Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                CollisionBounds.MAX_COORDINATE + 1.0, -(CollisionBounds.MAX_COORDINATE + 1.0)
        };
        for (double value : badValues) {
            SimpleCollisionBox[] boxes = new SimpleCollisionBox[]{
                    new SimpleCollisionBox(value, 0, 0, 1, 1, 1),
                    new SimpleCollisionBox(0, 0, 0, value, 1, 1),
                    new SimpleCollisionBox(0, value, 0, 1, 1, 1),
                    new SimpleCollisionBox(0, 0, 0, 1, value, 1),
                    new SimpleCollisionBox(0, 0, value, 1, 1, 1),
                    new SimpleCollisionBox(0, 0, 0, 1, 1, value)
            };
            for (SimpleCollisionBox box : boxes) {
                GrimPlayer player = GrimPlayerFixture.player();
                assertThrows(CollisionQueryAbortedException.class,
                        () -> Collisions.getCollisionBoxes(player, box, null, true));
                verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
                verify(player).timedOut();
            }
        }
    }

    @Test
    void hasMaterialAndForEachCollisionBoxEnforceTheSameBounds() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        SimpleCollisionBox bad = new SimpleCollisionBox(Double.NaN, 0, 0, 1, 1, 1);
        assertThrows(CollisionQueryAbortedException.class,
                () -> Collisions.hasMaterial(player, bad, (b, x, y, z) -> true));

        GrimPlayer player2 = GrimPlayerFixture.player();
        SimpleCollisionBox huge = new SimpleCollisionBox(0, 0, 0, 65536, 1, 1);
        AtomicInteger visits = new AtomicInteger();
        assertThrows(CollisionQueryAbortedException.class,
                () -> Collisions.forEachCollisionBox(player2, huge, (b, x, y, z) -> visits.incrementAndGet()));
        assertEquals(0, visits.get());
        verify(player2.compensatedWorld, never()).getChunk(anyInt(), anyInt());
        verify(player2).timedOut();
    }

    @Test
    void disconnectFailureStillClosesConnectionSafelyAndHandlesNullUser() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        User user = mock(User.class);
        GrimPlayerFixture.set(player, "user", user);
        RuntimeException failure = new IllegalStateException("disconnect failed");
        RuntimeException closeFailure = new RuntimeException("close failed");
        doThrow(failure).when(player).timedOut();
        doThrow(closeFailure).when(user).closeConnection();

        SimpleCollisionBox box = new SimpleCollisionBox(Double.POSITIVE_INFINITY, 0, 0, 1, 1, 1);
        RuntimeException thrown = assertThrows(IllegalStateException.class,
                () -> Collisions.getCollisionBoxes(player, box, null, true));
        assertSame(failure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(closeFailure, thrown.getSuppressed()[0]);
        verify(user).closeConnection();

        // Null user must not throw a secondary NPE
        GrimPlayer noUserPlayer = GrimPlayerFixture.player();
        GrimPlayerFixture.set(noUserPlayer, "user", null);
        doThrow(new IllegalStateException("timedOut failed")).when(noUserPlayer).timedOut();
        assertThrows(IllegalStateException.class,
                () -> Collisions.getCollisionBoxes(noUserPlayer, box, null, true));
    }

    @Test
    void checkManagerListenerCatchesAbortCancelsPacketAndResyncsWithoutLeakingException() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        User user = mock(User.class);
        CheckManager checkManager = mock(CheckManager.class);
        SetbackTeleportUtil setback = mock(SetbackTeleportUtil.class);
        GrimPlayerFixture.set(player, "user", user);
        GrimPlayerFixture.set(player, "checkManager", checkManager);
        when(player.getSetbackTeleportUtil()).thenReturn(setback);
        when(setback.shouldBlockMovement()).thenReturn(false);

        player.x = 10;
        player.y = 64;
        player.z = 20;
        player.lastX = 9;
        player.lastY = 64;
        player.lastZ = 19;

        doAnswer(inv -> {
            player.lastX = player.x;
            player.x = 99999;
            throw new CollisionQueryAbortedException("volume exceeded", false);
        }).when(checkManager).onPrePredictionReceivePacket(any());

        PlayerDataManager originalManager = GrimAPI.INSTANCE.getPlayerDataManager();
        PlayerDataManager mockManager = mock(PlayerDataManager.class);
        when(mockManager.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", mockManager);
        try {
            PacketReceiveEvent event = mock(PacketReceiveEvent.class);
            when(event.getConnectionState()).thenReturn(ConnectionState.PLAY);
            when(event.getUser()).thenReturn(user);
            when(event.isCancelled()).thenReturn(false);
            when(event.getPacketType()).thenReturn(PacketType.Play.Client.HELD_ITEM_CHANGE);

            CheckManagerListener listener = new CheckManagerListener();
            assertDoesNotThrow(() -> listener.onPacketReceive(event));
            assertEquals(10, player.x);
            assertEquals(9, player.lastX);
            verify(event).setCancelled(true);
            verify(player).onPacketCancel();
            verify(setback).executeNonSimulatingForceResync();
        } finally {
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", originalManager);
        }
    }
}
