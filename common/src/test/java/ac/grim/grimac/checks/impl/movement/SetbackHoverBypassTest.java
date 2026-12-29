package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.checks.impl.elytra.ElytraN;
import ac.grim.grimac.checks.impl.prediction.Phase;
import ac.grim.grimac.checks.impl.velocity.ExplosionHandler;
import ac.grim.grimac.checks.impl.velocity.KnockbackHandler;
import ac.grim.grimac.manager.LastInstanceManager;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.platform.api.player.BlockTranslator;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.world.PlatformChunk;
import ac.grim.grimac.platform.api.world.PlatformWorld;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.MovementCheckRunner;
import ac.grim.grimac.predictionengine.PointThreeEstimator;
import ac.grim.grimac.predictionengine.UncertaintyHandler;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.TeleportData;
import ac.grim.grimac.utils.latency.CompensatedFireworks;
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

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SetbackHoverBypassTest {
    private static final ClientVersion VERSION = ClientVersion.V_1_21_4;
    private final Map<Vector3i, WrappedBlockState> blocks = new HashMap<>();
    private final BaseChunk[] sections = new BaseChunk[24];
    private GrimPlayer player;
    private AirStuck airStuck;
    private ElytraN elytraN;
    private PlatformPlayer platform;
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
        pendingTeleport = null;
        blocks.clear();
        player = GrimPlayerFixture.player();
        player.x = player.z = 8.5;
        player.y = 87.7;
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
        PlatformWorld serverWorld = mock(PlatformWorld.class);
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

    private void setBlock(int x, int y, int z, String name) {
        ClientVersion blockVer = ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion;
        WrappedBlockState parsed = WrappedBlockState.getDefaultState(blockVer, StateTypes.getByName(name));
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

    private PacketReceiveEvent pong() {
        player.packetStateData.lastTransactionPacketWasValid = true;
        PacketReceiveEvent event = packet(PacketType.Play.Client.PONG);
        when(event.isCancelled()).thenReturn(true);
        return event;
    }

    private PacketReceiveEvent move(double x, double y, double z, boolean onGround) {
        PacketReceiveEvent event = packet(PacketType.Play.Client.PLAYER_POSITION);
        doReturn(new WrapperPlayClientPlayerFlying(true, false, onGround,
                new com.github.retrooper.packetevents.protocol.world.Location(x, y, z, 0, 0)))
                .when(event).getLastUsedWrapper();
        return event;
    }

    @Test
    void fiveTickSetbackHoverLoopWithHeldPongsStillFlagsAirStuckAndDescends() {
        setBlock(8, 76, 8, "stone");
        when(player.getTransactionPing()).thenReturn(50);

        for (int cycle = 0; cycle < 10; cycle++) {
            int sbTx = 100 + cycle * 10;
            player.lastTransactionSent.set(sbTx + 2);
            player.lastTransactionReceived.set(sbTx - 2);

            SetBackData grimSb = new SetBackData(
                    new TeleportData(new Vector3d(8.5, 87.7, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), sbTx, -1 - cycle),
                    0, 0, null, false, false, nowMs);
            when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(grimSb);
            when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);

            // Ticks 1-4: PONG withheld (lastTx <= sbTx), spoofed groundY/groundY+1/groundY + FLYING.
            nowMs += 50;
            airStuck.onPacketReceive(move(8.5, 77.0, 8.5, true));
            nowMs += 50;
            airStuck.onPacketReceive(move(8.5, 78.0, 8.5, false));
            nowMs += 50;
            airStuck.onPacketReceive(move(8.5, 77.0, 8.5, true));
            nowMs += 50;
            airStuck.onPacketReceive(packet(PacketType.Play.Client.PLAYER_FLYING));

            // Tick 5: PONG arrives to confirm setback transaction, then client accepts Grim setback at same height.
            nowMs += 50;
            player.lastTransactionReceived.set(sbTx);
            airStuck.onPacketReceive(pong());
            grimSb.setComplete(true);
            when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(false);
            player.packetStateData.lastPacketWasTeleport = true;
            player.packetStateData.lastTeleportWasGrimSetback = true;
            airStuck.onPacketReceive(move(8.5, 87.7, 8.5, false));
            player.packetStateData.lastPacketWasTeleport = false;
            player.packetStateData.lastTeleportWasGrimSetback = false;
        }

        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));
        assertNotNull(pendingTeleport);
        // Accepting Grim setbacks must NOT self-cancel the queued descent ticket before EntityScheduler runs.
        pendingTeleport.run();
        verify(platform, atLeastOnce()).teleportAsync(any());
    }

    @Test
    void phaseBBlinkWithKeepAliveAnd150PongBurstTriggersImmediatelyDespitePeakPingAndDebounce() {
        setBlock(8, 76, 8, "stone");
        when(player.getTransactionPing()).thenReturn(50);

        for (int i = 0; i < 6; i++) {
            nowMs += 250;
            player.y -= 0.05;
            airStuck.onPacketReceive(move(8.5, player.y, 8.5, false));
        }

        // Start 3.1s blink: only 2 KEEP_ALIVE arrive spaced >250ms (so inboundTicks == 2 before burst).
        player.lastTransactionSent.set(500);
        player.lastTransactionReceived.set(450);
        nowMs += 1000;
        airStuck.onPacketReceive(packet(PacketType.Play.Client.KEEP_ALIVE));
        nowMs += 1000;
        airStuck.onPacketReceive(packet(PacketType.Play.Client.KEEP_ALIVE));

        // First PONG is pre-stall (tx < 500) with peak ping 3100ms, eating the 50ms sim window.
        nowMs += 1100;
        when(player.getTransactionPing()).thenReturn(3100);
        player.lastTransactionReceived.set(460);
        airStuck.onPacketReceive(pong());

        when(player.getTransactionPing()).thenReturn(50);
        player.lastTransactionReceived.set(505);
        airStuck.onPacketReceive(pong());

        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));
        assertNotNull(pendingTeleport);
    }

    @Test
    void heldPongAfterGrimSetbackDoesNotExemptElytraN() {
        player.isGliding = true;
        when(player.getTransactionPing()).thenReturn(60);
        SetBackData grimSb = new SetBackData(
                new TeleportData(new Vector3d(8.5, 87.7, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 200, -5),
                0, 0, null, false, false, nowMs);
        when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(grimSb);
        when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
        player.lastTransactionSent.set(205);
        player.lastTransactionReceived.set(195);

        for (int i = 0; i < 8; i++) {
            nowMs += 350;
            elytraN.onPacketReceive(move(8.5, 87.7, 8.5, false));
        }

        verify(elytraN, atLeastOnce()).flag(any(Verbose.Writer.class));
    }

    @Test
    void handleTeleportClearsUncertaintyAndPointThreeWithoutBreakingVanillaOnGround() throws Exception {
        Phase phase = mock(Phase.class);
        when(player.checkManager.get(Phase.class)).thenReturn(phase);
        when(player.checkManager.getExplosionHandler()).thenReturn(mock(ExplosionHandler.class));
        when(player.checkManager.getKnockbackHandler()).thenReturn(mock(KnockbackHandler.class));
        player.clientVelocity = new Vector3dm();
        player.actualMovement = new Vector3dm();
        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        PointThreeEstimator p3 = mock(PointThreeEstimator.class);
        GrimPlayerFixture.set(player, "pointThreeEstimator", p3);
        GrimPlayerFixture.set(player, "fireworks", new CompensatedFireworks(player));
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));
        MovementCheckRunner runner = mock(MovementCheckRunner.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(runner, "player", player);

        player.uncertaintyHandler.onGroundUncertain = true;
        player.uncertaintyHandler.lastPacketWasGroundPacket = true;
        player.uncertaintyHandler.lastMovementWasZeroPointZeroThree = true;
        player.onGround = true;
        player.lastOnGround = true;
        player.clientClaimsLastOnGround = true;
        player.packetStateData.packetPlayerOnGround = true;

        SetBackData airSetback = new SetBackData(
                new TeleportData(new Vector3d(8.5, 87.7, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 10, -1),
                0, 0, null, false, false, nowMs);
        airSetback.setOnGround(false);
        PositionUpdate airTp = new PositionUpdate(
                new Vector3d(8.5, 77.0, 8.5), new Vector3d(8.5, 87.7, 8.5), false, airSetback, airSetback.getTeleportData(), true);

        runner.processAndCheckMovementPacket(airTp);

        assertFalse(player.uncertaintyHandler.onGroundUncertain);
        assertFalse(player.uncertaintyHandler.lastPacketWasGroundPacket);
        assertFalse(player.uncertaintyHandler.lastMovementWasZeroPointZeroThree);
        verify(p3).resetOnTeleport();
        // Vanilla ClientPacketListener.handleMovePlayer preserves entity.onGround across teleports.
        assertTrue(player.onGround);
        assertTrue(player.lastOnGround);
        assertTrue(player.clientClaimsLastOnGround);
        assertTrue(player.packetStateData.packetPlayerOnGround);

        player.uncertaintyHandler.lastMovementWasZeroPointZeroThree = true;
        TeleportData relTpData = new TeleportData(
                new Vector3d(0, 0, 0), 0, 0, new Vector3d(0, 0, 0), RelativeFlag.X.or(RelativeFlag.DELTA_Y), 12, 2);
        PositionUpdate relTp = new PositionUpdate(
                new Vector3d(8.5, 87.7, 8.5), new Vector3d(8.5, 87.7, 8.5), false, null, relTpData, true);
        runner.processAndCheckMovementPacket(relTp);
        assertTrue(player.uncertaintyHandler.lastMovementWasZeroPointZeroThree);
    }

    @Test
    void blockedSpoofIntoWaterAndGroundDoesNotExemptAirStuckOrElytraN() {
        setBlock(8, 76, 8, "stone");
        setBlock(8, 77, 8, "water");
        when(player.getTransactionPing()).thenReturn(50);

        SetBackData grimSb = new SetBackData(
                new TeleportData(new Vector3d(8.5, 87.7, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 200, -5),
                0, 0, null, false, false, nowMs);
        when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(grimSb);
        when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
        player.lastTransactionSent.set(205);
        player.lastTransactionReceived.set(200);

        player.y = 77.0;
        player.onGround = true;
        player.lastOnGround = true;
        player.wasTouchingWater = true;

        for (int i = 0; i < 8; i++) {
            nowMs += 350;
            airStuck.onPacketReceive(move(8.5, 77.0, 8.5, true));
        }
        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));

        player.isGliding = true;
        for (int i = 0; i < 9; i++) {
            nowMs += 350;
            elytraN.onPacketReceive(move(8.5, 77.0, 8.5, true));
        }
        verify(elytraN, atLeastOnce()).flag(any(Verbose.Writer.class));
    }

    @Test
    void microHorizontalStepDuringStallDoesNotBlockInboundProofOrCancelDescent() {
        setBlock(8, 76, 8, "stone");
        when(player.getTransactionPing()).thenReturn(50);
        airStuck.onPacketReceive(move(8.5, 87.7, 8.5, false));

        player.lastTransactionSent.set(500);
        player.lastTransactionReceived.set(500);
        nowMs += 700;
        airStuck.onPacketReceive(packet(PacketType.Play.Client.KEEP_ALIVE));
        nowMs += 700;
        airStuck.onPacketReceive(packet(PacketType.Play.Client.KEEP_ALIVE));
        nowMs += 800;
        airStuck.onPacketReceive(move(8.52, 87.7, 8.5, false));
        airStuck.onPacketReceive(pong());

        verify(airStuck, atLeastOnce()).flag(any(Verbose.Writer.class));
        assertNotNull(pendingTeleport);

        airStuck.onPacketReceive(move(8.54, 87.7, 8.5, false));
        pendingTeleport.run();
        verify(platform, atLeastOnce()).teleportAsync(any());

        pendingTeleport = null;
        clearInvocations(platform);
        player.isGliding = true;
        elytraN.onPacketReceive(move(8.5, 87.7, 8.5, false));
        for (int i = 0; i < 8; i++) {
            nowMs += 350;
            elytraN.onPacketReceive(pong());
        }
        assertNotNull(pendingTeleport);
        elytraN.onPacketReceive(move(8.52, 87.7, 8.5, false));
        pendingTeleport.run();
        verify(platform, atLeastOnce()).teleportAsync(any());
    }

    @Test
    void legitHighPing950MsTwoSetbacksDoNotFalse() {
        setBlock(8, 76, 8, "stone");
        when(player.getTransactionPing()).thenReturn(950);

        for (int sbIdx = 0; sbIdx < 2; sbIdx++) {
            int sbTx = 300 + sbIdx * 10;
            SetBackData sb = new SetBackData(
                    new TeleportData(new Vector3d(8.5, 87.7, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), sbTx, -1 - sbIdx),
                    0, 0, null, false, false, nowMs);
            when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(sb);
            when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
            player.lastTransactionSent.set(sbTx + 1);
            player.lastTransactionReceived.set(sbTx - 1);

            for (int tick = 0; tick < 19; tick++) {
                nowMs += 50;
                airStuck.onPacketReceive(move(8.5, 87.7, 8.5, false));
            }
            player.lastTransactionReceived.set(sbTx);
            sb.setComplete(true);
            when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(false);
            player.packetStateData.lastPacketWasTeleport = true;
            player.packetStateData.lastTeleportWasGrimSetback = true;
            airStuck.onPacketReceive(move(8.5, 87.7, 8.5, false));
            player.packetStateData.lastPacketWasTeleport = false;
            player.packetStateData.lastTeleportWasGrimSetback = false;
        }
        verify(airStuck, never()).flag(any(Verbose.Writer.class));
    }

    @Test
    void legitimateHighPingRealLagSpikeAndPluginTeleportDoNotFalse() {
        setBlock(8, 76, 8, "stone");
        when(player.getTransactionPing()).thenReturn(600);

        SetBackData singleSb = new SetBackData(
                new TeleportData(new Vector3d(8.5, 87.7, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 50, -1),
                0, 0, null, false, false, nowMs);
        when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(singleSb);
        when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
        for (int i = 0; i < 6; i++) {
            nowMs += 100;
            airStuck.onPacketReceive(move(8.5, 87.7, 8.5, false));
        }
        verify(airStuck, never()).flag(any(Verbose.Writer.class));

        SetBackData pluginTp = new SetBackData(
                new TeleportData(new Vector3d(50.5, 90.0, 50.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 60, 1),
                0, 0, null, false, true, nowMs);
        when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(pluginTp);
        when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(false);
        player.x = 50.5;
        player.y = 90.0;
        player.z = 50.5;
        player.packetStateData.lastPacketWasTeleport = true;
        airStuck.onPacketReceive(move(50.5, 90.0, 50.5, false));
        player.packetStateData.lastPacketWasTeleport = false;

        nowMs += 3100;
        player.lastTransactionSent.set(100);
        player.lastTransactionReceived.set(100);
        airStuck.onPacketReceive(pong());
        airStuck.onPacketReceive(pong());
        verify(airStuck, never()).flag(any(Verbose.Writer.class));
    }
}
