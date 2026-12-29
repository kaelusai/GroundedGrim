package ac.grim.grimac.checks.impl.crash;

import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CrashGateOrderTest {

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    private static PacketReceiveEvent flyingPosEvent(double x, double y, double z) {
        User user = mock(User.class);
        when(user.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        when(event.getUser()).thenReturn(user);
        when(event.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_POSITION);
        when(event.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        doReturn(new WrapperPlayClientPlayerFlying(true, false, true, new Location(x, y, z, 0, 0)))
                .when(event).getLastUsedWrapper();
        return event;
    }

    private static CrashA createCrashA(GrimPlayer player) throws ReflectiveOperationException {
        CrashA crashA = mock(CrashA.class, withSettings().defaultAnswer(CALLS_REAL_METHODS));
        GrimPlayerFixture.set(crashA, "player", player);
        doReturn(true).when(crashA).flagAndAlert();
        return crashA;
    }

    private static CrashC createCrashC(GrimPlayer player) throws ReflectiveOperationException {
        CrashC crashC = mock(CrashC.class, withSettings().defaultAnswer(CALLS_REAL_METHODS));
        GrimPlayerFixture.set(crashC, "player", player);
        GrimPlayerFixture.set(crashC, "verbose", new VerboseBuf());
        doReturn(true).when(crashC).flag(any(Verbose.Writer.class));
        return crashC;
    }

    @Test
    void crashADoesNotAdvanceLastWireOnCancelledJump() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        player.x = 0;
        player.y = 64;
        player.z = 0;

        SetbackTeleportUtil setback = mock(SetbackTeleportUtil.class);
        GrimPlayerFixture.set(setback, "pendingTeleports", new ConcurrentLinkedQueue<>());
        when(player.getSetbackTeleportUtil()).thenReturn(setback);
        when(setback.wasRecentTeleportDestination(anyDouble(), anyDouble(), anyDouble())).thenReturn(false);
        when(setback.matchesPendingTeleport(anyDouble(), anyDouble(), anyDouble())).thenReturn(false);
        when(setback.shouldBlockMovement()).thenReturn(false);

        CrashA crashA = createCrashA(player);

        // Two huge jump packets in a row: second is only 1 block away from the first cancelled jump
        PacketReceiveEvent firstJump = flyingPosEvent(29_000_000, 64, 29_000_000);
        PacketReceiveEvent secondJump = flyingPosEvent(29_000_001, 64, 29_000_001);

        crashA.onPrePredictionPacketReceive(firstJump);
        crashA.onPrePredictionPacketReceive(secondJump);

        verify(firstJump).setCancelled(true);
        verify(secondJump).setCancelled(true);

        // Legitimate small steps from the original anchor still pass
        PacketReceiveEvent legitStep1 = flyingPosEvent(0.3, 64, 0.3);
        PacketReceiveEvent legitStep2 = flyingPosEvent(0.6, 64, 0.6);
        crashA.onPrePredictionPacketReceive(legitStep1);
        crashA.onPrePredictionPacketReceive(legitStep2);

        verify(legitStep1, never()).setCancelled(true);
        verify(legitStep2, never()).setCancelled(true);
    }

    @Test
    void crashAAndCrashCCancelEventBeforeExecutingSetback() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        SetbackTeleportUtil setback = mock(SetbackTeleportUtil.class);
        GrimPlayerFixture.set(setback, "pendingTeleports", new ConcurrentLinkedQueue<>());
        when(player.getSetbackTeleportUtil()).thenReturn(setback);
        doThrow(new IllegalStateException("setback failed")).when(setback).executeViolationSetback();

        CrashA crashA = createCrashA(player);
        PacketReceiveEvent outOfBounds = flyingPosEvent(4.0E7, 64, 0);
        assertThrows(IllegalStateException.class, () -> crashA.onPrePredictionPacketReceive(outOfBounds));
        verify(outOfBounds).setCancelled(true);

        CrashC crashC = createCrashC(player);
        PacketReceiveEvent nanPacket = flyingPosEvent(Double.NaN, 64, 0);
        assertThrows(IllegalStateException.class, () -> crashC.onPreViaPacketReceive(nanPacket));
        verify(nanPacket).setCancelled(true);
    }
}
