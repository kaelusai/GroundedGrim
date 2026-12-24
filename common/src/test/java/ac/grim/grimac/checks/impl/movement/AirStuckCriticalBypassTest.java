package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.checks.CheckData;
import ac.grim.grimac.checks.impl.elytra.ElytraN;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.platform.api.player.BlockTranslator;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.world.PlatformChunk;
import ac.grim.grimac.platform.api.world.PlatformWorld;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.TeleportData;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import ac.grim.grimac.utils.math.Location;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AirStuckCriticalBypassTest {
    private static final ClientVersion VERSION = ClientVersion.V_1_21_4;
    private final Map<Vector3i, WrappedBlockState> blocks = new HashMap<>();
    private final BaseChunk[] sections = new BaseChunk[24];
    private GrimPlayer player;
    private AirStuck airStuck;
    private ElytraN elytraN;
    private PlatformPlayer platform;
    private PlatformWorld serverWorld;
    private PlatformLoader previousLoader;
    private Runnable pendingTeleport;
    private long nowMs;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        nowMs = 10_000L;
        player = GrimPlayerFixture.player();
        player.x = player.z = 8.5;
        player.y = 40;
        doAnswer(c -> {
            ((Runnable) c.getArgument(0)).run();
            return null;
        }).when(player).runSafely(any());

        when(player.compensatedWorld.getChunk(anyInt(), anyInt()))
                .thenReturn(new Column(0, 0, sections, new long[sections.length], 0));
        WrappedBlockState air = WrappedBlockState.getDefaultState(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion, StateTypes.AIR);
        when(player.compensatedWorld.getBlock(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                blocks.getOrDefault(new Vector3i(call.getArgument(0), call.getArgument(1), call.getArgument(2)), air));

        platform = mock(PlatformPlayer.class);
        serverWorld = mock(PlatformWorld.class);
        PlatformChunk serverChunk = mock(PlatformChunk.class);
        when(platform.isOnline()).thenReturn(true);
        when(platform.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(platform.getWorld()).thenReturn(serverWorld);
        when(platform.getPosition()).thenAnswer(call -> new Vector3d(player.x, player.y, player.z));
        when(platform.getBlockTranslator()).thenReturn(BlockTranslator.IDENTITY);
        when(platform.teleportAsync(any())).thenReturn(CompletableFuture.completedFuture(true));
        when(serverWorld.isOwnedByCurrentRegion(anyInt(), anyInt())).thenReturn(true);
        when(serverWorld.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        when(serverWorld.getChunkAt(anyInt(), anyInt())).thenReturn(serverChunk);
        when(serverChunk.getBlockID(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                blocks.getOrDefault(new Vector3i(call.getArgument(0), call.getArgument(1), call.getArgument(2)), air).getGlobalId());
        when(serverWorld.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                blocks.getOrDefault(new Vector3i(call.getArgument(0), call.getArgument(1), call.getArgument(2)), air));
        GrimPlayerFixture.set(player, "platformPlayer", platform);

        previousLoader = GrimAPI.INSTANCE.getLoader();
        PlatformLoader loader = mock(PlatformLoader.class, RETURNS_DEEP_STUBS);
        when(loader.getPlatformServer().getTPS()).thenReturn(20.0);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", loader);
        var scheduler = loader.getScheduler().getEntityScheduler();
        doAnswer(call -> {
            pendingTeleport = call.getArgument(2);
            return null;
        }).when(scheduler).execute(any(), any(), any(), isNull(), eq(0L));

        airStuck = mock(AirStuck.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(airStuck, "player", player);
        GrimPlayerFixture.set(airStuck, "verbose", new VerboseBuf());
        GrimPlayerFixture.set(airStuck, "configEnabled", true);
        GrimPlayerFixture.set(airStuck, "isEnabled", true);
        GrimPlayerFixture.set(airStuck, "checkData", AirStuck.class.getAnnotation(ac.grim.grimac.checks.CheckData.class));
        GrimPlayerFixture.set(airStuck, "clock", (LongSupplier) () -> nowMs);
        airStuck.onReload(defaultConfig());
        doReturn(true).when(airStuck).flag(any(Verbose.Writer.class));
        doReturn(true).when(airStuck).shouldModifyPackets();

        elytraN = mock(ElytraN.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(elytraN, "player", player);
        GrimPlayerFixture.set(elytraN, "verbose", new VerboseBuf());
        GrimPlayerFixture.set(elytraN, "configEnabled", true);
        GrimPlayerFixture.set(elytraN, "isEnabled", true);
        GrimPlayerFixture.set(elytraN, "checkData", ElytraN.class.getAnnotation(ac.grim.grimac.checks.CheckData.class));
        GrimPlayerFixture.set(elytraN, "clock", (LongSupplier) () -> nowMs);
        elytraN.onReload(defaultConfig());
        doReturn(true).when(elytraN).flag(any(Verbose.Writer.class));
        doReturn(true).when(elytraN).shouldModifyPackets();
        doReturn(true).when(elytraN).shouldSetback();
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", previousLoader);
    }

    private static ConfigManager defaultConfig() {
        ConfigManager cfg = mock(ConfigManager.class);
        when(cfg.getBooleanElse(anyString(), anyBoolean())).thenAnswer(c -> c.getArgument(1));
        when(cfg.getIntElse(anyString(), anyInt())).thenAnswer(c -> c.getArgument(1));
        when(cfg.getDoubleElse(anyString(), anyDouble())).thenAnswer(c -> c.getArgument(1));
        return cfg;
    }

    private void block(int x, int y, int z, String state) {
        ClientVersion blockVer = ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion;
        var type = state.indexOf('[') >= 0 ? null : StateTypes.getByName(state);
        WrappedBlockState parsed = type != null
                ? WrappedBlockState.getDefaultState(blockVer, type)
                : WrappedBlockState.getByString(blockVer, "minecraft:" + state);
        blocks.put(new Vector3i(x, y, z), parsed);
        int sectionIndex = (y + 64) >> 4;
        if (sectionIndex >= 0 && sectionIndex < sections.length && sections[sectionIndex] == null) {
            BaseChunk section = mock(BaseChunk.class);
            sections[sectionIndex] = section;
            int baseY = (sectionIndex << 4) - 64;
            WrappedBlockState air = WrappedBlockState.getDefaultState(blockVer, StateTypes.AIR);
            when(section.get(any(ClientVersion.class), anyInt(), anyInt(), anyInt(), eq(false))).thenAnswer(call ->
                    blocks.getOrDefault(new Vector3i(call.getArgument(1), baseY + (int) call.getArgument(2), call.getArgument(3)), air));
        }
    }

    private PacketReceiveEvent packet(PacketType.Play.Client type) {
        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        when(event.getConnectionState()).thenReturn(ConnectionState.PLAY);
        when(event.getPacketType()).thenReturn(type);
        User user = mock(User.class);
        when(user.getClientVersion()).thenReturn(VERSION);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_4);
        return event;
    }

    private PacketReceiveEvent cancelledValidPong() {
        player.packetStateData.lastTransactionPacketWasValid = true;
        PacketReceiveEvent pong = packet(PacketType.Play.Client.PONG);
        when(pong.isCancelled()).thenReturn(true);
        return pong;
    }

    private PacketReceiveEvent move(double x, double y, double z, boolean onGround) {
        PacketReceiveEvent event = packet(PacketType.Play.Client.PLAYER_POSITION);
        doReturn(new WrapperPlayClientPlayerFlying(true, false, onGround,
                new com.github.retrooper.packetevents.protocol.world.Location(x, y, z, 0, 0)))
                .when(event).getLastUsedWrapper();
        return event;
    }

    @Test
    void cancelledValidPongReachesAirStuckAndElytraNWhileInvalidCancelledDoesNot() {
        player.lastAnyPacketNanos = 0L;
        player.packetStateData.lastTransactionPacketWasValid = false;
        PacketReceiveEvent badPong = packet(PacketType.Play.Client.PONG);
        when(badPong.isCancelled()).thenReturn(true);
        airStuck.onPacketReceive(badPong);
        assertEquals(0L, player.lastAnyPacketNanos);

        for (int i = 0; i < 6; i++) {
            nowMs += 500;
            airStuck.onPacketReceive(cancelledValidPong());
        }
        assertTrue(player.lastAnyPacketNanos > 0L);
        verify(airStuck, times(1)).flag(any(Verbose.Writer.class));

        player.isGliding = true;
        for (int i = 0; i < 8; i++) {
            nowMs += 350;
            elytraN.onPacketReceive(cancelledValidPong());
        }
        verify(elytraN, times(1)).flag(any(Verbose.Writer.class));
    }

    @Test
    void fakePositionPacketsDuringBlockedSetbackDoNotResetStallDebt() {
        Vector3d sbPos = new Vector3d(8.5, 40.0, 8.5);
        SetBackData sb = new SetBackData(
                new TeleportData(sbPos, 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 5, 1),
                0, 0, null, false, false);
        when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(sb);
        when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
        player.lastTransactionReceived.set(10);

        for (int i = 0; i < 8; i++) {
            nowMs += 350;
            airStuck.onPacketReceive(move(8.5 + (i % 2 == 0 ? 0.3 : -0.3), 40.0, 8.5, false));
        }
        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));

        player.isGliding = true;
        for (int i = 0; i < 9; i++) {
            nowMs += 350;
            elytraN.onPacketReceive(move(8.5 + (i % 2 == 0 ? 0.3 : -0.3), 40.0, 8.5, false));
        }
        verify(elytraN, atLeastOnce()).flag(any(Verbose.Writer.class));
    }

    @Test
    void inflatedTransactionPingCannotBypassAirStuckOrElytraNForever() {
        when(player.getTransactionPing()).thenReturn(1050);
        for (int i = 0; i < 9; i++) {
            nowMs += 400;
            airStuck.onPacketReceive(cancelledValidPong());
        }
        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));

        player.isGliding = true;
        for (int i = 0; i < 10; i++) {
            nowMs += 400;
            elytraN.onPacketReceive(cancelledValidPong());
        }
        verify(elytraN, atLeastOnce()).flag(any(Verbose.Writer.class));
    }

    @Test
    void elytraNAvoidsStallStartTxLivelockAndCatchesSlowMoViaLeakyBucket() {
        player.isGliding = true;
        player.lastTransactionSent.set(100);
        player.lastTransactionReceived.set(99);
        elytraN.onPacketReceive(cancelledValidPong());

        for (int i = 0; i < 8; i++) {
            nowMs += 350;
            player.lastTransactionSent.set(105 + i);
            player.lastTransactionReceived.set(100 + i);
            elytraN.onPacketReceive(cancelledValidPong());
        }
        verify(elytraN, atLeastOnce()).flag(any(Verbose.Writer.class));

        elytraN.onRespawnNetty();
        clearInvocations(elytraN);
        player.isGliding = true;
        elytraN.onPacketReceive(move(8.5, 40.0, 8.5, false));
        for (int cycle = 0; cycle < 3; cycle++) {
            for (int p = 0; p < 4; p++) {
                nowMs += 350;
                player.lastTransactionReceived.set(player.lastTransactionSent.get());
                elytraN.onPacketReceive(cancelledValidPong());
            }
            nowMs += 100;
            player.y -= 0.05;
            elytraN.onPacketReceive(move(8.5, player.y, 8.5, false));
        }
        verify(elytraN, atLeastOnce()).flag(any(Verbose.Writer.class));
    }

    @Test
    void sideWallMicroClipDescendsAndCoreFloorPenetrationFlagsWithSetback() {
        // 0.01 side clip into stone at x=9 with frac(y)=0.6 must be treated as side clip, not floor penetration.
        block(9, 40, 8, "stone");
        player.x = 8.71;
        player.y = 40.6;
        var wallRes = StallDescentEngine.findDescent(player, new Vector3d(8.71, 40.6, 8.5),
                new StallDescentEngine.DescentRequest(12, false, true));
        assertEquals(StallDescentEngine.DescentStatus.FOUND, wallRes.status());

        // Core penetration into a closed trapdoor over a drop must flag and trigger setback instead of returning silently.
        blocks.clear();
        block(8, 40, 8, "oak_trapdoor[facing=north,half=bottom,open=false,powered=false,waterlogged=false]");
        player.x = 8.5;
        player.y = 40.05;
        for (int i = 0; i < 6; i++) {
            nowMs += 500;
            airStuck.onPacketReceive(cancelledValidPong());
        }
        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));
        verify(player.getSetbackTeleportUtil(), atLeastOnce()).executeViolationSetback();
        PacketReceiveEvent attack = packet(PacketType.Play.Client.ATTACK);
        airStuck.onPacketReceive(attack);
        verify(attack).setCancelled(true);
    }

    @Test
    void preventsMidAirFreeNoFallStaleGroundMaceSmashAndWaterRemovalNoFall() {
        player.y = 200;
        player.isGliding = true;
        for (int i = 0; i < 8; i++) {
            nowMs += 350;
            elytraN.onPacketReceive(cancelledValidPong());
        }
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        verify(platform, never()).resetFallDistance();
        ArgumentCaptor<Float> fallCap = ArgumentCaptor.forClass(Float.class);
        verify(platform).setFallDistance(fallCap.capture());
        assertTrue(fallCap.getValue() > 10.0f);
        ArgumentCaptor<Location> cap = ArgumentCaptor.forClass(Location.class);
        verify(platform).teleportAsync(cap.capture());
        assertTrue(200.0 - cap.getValue().getY() <= 32.0 + 1e-6);

        // Stale player.onGround=true with PosRot(onGround=false) must not release hit lock.
        block(8, 39, 8, "stone");
        player.y = 40.0;
        player.onGround = true;
        player.lastOnGround = true;
        player.fallDistance = 0;
        elytraN.onPacketReceive(move(8.5, 40.0, 8.5, false));
        PacketReceiveEvent maceAttack = packet(PacketType.Play.Client.ATTACK);
        elytraN.onPacketReceive(maceAttack);
        verify(maceAttack).setCancelled(true);

        // Removing water before region verification must abort with FLOOR_CHANGED instead of MATCH.
        blocks.clear();
        block(8, 30, 8, "water");
        var waterDescent = StallDescentEngine.findDescent(player, new Vector3d(8.5, 40, 8.5),
                new StallDescentEngine.DescentRequest(12, false, true));
        assertTrue(waterDescent.safeFluidOrStuckLanding());
        SimpleCollisionBox startBox = new SimpleCollisionBox(8.2, 40, 8.2, 8.8, 41.8, 8.8);
        StallBlockSnapshot snap = StallBlockSnapshot.capture(
                player, startBox, waterDescent.destination(), waterDescent.hitGround(), waterDescent.safeFluidOrStuckLanding());
        blocks.remove(new Vector3i(8, 30, 8));
        assertEquals(StallBlockSnapshot.MatchResult.FLOOR_CHANGED, snap.verify(serverWorld, platform));

        // Oversized snapshot fails closed with SHAFT_BLOCKED instead of leaving upper shaft unchecked.
        SimpleCollisionBox cornerBox = new SimpleCollisionBox(7.7, 250, 7.7, 8.3, 251.8, 8.3);
        StallBlockSnapshot oversized = StallBlockSnapshot.capture(player, cornerBox, new Vector3d(8.0, 10, 8.0), false, false);
        assertTrue(oversized.isOversized());
        assertEquals(StallBlockSnapshot.MatchResult.SHAFT_BLOCKED, oversized.verify(serverWorld, platform));
    }

    @Test
    void airStuckIsNotExperimentalAndCatchesSlowFallingAndFallingBoat() throws ReflectiveOperationException {
        CheckData data = AirStuck.class.getAnnotation(CheckData.class);
        assertNotNull(data);
        assertFalse(data.experimental());

        when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.SLOW_FALLING)).thenReturn(OptionalInt.of(0));
        assertEquals(0.01, StallExemptions.effectiveGravity(player), 1e-9);
        for (int i = 0; i < 6; i++) {
            nowMs += 500;
            airStuck.onPacketReceive(cancelledValidPong());
        }
        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        verify(platform, never()).setFallDistance(anyFloat());

        // Controlled boat suspended in air is not exempt and triggers setback + hit lock.
        when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.SLOW_FALLING)).thenReturn(OptionalInt.empty());
        airStuck.onRespawnNetty();
        clearInvocations(airStuck, player.getSetbackTeleportUtil());
        PacketEntity boat = mock(PacketEntity.class);
        GrimPlayerFixture.set(boat, "isBoat", true);
        GrimPlayerFixture.set(boat, "passengers", List.of(player.compensatedEntities.self));
        when(boat.getType()).thenReturn(EntityTypes.OAK_BOAT);
        when(boat.getPossibleCollisionBoxes()).thenReturn(new SimpleCollisionBox(7.8, 40, 7.8, 9.2, 40.6, 9.2));
        when(player.inVehicle()).thenReturn(true);
        when(player.compensatedEntities.self.getRiding()).thenReturn(boat);

        for (int i = 0; i < 6; i++) {
            nowMs += 500;
            airStuck.onPacketReceive(cancelledValidPong());
        }
        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));
        verify(player.getSetbackTeleportUtil(), atLeastOnce()).executeViolationSetback();
    }
}
