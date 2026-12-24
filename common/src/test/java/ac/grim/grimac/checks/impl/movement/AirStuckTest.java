package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.platform.api.player.BlockTranslator;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.world.PlatformChunk;
import ac.grim.grimac.platform.api.world.PlatformWorld;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.math.Location;
import ac.grim.grimac.utils.math.Vector3dm;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AirStuckTest {
    private static final ClientVersion VERSION = ClientVersion.V_1_21_4;
    private final Map<Vector3i, WrappedBlockState> blocks = new HashMap<>();
    private final BaseChunk[] sections = new BaseChunk[24];
    private GrimPlayer player;
    private AirStuck check;
    private PlatformPlayer platform;
    private PlatformWorld serverWorld;
    private PlatformChunk serverChunk;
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
        player.y = 5;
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

        when(player.compensatedWorld.getChunk(0, 0)).thenReturn(new Column(0, 0, sections, new long[sections.length], 0));
        WrappedBlockState air = WrappedBlockState.getDefaultState(VERSION, StateTypes.AIR);
        when(player.compensatedWorld.getBlock(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                blocks.getOrDefault(new Vector3i(call.getArgument(0), call.getArgument(1), call.getArgument(2)), air));

        platform = mock(PlatformPlayer.class);
        serverWorld = mock(PlatformWorld.class);
        serverChunk = mock(PlatformChunk.class);
        when(platform.isOnline()).thenReturn(true);
        when(platform.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(platform.getWorld()).thenReturn(serverWorld);
        when(platform.getPosition()).thenAnswer(call -> new Vector3d(player.x, player.y, player.z));
        when(platform.getBlockTranslator()).thenReturn(BlockTranslator.IDENTITY);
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
        PlatformLoader loader = mock(PlatformLoader.class, RETURNS_DEEP_STUBS);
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
        var type = state.indexOf('[') >= 0 ? null : StateTypes.getByName(state);
        WrappedBlockState parsed = type != null
                ? WrappedBlockState.getDefaultState(VERSION, type)
                : WrappedBlockState.getByString(VERSION, "minecraft:" + state);
        assertNotNull(parsed, state);
        assertNotEquals(StateTypes.AIR, parsed.getType(), state);
        blocks.put(new Vector3i(x, y, z), parsed);
        int sectionIndex = (y + 64) >> 4;
        if (sections[sectionIndex] == null) {
            BaseChunk section = mock(BaseChunk.class);
            sections[sectionIndex] = section;
            int baseY = (sectionIndex << 4) - 64;
            WrappedBlockState air = WrappedBlockState.getDefaultState(VERSION, StateTypes.AIR);
            when(section.get(any(ClientVersion.class), anyInt(), anyInt(), anyInt(), eq(false))).thenAnswer(call ->
                    blocks.getOrDefault(new Vector3i(call.getArgument(1), baseY + (int) call.getArgument(2), call.getArgument(3)), air));
        }
    }

    private PacketReceiveEvent packet(PacketType.Play.Client type) {
        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        when(event.getConnectionState()).thenReturn(ConnectionState.PLAY);
        when(event.getPacketType()).thenReturn(type);
        return event;
    }

    private void advanceAndStall() {
        nowMs += 400;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        nowMs += 600;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        nowMs += 600;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        nowMs += 600;
        check.onPacketReceive(packet(PacketType.Play.Client.PONG));
    }

    @Test
    void doesNotTurnInitialPenetrationIntoAnUndergroundLanding() {
        SimpleCollisionBox body = new SimpleCollisionBox(.2, .99, .2, .8, 2.79, .8);
        SimpleCollisionBox surface = new SimpleCollisionBox(0, 0, 0, 1, 1, 1);
        SimpleCollisionBox lower = new SimpleCollisionBox(0, -1, 0, 1, 0, 1);
        assertEquals(-.08, surface.collideY(body, -.08));
        assertNull(AirStuck.findLandingY(body, 5, List.of(surface, lower)));
        player.y = .99;
        block(8, 0, 8, "stone");
        block(8, -1, 8, "stone");
        assertNull(check.findLanding(5));
    }

    @ParameterizedTest
    @CsvSource({"bottom,0.5", "top,1.0", "double,1.0"})
    void landsOnActualSlabSurface(String type, double height) {
        block(8, 0, 8, "stone_slab[type=" + type + ",waterlogged=false]");
        assertEquals(new Vector3d(8.5, height, 8.5), check.findLanding(10));
    }

    @Test
    void firstFloorStopsDescentBeforeCaveBelow() {
        block(8, 2, 8, "stone");
        block(8, -10, 8, "stone");
        assertEquals(new Vector3d(8.5, 3, 8.5), check.findLanding(30));
    }

    @Test
    void usesWholeFootprintAndPoseInsteadOfCentreBlockOrFixedHeight() {
        player.x = 8.8;
        block(9, 0, 8, "stone");
        assertEquals(new Vector3d(8.8, 1, 8.5), check.findLanding(10));
        SimpleCollisionBox ceiling = new SimpleCollisionBox(0, 2.7, 0, 1, 3.7, 1);
        SimpleCollisionBox floor = new SimpleCollisionBox(0, 0, 0, 1, 1, 1);
        assertNull(AirStuck.findLandingY(new SimpleCollisionBox(.2, 1.1, .2, .8, 2.9, .8), 2, List.of(ceiling, floor)));
        assertEquals(1.0, AirStuck.findLandingY(new SimpleCollisionBox(.2, 1.1, .2, .8, 2.6, .8), 2, List.of(ceiling, floor)));
    }

    @Test
    void requiresGroundAndDoesNotTeleportToEndOfFallBudget() {
        assertNull(check.findLanding(10));
        block(8, -20, 8, "stone");
        assertNull(check.findLanding(10));
        player.y = -63;
        assertNull(check.findLanding(10));
    }

    @Test
    void groundedPlayerIsNotMovedDown() {
        player.y = 1;
        block(8, 0, 8, "stone");
        block(8, -10, 8, "stone");
        assertNull(check.findLanding(20));
    }

    @Test
    void refusesMissingOrUnacknowledgedCollisionChunks() {
        block(8, 0, 8, "stone");
        when(player.compensatedWorld.getChunk(0, 0)).thenReturn(null);
        assertNull(check.findLanding(10));
        when(player.compensatedWorld.getChunk(0, 0)).thenReturn(new Column(0, 0, sections, new long[sections.length], 10));
        assertNull(check.findLanding(10));
        when(player.compensatedWorld.getChunk(0, 0)).thenReturn(new Column(0, 0, sections, new long[sections.length], 0));
        player.x = 15.9;
        assertNull(check.findLanding(10));
    }

    @Test
    void ignoresPlatformPositionAndPreservesPredictionState() throws ReflectiveOperationException {
        PlatformPlayer customPlatform = mock(PlatformPlayer.class);
        when(customPlatform.getPosition()).thenReturn(new Vector3d(8.5, -5, 8.5));
        GrimPlayerFixture.set(player, "platformPlayer", customPlatform);
        player.boundingBox = new SimpleCollisionBox(8, 5, 8, 9, 7, 9);
        player.actualMovement = new Vector3dm(.1, -.2, .3);
        SimpleCollisionBox originalBox = player.boundingBox;
        Vector3dm originalMovement = player.actualMovement;
        block(8, 0, 8, "stone");
        assertEquals(new Vector3d(8.5, 1, 8.5), check.findLanding(10));
        assertSame(originalBox, player.boundingBox);
        assertSame(originalMovement, player.actualMovement);
        assertEquals(5, player.y);
        verify(customPlatform, never()).getPosition();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void respectsFlagGateAndValidatesBeforeServerTeleport(boolean flagged) {
        block(8, 0, 8, "stone");
        doReturn(flagged).when(check).flag(any(Verbose.Writer.class));
        doReturn(true).when(check).shouldModifyPackets();
        advanceAndStall();
        verify(platform, never()).teleportAsync(any());
        if (!flagged) {
            assertNull(pendingTeleport);
            // Rejected flag must not arm flagCooldownMs.
            doReturn(true).when(check).flag(any(Verbose.Writer.class));
            nowMs += 100;
            check.onPacketReceive(packet(PacketType.Play.Client.PONG));
            assertNotNull(pendingTeleport);
            return;
        }
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        ArgumentCaptor<Location> destination = ArgumentCaptor.forClass(Location.class);
        verify(platform).teleportAsync(destination.capture());
        assertEquals(8.5, destination.getValue().getX());
        assertEquals(1, destination.getValue().getY());
        assertEquals(8.5, destination.getValue().getZ());
        assertSame(serverWorld, destination.getValue().getWorld());
        verify(platform, never()).resetFallDistance();
        verify(platform).setFallDistance(4.0f);
    }

    @ParameterizedTest
    @ValueSource(strings = {"position", "worldEpoch", "floor", "obstruction", "unloaded", "offRegion",
            "dead", "offline", "serverFlight", "spectator", "noSetback", "modify", "disabled"})
    void abandonsTeleportWhenEntityThreadStateIsUnsafe(String change) throws ReflectiveOperationException {
        block(8, 0, 8, "stone");
        doReturn(true).when(check).flag(any(Verbose.Writer.class));
        doReturn(true).when(check).shouldModifyPackets();
        advanceAndStall();
        assertNotNull(pendingTeleport);
        switch (change) {
            case "position" -> when(platform.getPosition()).thenReturn(new Vector3d(8.5, 20, 8.5));
            case "worldEpoch" -> check.onRespawnRegionThread();
            case "floor" -> blocks.put(new Vector3i(8, 0, 8), WrappedBlockState.getDefaultState(VERSION, StateTypes.AIR));
            case "obstruction" -> blocks.put(new Vector3i(8, 1, 8), WrappedBlockState.getDefaultState(VERSION, StateTypes.STONE));
            case "unloaded" -> when(serverWorld.isChunkLoaded(0, 0)).thenReturn(false);
            case "offRegion" -> when(serverWorld.isOwnedByCurrentRegion(0, 0)).thenReturn(false);
            case "dead" -> when(platform.isDead()).thenReturn(true);
            case "offline" -> when(platform.isOnline()).thenReturn(false);
            case "serverFlight" -> when(platform.isFlying()).thenReturn(true);
            case "spectator" -> when(platform.getGameMode()).thenReturn(GameMode.SPECTATOR);
            case "noSetback" -> GrimPlayerFixture.set(check, "noSetbackPermission", true);
            case "modify" -> doReturn(false).when(check).shouldModifyPackets();
            case "disabled" -> GrimPlayerFixture.set(check, "enabled", false);
            default -> throw new AssertionError(change);
        }
        pendingTeleport.run();
        verify(platform, never()).teleportAsync(any());
        verify(platform, never()).resetFallDistance();
    }

    @ParameterizedTest
    @ValueSource(strings = {"flight", "gliding", "climbing", "bed", "gravity", "zeroGravity",
            "water", "lava", "levitation", "teleport", "cobweb", "respawn", "death"})
    void cancelsQueuedTicketWhenNettyEntersExemption(String change) {
        block(8, 0, 8, "stone");
        doReturn(true).when(check).flag(any(Verbose.Writer.class));
        doReturn(true).when(check).shouldModifyPackets();
        advanceAndStall();
        assertNotNull(pendingTeleport);
        switch (change) {
            case "flight" -> player.isFlying = true;
            case "gliding" -> player.isGliding = true;
            case "climbing" -> {
                block(8, 5, 8, "ladder");
                player.isClimbing = true;
            }
            case "bed" -> player.isInBed = true;
            case "gravity" -> player.hasGravity = false;
            case "zeroGravity" -> {
                player.gravity = 0;
                when(player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY)).thenReturn(0.0);
            }
            case "water" -> {
                block(8, 5, 8, "water");
                player.wasTouchingWater = true;
            }
            case "lava" -> {
                block(8, 5, 8, "lava");
                player.wasTouchingLava = true;
            }
            case "levitation" -> when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION)).thenReturn(OptionalInt.of(0));
            case "teleport" -> when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
            case "cobweb" -> block(8, 5, 8, "cobweb");
            case "respawn" -> check.onRespawnNetty();
            case "death" -> check.onDeath();
            default -> throw new AssertionError(change);
        }
        if (!change.equals("respawn") && !change.equals("death")) {
            nowMs += 100;
            check.onPacketReceive(packet(PacketType.Play.Client.PONG));
        }
        pendingTeleport.run();
        verify(platform, never()).teleportAsync(any());
    }

    @Test
    void noSetbackPermissionPreventsSchedulingDescent() throws ReflectiveOperationException {
        block(8, 0, 8, "stone");
        doReturn(true).when(check).flag(any(Verbose.Writer.class));
        doReturn(true).when(check).shouldModifyPackets();
        GrimPlayerFixture.set(check, "noSetbackPermission", true);
        advanceAndStall();
        assertNull(pendingTeleport);
        verify(platform, never()).resetFallDistance();
    }

    @Test
    void doesNotCorrectWhileTeleportIsPending() {
        when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
        block(8, 0, 8, "stone");
        advanceAndStall();
        verify(check, never()).flag(any(Verbose.Writer.class));
        assertNull(pendingTeleport);
    }

    @Test
    void elytraStallResetsFallOnlyForShortAirStepAndAccruesForDeepDrop() {
        player.isGliding = true;
        player.y = 100;
        Runnable reset = mock(Runnable.class);
        check.correctElytraStall(400, () -> true, reset);
        assertNotNull(pendingTeleport);
        verify(reset, never()).run();
        pendingTeleport.run();
        ArgumentCaptor<Location> shortDest = ArgumentCaptor.forClass(Location.class);
        var order = inOrder(platform, reset);
        order.verify(platform).teleportAsync(shortDest.capture());
        order.verify(platform).resetFallDistance();
        order.verify(reset).run();
        assertTrue(shortDest.getValue().getY() < 100);
        assertTrue(shortDest.getValue().getY() >= 97.0);

        pendingTeleport = null;
        Runnable deepReset = mock(Runnable.class);
        check.correctElytraStall(1000, () -> true, deepReset);
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        verify(deepReset, never()).run();
        ArgumentCaptor<Float> fallCap = ArgumentCaptor.forClass(Float.class);
        verify(platform).setFallDistance(fallCap.capture());
        assertTrue(fallCap.getValue() > 10.0f);
    }

    @Test
    void elytraStallStopsAtFloorPreservesFallDistanceAndRevalidates() {
        block(8, 0, 8, "stone");
        Runnable reset = mock(Runnable.class);
        check.correctElytraStall(1000, () -> true, reset);
        assertNotNull(pendingTeleport);
        when(platform.isDead()).thenReturn(true);
        pendingTeleport.run();
        verify(platform, never()).teleportAsync(any());
        when(platform.isDead()).thenReturn(false);
        pendingTeleport.run();
        ArgumentCaptor<Location> destination = ArgumentCaptor.forClass(Location.class);
        verify(platform).teleportAsync(destination.capture());
        assertEquals(1, destination.getValue().getY());
        verify(platform, never()).resetFallDistance();
        verify(reset, never()).run();
        verify(platform).setFallDistance(4.0f);
    }

    @Test
    void groundSupportUsesCollisionShapeRatherThanGroundClaim() {
        player.onGround = player.lastOnGround = true;
        assertFalse(check.hasGroundSupport());
        block(8, 0, 8, "stone");
        assertFalse(check.hasGroundSupport());
        player.y = 1;
        assertTrue(check.hasGroundSupport());
    }

    @Test
    void elytraCorrectionRechecksPermissionAndServerFlightBeforeTeleporting() {
        Runnable reset = mock(Runnable.class);
        AtomicBoolean allowed = new AtomicBoolean(true);
        check.correctElytraStall(400, allowed::get, reset);
        assertNotNull(pendingTeleport);
        allowed.set(false);
        pendingTeleport.run();
        verify(platform, never()).teleportAsync(any());

        allowed.set(true);
        when(platform.isFlying()).thenReturn(true);
        pendingTeleport.run();
        verify(platform, never()).teleportAsync(any());
        verify(reset, never()).run();
    }
}
