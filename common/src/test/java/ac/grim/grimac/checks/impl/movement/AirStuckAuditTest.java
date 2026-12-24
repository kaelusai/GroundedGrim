package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.world.PlatformChunk;
import ac.grim.grimac.platform.api.world.PlatformWorld;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.TeleportData;
import ac.grim.grimac.utils.math.Location;
import ac.grim.grimac.utils.math.Vector3dm;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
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
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AirStuckAuditTest {
    private static final ClientVersion VERSION = ClientVersion.V_1_21_4;
    private final Map<Vector3i, WrappedBlockState> blocks = new HashMap<>();
    private final BaseChunk[] sections = new BaseChunk[24];
    private GrimPlayer player;
    private AirStuck check;
    private PlatformPlayer platform;
    private PlatformWorld serverWorld;
    private PlatformChunk serverChunk;
    private PlatformLoader loader;
    private PlatformLoader previousLoader;
    private Runnable pendingTeleport;
    private long nowMs;

    @BeforeAll
    static void initialize() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        nowMs = 10_000L;
        player = GrimPlayerFixture.player();
        player.x = player.z = 8.5;
        player.y = 10;
        when(player.isExperimentalChecks()).thenReturn(true);
        doAnswer(c -> {
            ((Runnable) c.getArgument(0)).run();
            return null;
        }).when(player).runSafely(any());

        check = mock(AirStuck.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(check, "player", player);
        GrimPlayerFixture.set(check, "verbose", new VerboseBuf());
        GrimPlayerFixture.set(check, "configEnabled", true);
        GrimPlayerFixture.set(check, "isEnabled", true);
        GrimPlayerFixture.set(check, "checkData", AirStuck.class.getAnnotation(ac.grim.grimac.checks.CheckData.class));
        GrimPlayerFixture.set(check, "clock", (LongSupplier) () -> nowMs);
        check.onReload(defaultConfig());
        doReturn(true).when(check).flag(any(Verbose.Writer.class));
        doReturn(true).when(check).shouldModifyPackets();

        when(player.compensatedWorld.getChunk(0, 0)).thenReturn(new Column(0, 0, sections, new long[sections.length], 0));
        WrappedBlockState air = WrappedBlockState.getDefaultState(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion, StateTypes.AIR);
        when(player.compensatedWorld.getBlock(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                blocks.getOrDefault(new Vector3i(call.getArgument(0), call.getArgument(1), call.getArgument(2)), air));

        platform = mock(PlatformPlayer.class);
        serverWorld = mock(PlatformWorld.class);
        serverChunk = mock(PlatformChunk.class);
        when(platform.isOnline()).thenReturn(true);
        when(platform.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(platform.getWorld()).thenReturn(serverWorld);
        when(platform.getPosition()).thenAnswer(call -> new Vector3d(player.x, player.y, player.z));
        when(platform.teleportAsync(any())).thenReturn(CompletableFuture.completedFuture(true));
        when(serverWorld.isOwnedByCurrentRegion(anyInt(), anyInt())).thenReturn(true);
        when(serverWorld.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        when(serverWorld.getChunkAt(0, 0)).thenReturn(serverChunk);
        when(serverChunk.getBlockID(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                blocks.getOrDefault(new Vector3i(call.getArgument(0), call.getArgument(1), call.getArgument(2)), air).getGlobalId());
        when(serverWorld.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                blocks.getOrDefault(new Vector3i(call.getArgument(0), call.getArgument(1), call.getArgument(2)), air));
        GrimPlayerFixture.set(player, "platformPlayer", platform);

        previousLoader = GrimAPI.INSTANCE.getLoader();
        loader = mock(PlatformLoader.class, RETURNS_DEEP_STUBS);
        when(loader.getPlatformServer().getTPS()).thenReturn(20.0);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", loader);
        var scheduler = loader.getScheduler().getEntityScheduler();
        doAnswer(call -> {
            pendingTeleport = call.getArgument(2);
            return null;
        }).when(scheduler).execute(any(), any(), any(), isNull(), eq(0L));
    }

    @AfterEach
    void restoreLoader() throws ReflectiveOperationException {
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
        assertNotNull(parsed, state);
        assertNotEquals(StateTypes.AIR, parsed.getType(), state);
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

    private PacketReceiveEvent move(double x, double y, double z) {
        return move(x, y, z, false);
    }

    private PacketReceiveEvent move(double x, double y, double z, boolean onGround) {
        PacketReceiveEvent event = packet(PacketType.Play.Client.PLAYER_POSITION);
        doReturn(new WrapperPlayClientPlayerFlying(true, false, onGround,
                new com.github.retrooper.packetevents.protocol.world.Location(x, y, z, 0, 0)))
                .when(event).getLastUsedWrapper();
        return event;
    }

    private void feedStallPongs(int steps, long stepMs) {
        for (int i = 0; i < steps; i++) {
            nowMs += stepMs;
            check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        }
    }

    @Test
    void standingOnGroundAndExitingExemptionResetTimer() {
        player.y = 1;
        block(8, 0, 8, "stone");
        feedStallPongs(6, 500);
        verify(check, never()).flag(any(Verbose.Writer.class));

        blocks.remove(new Vector3i(8, 0, 8));
        nowMs += 50;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        verify(check, never()).flag(any(Verbose.Writer.class));

        feedStallPongs(5, 500);
        verify(check, times(1)).flag(any(Verbose.Writer.class));
    }

    @Test
    void standingOnBoatOrShulkerHasGroundSupportOnlyCloseUnderFeet() {
        when(player.compensatedWorld.isNearHardEntity(any())).thenReturn(true);
        assertTrue(check.hasGroundSupport());
        when(player.compensatedWorld.isNearHardEntity(any())).thenReturn(false);
        assertFalse(check.hasGroundSupport());
    }

    @Test
    void cobwebExemptsOnlyWhilePresentInCompensatedWorld() {
        block(8, 10, 8, "cobweb");
        feedStallPongs(6, 500);
        verify(check, never()).flag(any(Verbose.Writer.class));

        blocks.remove(new Vector3i(8, 10, 8));
        feedStallPongs(6, 500);
        verify(check, times(1)).flag(any(Verbose.Writer.class));
    }

    @Test
    void inactiveCheckDoesNotScanWorldChunks() throws ReflectiveOperationException {
        GrimPlayerFixture.set(check, "configEnabled", false);
        feedStallPongs(6, 500);
        verify(player.compensatedWorld, never()).getChunk(anyInt(), anyInt());
        verify(check, never()).flag(any(Verbose.Writer.class));
    }

    @Test
    void lagBurstAndLowTpsDoNotFalseFlagWhileFoliaNanTpsWorks() {
        nowMs += 3000;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        verify(check, never()).flag(any(Verbose.Writer.class));

        when(loader.getPlatformServer().getTPS()).thenReturn(15.0);
        feedStallPongs(6, 500);
        verify(check, never()).flag(any(Verbose.Writer.class));

        when(loader.getPlatformServer().getTPS()).thenReturn(Double.NaN);
        feedStallPongs(6, 500);
        verify(check, times(1)).flag(any(Verbose.Writer.class));
    }

    @Test
    void descentStopsInsideWaterCobwebAndTwoStageOverLava() {
        player.y = 15;
        block(8, 10, 8, "water");
        block(8, 5, 8, "stone");
        var waterRes = StallDescentEngine.findDescent(player, new Vector3d(8.5, 15, 8.5),
                new StallDescentEngine.DescentRequest(12, false, true));
        assertEquals(10.1, waterRes.destination().y, 1e-6);
        assertTrue(waterRes.safeFluidOrStuckLanding());

        blocks.clear();
        block(8, 10, 8, "cobweb");
        var webRes = StallDescentEngine.findDescent(player, new Vector3d(8.5, 15, 8.5),
                new StallDescentEngine.DescentRequest(12, false, true));
        assertEquals(10.5, webRes.destination().y, 1e-6);
        assertTrue(webRes.safeFluidOrStuckLanding());

        blocks.clear();
        block(8, 10, 8, "lava");
        var lavaStage1 = StallDescentEngine.findDescent(player, new Vector3d(8.5, 15, 8.5),
                new StallDescentEngine.DescentRequest(12, false, true));
        assertEquals(11.01, lavaStage1.destination().y, 1e-6);
        var lavaStage2 = StallDescentEngine.findDescent(player, new Vector3d(8.5, 11.01, 8.5),
                new StallDescentEngine.DescentRequest(12, false, true));
        assertEquals(10.5, lavaStage2.destination().y, 1e-6);
    }

    @Test
    void configurationDuplicateCancelledAndMc263TeleportConfirmHandled() {
        PacketReceiveEvent cfg = mock(PacketReceiveEvent.class);
        when(cfg.getConnectionState()).thenReturn(ConnectionState.CONFIGURATION);
        when(cfg.getPacketType()).thenReturn(PacketType.Play.Client.PONG);
        nowMs += 3000;
        check.onPacketReceive(cfg);
        verify(check, never()).flag(any(Verbose.Writer.class));

        player.packetStateData.lastPacketWasOnePointSeventeenDuplicate = true;
        feedStallPongs(6, 500);
        verify(check, never()).flag(any(Verbose.Writer.class));
        player.packetStateData.lastPacketWasOnePointSeventeenDuplicate = false;

        check.onReload(defaultConfig());
        feedStallPongs(4, 400);
        player.packetStateData.lastPacketWasTeleport = true;
        check.onPacketReceive(packet(PacketType.Play.Client.TELEPORT_CONFIRM));
        player.packetStateData.lastPacketWasTeleport = false;
        nowMs += 500;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        verify(check, never()).flag(any(Verbose.Writer.class));
    }

    @Test
    void voidHighAltitudeAndBedrockFloorDescendInBoundedSteps() {
        player.y = 320;
        feedStallPongs(6, 500);
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        ArgumentCaptor<Location> cap = ArgumentCaptor.forClass(Location.class);
        verify(platform).teleportAsync(cap.capture());
        assertEquals(308.0, cap.getValue().getY(), 1e-6);

        var voidRes = StallDescentEngine.findDescent(player, new Vector3d(8.5, -63, 8.5),
                new StallDescentEngine.DescentRequest(12, false, true));
        assertEquals(-75.0, voidRes.destination().y, 1e-6);

        block(8, -64, 8, "bedrock");
        var bedrockRes = StallDescentEngine.findDescent(player, new Vector3d(8.5, -60, 8.5),
                new StallDescentEngine.DescentRequest(12, true, false));
        assertEquals(-63.0, bedrockRes.destination().y, 1e-6);
    }

    @Test
    void accruesPriorAndDropFallDistanceEvenWhenTeleportWipesFallAndBlocksMaceHits() {
        block(8, 0, 8, "stone");
        AtomicReference<Float> serverFall = new AtomicReference<>(15.0f);
        when(platform.getFallDistance()).thenAnswer(c -> serverFall.get());
        doAnswer(c -> {
            serverFall.set(c.getArgument(0));
            return null;
        }).when(platform).setFallDistance(anyFloat());
        // Simulate Fabric 1.21.2+ wiping fallDistance inside teleportAsync.
        when(platform.teleportAsync(any())).thenAnswer(c -> {
            serverFall.set(0.0f);
            return CompletableFuture.completedFuture(true);
        });

        feedStallPongs(6, 500);
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        assertEquals(24.0f, serverFall.get(), 1e-4f);

        player.packetStateData.lastPacketWasTeleport = true;
        check.onPacketReceive(move(8.5, 5.0, 8.5));
        player.packetStateData.lastPacketWasTeleport = false;
        PacketReceiveEvent attackInAir = packet(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attackInAir);
        verify(attackInAir).setCancelled(true);
        verify(player, never()).onPacketCancel();

        player.y = 1.0;
        player.onGround = true;
        player.fallDistance = 0;
        nowMs += 100;
        check.onPacketReceive(move(8.5, 1.0, 8.5, true));
        PacketReceiveEvent attackOnGround = packet(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attackOnGround);
        verify(attackOnGround, never()).setCancelled(true);
    }

    @Test
    void singleElytraActivationFreezeCaughtAndResyncsGliding() {
        player.isGliding = true;
        feedStallPongs(6, 500);
        verify(check, times(1)).flag(any(Verbose.Writer.class));
        verify(player).resyncGlidingState();
        assertNotNull(pendingTeleport);
    }

    @Test
    void unackedSetbackAfterPostTeleportTransactionDescendsFromSetbackPos() {
        Vector3d sbPos = new Vector3d(8.5, 8.0, 8.5);
        SetBackData sb = new SetBackData(
                new TeleportData(sbPos, 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 5, 1),
                0, 0, null, false, false);
        when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(sb);
        when(platform.getPosition()).thenReturn(sbPos);
        player.lastTransactionReceived.set(10);

        block(8, 0, 8, "stone");
        feedStallPongs(6, 500);
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        ArgumentCaptor<Location> cap = ArgumentCaptor.forClass(Location.class);
        verify(platform).teleportAsync(cap.capture());
        assertEquals(1.0, cap.getValue().getY(), 1e-6);
    }

    @Test
    void zeroPlayerGravityFallsBackToAttributeAndSlowMoAccumulatesDebt() {
        // Fixture sets Attributes.GRAVITY to 0.08, so zero cached gravity is not exempt.
        player.gravity = 0.0;
        // Slow-motion: 1 tiny valid move every 1.2s drains only 100ms while accruing 1200ms.
        for (int i = 0; i < 4; i++) {
            nowMs += 400;
            check.onPacketReceive(packet(PacketType.Play.Client.PONG));
            nowMs += 400;
            check.onPacketReceive(packet(PacketType.Play.Client.PONG));
            nowMs += 400;
            player.y -= 0.0784;
            check.onPacketReceive(move(player.x, player.y, player.z));
        }
        verify(check, atLeastOnce()).flag(any(Verbose.Writer.class));
    }

    @Test
    void nonSolidShaftChangeIgnoredAndFloorAbortRetriesFast() {
        block(8, 0, 8, "stone");
        feedStallPongs(6, 500);
        assertNotNull(pendingTeleport);
        blocks.put(new Vector3i(8, 5, 8), WrappedBlockState.getDefaultState(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion, StateTypes.TORCH));
        pendingTeleport.run();
        verify(platform, times(1)).teleportAsync(any());

        pendingTeleport = null;
        nowMs += 3100;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        assertNotNull(pendingTeleport);
        blocks.remove(new Vector3i(8, 0, 8));
        pendingTeleport.run();
        verify(platform, times(1)).teleportAsync(any());

        pendingTeleport = null;
        // Between the 250ms floor-abort retry and the 3000ms flag cooldown.
        nowMs += 300;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        assertNotNull(pendingTeleport);
    }

    @Test
    void fencePlacedBelowMidAirDestinationAbortsTeleport() {
        // Fence at y=7 has a 1.5-block hitbox reaching y=8.5, blocking the y=8 landing.
        player.y = 20;
        feedStallPongs(6, 500);
        assertNotNull(pendingTeleport);
        blocks.put(new Vector3i(8, 7, 8), WrappedBlockState.getDefaultState(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion, StateTypes.OAK_FENCE));
        pendingTeleport.run();
        verify(platform, never()).teleportAsync(any());
    }

    @Test
    void microJitterWithin001ToleranceAllowedAndOptInPollDataWorks() {
        block(8, 0, 8, "stone");
        feedStallPongs(6, 500);
        assertNotNull(pendingTeleport);
        // 0.0005 jitter exceeds 1.21.2 threshold (0.0002) but stays within 0.01 tolerance.
        when(platform.getPosition()).thenReturn(new Vector3d(8.5005, 10.0, 8.5));
        pendingTeleport.run();
        verify(platform, times(1)).teleportAsync(any());

        ConfigManager cfg = defaultConfig();
        when(cfg.getIntElse(eq("AirStuck.socket-freeze-ticks"), anyInt())).thenReturn(40);
        check.onReload(cfg);
        pendingTeleport = null;
        player.lastAnyPacketNanos = System.nanoTime() - 3_000_000_000L;
        nowMs += 2000;
        check.onPollData();
        assertNotNull(pendingTeleport);
    }

    @Test
    void deepClipFallsBackToLastKnownGoodPositionWithoutDeadlock() {
        block(8, 10, 8, "stone");
        block(8, 11, 8, "stone");
        block(8, 0, 8, "stone");
        player.getSetbackTeleportUtil().lastKnownGoodPosition =
                new SetbackTeleportUtil.SetbackPosWithVector(new Vector3d(9.5, 10.0, 8.5), new Vector3dm());
        when(platform.getPosition()).thenReturn(new Vector3d(9.5, 10.0, 8.5));

        feedStallPongs(6, 500);
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        ArgumentCaptor<Location> cap = ArgumentCaptor.forClass(Location.class);
        verify(platform).teleportAsync(cap.capture());
        assertEquals(9.5, cap.getValue().getX(), 1e-6);
    }
}
