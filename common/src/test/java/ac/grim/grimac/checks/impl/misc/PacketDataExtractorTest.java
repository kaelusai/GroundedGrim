package ac.grim.grimac.checks.impl.misc;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufOperator;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class PacketDataExtractorTest {
    private static PacketEventsAPI<?> previousApi;

    @BeforeAll
    static void setup() {
        previousApi = PacketEvents.getAPI();
        PacketEventsAPI<?> api = mock(PacketEventsAPI.class, RETURNS_DEEP_STUBS);
        when(api.getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
        ByteBufOperator op = mock(ByteBufOperator.class);
        when(api.getNettyManager().getByteBufOperator()).thenReturn(op);
        when(op.readableBytes(any())).thenAnswer(c -> ((ByteBuffer) c.getArgument(0)).remaining());
        when(op.readerIndex(any())).thenAnswer(c -> ((ByteBuffer) c.getArgument(0)).position());
        when(op.readerIndex(any(), anyInt())).thenAnswer(c -> {
            ByteBuffer b = c.getArgument(0);
            b.position(c.getArgument(1));
            return b;
        });
        when(op.readByte(any())).thenAnswer(c -> ((ByteBuffer) c.getArgument(0)).get());
        when(op.readUnsignedByte(any())).thenAnswer(c -> (short) (((ByteBuffer) c.getArgument(0)).get() & 255));
        when(op.readBoolean(any())).thenAnswer(c -> ((ByteBuffer) c.getArgument(0)).get() != 0);
        when(op.readShort(any())).thenAnswer(c -> ((ByteBuffer) c.getArgument(0)).getShort());
        when(op.readInt(any())).thenAnswer(c -> ((ByteBuffer) c.getArgument(0)).getInt());
        when(op.readFloat(any())).thenAnswer(c -> ((ByteBuffer) c.getArgument(0)).getFloat());
        when(op.readDouble(any())).thenAnswer(c -> ((ByteBuffer) c.getArgument(0)).getDouble());
        PacketEvents.setAPI(api);
    }

    @AfterAll
    static void tearDown() {
        PacketEvents.setAPI(previousApi);
    }

    private PacketReceiveEvent receiveEvent(PacketTypeCommon type, ByteBuffer buf, ClientVersion ver) {
        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        User user = mock(User.class);
        AtomicReference<PacketWrapper<?>> cached = new AtomicReference<>();
        when(user.getClientVersion()).thenReturn(ver);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_4);
        when(event.getPacketType()).thenReturn(type);
        when(event.getByteBuf()).thenReturn(buf);
        when(event.getLastUsedWrapper()).thenAnswer(c -> cached.get());
        doAnswer(c -> {
            cached.set(c.getArgument(0));
            return null;
        }).when(event).setLastUsedWrapper(any());
        return event;
    }

    private PacketSendEvent sendEvent(PacketTypeCommon type, ByteBuffer buf, ClientVersion ver) {
        PacketSendEvent event = mock(PacketSendEvent.class);
        User user = mock(User.class);
        AtomicReference<PacketWrapper<?>> cached = new AtomicReference<>();
        when(user.getClientVersion()).thenReturn(ver);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_4);
        when(event.getPacketType()).thenReturn(type);
        when(event.getByteBuf()).thenReturn(buf);
        when(event.getLastUsedWrapper()).thenAnswer(c -> cached.get());
        doAnswer(c -> {
            cached.set(c.getArgument(0));
            return null;
        }).when(event).setLastUsedWrapper(any());
        return event;
    }

    @Test
    void decodesFlyingAfterCheckManagerConsumesBufferWithoutShiftOrWrapperCorruption() {
        ByteBuffer buf = ByteBuffer.allocate(1 + 24 + 8 + 1);
        buf.put((byte) 0x1D);
        buf.putDouble(6.5346);
        buf.putDouble(87.7026);
        buf.putDouble(82.1070);
        buf.putFloat(-22.8f);
        buf.putFloat(32.1f);
        buf.put((byte) 0x01);
        buf.flip();
        // PacketEvents advances past the VarInt packet ID before listeners run.
        buf.position(1);

        PacketReceiveEvent event = receiveEvent(PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION, buf, ClientVersion.V_1_21_4);
        WrapperPlayClientPlayerFlying upstream = new WrapperPlayClientPlayerFlying(event);
        int indexAfterUpstream = buf.position();
        assertEquals(buf.limit(), indexAfterUpstream);

        String extracted = PacketDataExtractor.extractC2S(event);
        assertEquals("x=6.5346 y=87.7026 z=82.1070 yaw=-22.80 pitch=32.10 ground=true", extracted);
        assertSame(upstream, event.getLastUsedWrapper());
        assertEquals(indexAfterUpstream, buf.position());

        // Downstream re-encode (e.g. setback onGround override) must keep intact coordinates.
        WrapperPlayClientPlayerFlying reencoded = new WrapperPlayClientPlayerFlying(event);
        assertEquals(6.5346, reencoded.getLocation().getX(), 1e-6);
        assertEquals(87.7026, reencoded.getLocation().getY(), 1e-6);
        assertEquals(82.1070, reencoded.getLocation().getZ(), 1e-6);
    }

    @Test
    void decodesPositionRotationAndGroundOnlyFlyingPacketsCleanly() {
        ByteBuffer posBuf = ByteBuffer.allocate(1 + 24 + 1);
        posBuf.put((byte) 0x1C).putDouble(1605.6308).putDouble(123.2522).putDouble(342.6218).put((byte) 0x00).flip();
        posBuf.position(1);
        PacketReceiveEvent posEvent = receiveEvent(PacketType.Play.Client.PLAYER_POSITION, posBuf, ClientVersion.V_1_21_4);
        assertEquals("x=1605.6308 y=123.2522 z=342.6218 ground=false", PacketDataExtractor.extractC2S(posEvent));
        assertEquals(1, posBuf.position());
        assertNull(posEvent.getLastUsedWrapper());

        ByteBuffer rotBuf = ByteBuffer.allocate(1 + 8 + 1);
        rotBuf.put((byte) 0x1E).putFloat(90.8f).putFloat(26.4f).put((byte) 0x01).flip();
        rotBuf.position(1);
        PacketReceiveEvent rotEvent = receiveEvent(PacketType.Play.Client.PLAYER_ROTATION, rotBuf, ClientVersion.V_1_21_4);
        assertEquals("yaw=90.80 pitch=26.40 ground=true", PacketDataExtractor.extractC2S(rotEvent));
        assertEquals(1, rotBuf.position());
        assertNull(rotEvent.getLastUsedWrapper());

        ByteBuffer flyBuf = ByteBuffer.allocate(2);
        flyBuf.put((byte) 0x1F).put((byte) 0x00).flip();
        flyBuf.position(1);
        PacketReceiveEvent flyEvent = receiveEvent(PacketType.Play.Client.PLAYER_FLYING, flyBuf, ClientVersion.V_1_21_4);
        assertEquals("onGround=false", PacketDataExtractor.extractC2S(flyEvent));
        assertEquals(1, flyBuf.position());
        assertNull(flyEvent.getLastUsedWrapper());
    }

    @Test
    void preservesModifiedCachedWrapperAndUsesRootLocale() {
        Locale prev = Locale.getDefault();
        Locale.setDefault(Locale.GERMAN);
        try {
            ByteBuffer buf = ByteBuffer.allocate(1 + 24 + 1);
            buf.put((byte) 0x1C).putDouble(1.25).putDouble(64.5).putDouble(-3.75).put((byte) 0x01).flip();
            buf.position(1);

            PacketReceiveEvent event = receiveEvent(PacketType.Play.Client.PLAYER_POSITION, buf, ClientVersion.V_1_21_4);
            WrapperPlayClientPlayerFlying cached = new WrapperPlayClientPlayerFlying(event);
            cached.setOnGround(false);

            String extracted = PacketDataExtractor.extractC2S(event);
            assertEquals("x=1.2500 y=64.5000 z=-3.7500 ground=false", extracted);
            assertSame(cached, event.getLastUsedWrapper());
            assertFalse(cached.isOnGround());
        } finally {
            Locale.setDefault(prev);
        }
    }

    @Test
    void extractsTeleportAndTransactionIdsAndHandlesNullSpawnType() {
        ByteBuffer tpBuf = ByteBuffer.allocate(2);
        tpBuf.put((byte) 0x00).put((byte) 42).flip();
        tpBuf.position(1);
        PacketReceiveEvent tpConf = receiveEvent(PacketType.Play.Client.TELEPORT_CONFIRM, tpBuf, ClientVersion.V_1_21_4);
        assertEquals("tpId=42", PacketDataExtractor.extractC2S(tpConf));
        assertEquals(1, tpBuf.position());

        ByteBuffer pongBuf = ByteBuffer.allocate(5);
        pongBuf.put((byte) 0x29).putInt(-321).flip();
        pongBuf.position(1);
        PacketReceiveEvent pong = receiveEvent(PacketType.Play.Client.PONG, pongBuf, ClientVersion.V_1_21_4);
        assertEquals("id=-321", PacketDataExtractor.extractC2S(pong));
        assertEquals(1, pongBuf.position());

        ByteBuffer pingBuf = ByteBuffer.allocate(5);
        pingBuf.put((byte) 0x35).putInt(-321).flip();
        pingBuf.position(1);
        PacketSendEvent ping = sendEvent(PacketType.Play.Server.PING, pingBuf, ClientVersion.V_1_21_4);
        assertEquals("id=-321", PacketDataExtractor.extractS2C(ping));
        assertEquals(1, pingBuf.position());

        PacketSendEvent s2cTp = sendEvent(PacketType.Play.Server.PLAYER_POSITION_AND_LOOK, ByteBuffer.allocate(0), ClientVersion.V_1_21_4);
        WrapperPlayServerPlayerPositionAndLook tpWrapper = new WrapperPlayServerPlayerPositionAndLook(
                6.5, 87.75, 82.125, -22.5f, 32.0f, RelativeFlag.YAW.or(RelativeFlag.PITCH).getMask(), -99, false);
        s2cTp.setLastUsedWrapper(tpWrapper);
        assertEquals("x=6.5000 y=87.7500 z=82.1250 yaw=-22.5 pitch=32.0 tpId=-99 flags=24",
                PacketDataExtractor.extractS2C(s2cTp));

        assertEquals("x=6.5000 y=87.7500 z=82.1250 yaw=0.0 pitch=0.0 tpId=-99 flags=24 silent=true",
                PacketDataExtractor.formatSilentSetback(6.5, 87.75, 82.125, 24, -99));

        PacketSendEvent spawn = sendEvent(PacketType.Play.Server.SPAWN_ENTITY, ByteBuffer.allocate(0), ClientVersion.V_1_21_4);
        WrapperPlayServerSpawnEntity spawnWrapper = mock(WrapperPlayServerSpawnEntity.class);
        when(spawnWrapper.getEntityId()).thenReturn(77);
        when(spawnWrapper.getEntityType()).thenReturn(null);
        spawn.setLastUsedWrapper(spawnWrapper);
        assertEquals("eid=77 type=unknown", PacketDataExtractor.extractS2C(spawn));
    }

    @Test
    void logsLiteralNaNCoordinatesInsteadOfDroppingThem() {
        ByteBuffer nanBuf = ByteBuffer.allocate(1 + 24 + 1);
        nanBuf.put((byte) 0x1C).putDouble(Double.NaN).putDouble(64.0).putDouble(8.5).put((byte) 0x00).flip();
        nanBuf.position(1);
        PacketReceiveEvent event = receiveEvent(PacketType.Play.Client.PLAYER_POSITION, nanBuf, ClientVersion.V_1_21_4);
        assertEquals("x=NaN y=64.0000 z=8.5000 ground=false", PacketDataExtractor.extractC2S(event));
    }
}
