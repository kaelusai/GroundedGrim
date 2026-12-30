package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.velocity.ExplosionHandler;
import ac.grim.grimac.checks.impl.velocity.KnockbackHandler;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.latency.FreezeDetector;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.Collisions;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CollisionAbortRollbackTest {
    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @Test
    void softAbortRestoresTheBoxBeforeRequestingResync() throws Exception {
        checkRollback(false, false);
    }

    @Test
    void softAbortWithPendingSetbackRestoresTheBoxWithoutAnotherResync() throws Exception {
        checkRollback(false, true);
    }

    @Test
    void hardAbortStillDisconnectsAndDoesNotRequestResync() throws Exception {
        checkRollback(true, false);
    }

    private static void checkRollback(boolean hard, boolean alreadyBlocked) throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        User user = mock(User.class);
        GrimPlayerFixture.set(player, "user", user);
        GrimPlayerFixture.set(player, "freezeDetector", mock(FreezeDetector.class));
        GrimPlayerFixture.set(player, "queuedBreaks", new ArrayDeque<>());
        GrimPlayerFixture.set(player, "placeUseItemPackets", new ArrayDeque<>());
        GrimPlayerFixture.set(player, "filterMojangStupidityOnMojangStupidity", new Vector3dm());
        when(player.checkManager.getKnockbackHandler()).thenReturn(mock(KnockbackHandler.class));
        when(player.checkManager.getExplosionHandler()).thenReturn(mock(ExplosionHandler.class));
        var setback = player.getSetbackTeleportUtil();
        when(setback.shouldBlockMovement()).thenReturn(alreadyBlocked);
        player.x = 15.9;
        player.y = 65;
        player.z = -16.1;
        player.lastX = 15.8;
        player.lastY = 64.9;
        player.lastZ = -16.2;
        SimpleCollisionBox before = GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z);
        player.boundingBox = before;
        PacketReceiveEvent packet = mock(PacketReceiveEvent.class);
        when(packet.getUser()).thenReturn(user);
        when(packet.getConnectionState()).thenReturn(ConnectionState.PLAY);
        when(packet.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        when(packet.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_POSITION);
        doReturn(new WrapperPlayClientPlayerFlying(true, false, true, new Location(16.1, 65, -16.1, 0, 0)))
                .when(packet).getLastUsedWrapper();
        doAnswer(inv -> {
            assertEquals(16.1, player.x);
            // Model a late collision query after MovementTicker has installed the new box.
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z);
            SimpleCollisionBox query = hard
                    ? new SimpleCollisionBox(-1500, 64, -1500, 1500, 66, 1500)
                    : new SimpleCollisionBox(0, 64, 0, 511, 128, 511);
            Collisions.getCollisionBoxes(player, query, null, true);
            throw new AssertionError("Expected the real collision guard to abort the query");
        }).when(player.checkManager).onPositionUpdate(any());
        doAnswer(inv -> {
            assertSame(before, player.boundingBox);
            return null;
        }).when(setback).executeNonSimulatingForceResync();

        PlayerDataManager original = GrimAPI.INSTANCE.getPlayerDataManager();
        PlayerDataManager players = mock(PlayerDataManager.class);
        when(players.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);
        try {
            new CheckManagerListener().onPacketReceive(packet);
            verify(packet).setCancelled(true);
            verify(player, times(hard ? 1 : 0)).timedOut();
            verify(player, times(hard ? 0 : 1)).onPacketCancel();
            verify(setback, times(hard || alreadyBlocked ? 0 : 1)).executeNonSimulatingForceResync();
            assertEquals(15.9, player.x);
            assertEquals(65, player.y);
            assertEquals(-16.1, player.z);
            assertEquals(15.8, player.lastX);
            assertEquals(64.9, player.lastY);
            assertEquals(-16.2, player.lastZ);
            assertSame(before, player.boundingBox);
        } finally {
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", original);
        }
    }
}
