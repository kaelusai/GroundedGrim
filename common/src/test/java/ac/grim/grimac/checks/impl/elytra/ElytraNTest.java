package ac.grim.grimac.checks.impl.elytra;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.events.packets.PacketEntityAction;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.platform.api.player.BlockTranslator;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.world.PlatformChunk;
import ac.grim.grimac.platform.api.world.PlatformWorld;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.TeleportData;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ElytraNTest {
    private static final ClientVersion VERSION = ClientVersion.V_1_21_4;
    private final Map<Vector3i, WrappedBlockState> blocks = new HashMap<>();
    private final BaseChunk[] sections = new BaseChunk[24];
    private GrimPlayer player;
    private ElytraN check;
    private PlatformPlayer platform;
    private PlatformWorld serverWorld;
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
        player.y = 40;
        doAnswer(c -> {
            ((Runnable) c.getArgument(0)).run();
            return null;
        }).when(player).runSafely(any());

        when(player.compensatedWorld.getChunk(0, 0)).thenReturn(new Column(0, 0, sections, new long[sections.length], 0));
        WrappedBlockState air = WrappedBlockState.getDefaultState(VERSION, StateTypes.AIR);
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

        check = mock(ElytraN.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(check, "player", player);
        GrimPlayerFixture.set(check, "verbose", new VerboseBuf());
        GrimPlayerFixture.set(check, "configEnabled", true);
        GrimPlayerFixture.set(check, "isEnabled", true);
        GrimPlayerFixture.set(check, "checkData", ElytraN.class.getAnnotation(ac.grim.grimac.checks.CheckData.class));
        GrimPlayerFixture.set(check, "clock", (LongSupplier) () -> nowMs);
        GrimPlayerFixture.set(check, "lastMovementTime", nowMs - 2000L);
        GrimPlayerFixture.set(check, "anchor", new Vector3d(player.x, player.y, player.z));
        GrimPlayerFixture.set(check, "activationAnchor", new Vector3d(player.x, player.y, player.z));
        doReturn(true).when(check).flag(any(Verbose.Writer.class));
        doReturn(true).when(check).shouldModifyPackets();
        doReturn(true).when(check).shouldSetback();
    }

    @AfterEach
    void restoreLoader() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", previousLoader);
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

    private PacketReceiveEvent event(PacketType.Play.Client type) {
        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        when(event.getConnectionState()).thenReturn(ConnectionState.PLAY);
        when(event.getPacketType()).thenReturn(type);
        User user = mock(User.class);
        when(user.getClientVersion()).thenReturn(VERSION);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_4);
        return event;
    }

    private PacketReceiveEvent event(PacketType.Play.Client type, PacketWrapper<?> wrapper) {
        PacketReceiveEvent event = event(type);
        doReturn(wrapper).when(event).getLastUsedWrapper();
        return event;
    }

    private PacketReceiveEvent move(double x, double y, double z) {
        return move(x, y, z, false);
    }

    private PacketReceiveEvent move(double x, double y, double z, boolean onGround) {
        return event(PacketType.Play.Client.PLAYER_POSITION,
                new WrapperPlayClientPlayerFlying(true, false, onGround, new Location(x, y, z, 0, 0)));
    }

    private boolean activate(PacketReceiveEvent event) {
        nowMs += 100;
        return check.onStartGliding(event);
    }

    private void stall() {
        for (int i = 0; i < 3; i++) activate(event(PacketType.Play.Client.ENTITY_ACTION));
    }

    @Test
    void stopsRepeatedGlidingAndAttacksEvenWhenGlidingFlagIsSet() {
        player.isGliding = true;
        for (int i = 0; i < 3; i++) {
            check.onPacketReceive(event(PacketType.Play.Client.PLAYER_DIGGING));
            check.onPacketReceive(event(PacketType.Play.Client.USE_ITEM));
            PacketReceiveEvent activation = event(PacketType.Play.Client.ENTITY_ACTION);
            assertEquals(i == 2, activate(activation));
            if (i == 2) verify(activation).setCancelled(true);
            check.onPacketReceive(event(PacketType.Play.Client.PLAYER_DIGGING));
        }
        assertNotNull(pendingTeleport);
        PacketReceiveEvent attack = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attack);
        verify(attack).setCancelled(true);
        verify(player, never()).onPacketCancel();
    }

    @Test
    void singleActivationGlidingStallCaughtEvenWhenAirStuckIsAbsent() {
        player.isGliding = true;
        assertFalse(check.onStartGliding(event(PacketType.Play.Client.ENTITY_ACTION)));
        for (int i = 0; i < 8; i++) {
            nowMs += 350;
            check.onPacketReceive(event(PacketType.Play.Client.PONG));
        }
        verify(check, times(1)).flag(any(Verbose.Writer.class));
        verify(player).resyncGlidingState();
        assertNotNull(pendingTeleport);
        PacketReceiveEvent attack = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attack);
        verify(attack).setCancelled(true);
    }

    @Test
    void smallMovementBelowQuarterBlockDoesNotResetReactivationCounter() {
        for (int i = 0; i < 3; i++) {
            check.onPacketReceive(move(player.x + i * 0.05, player.y, player.z));
            nowMs += 1100;
            activate(event(PacketType.Play.Client.ENTITY_ACTION));
        }
        assertNotNull(pendingTeleport);
    }

    @Test
    void normalFlightAndMaceFallsRemainAllowed() {
        for (int i = 0; i < 20; i++) {
            check.onPacketReceive(move(player.x + i, player.y - i, player.z));
            assertFalse(activate(event(PacketType.Play.Client.ENTITY_ACTION)));
        }
        PacketReceiveEvent attack = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attack);
        verify(attack, never()).setCancelled(true);
        verify(check, never()).flag(any(Verbose.Writer.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"flight", "vehicle", "water", "lava", "climbing", "gravity",
            "levitation", "ground", "teleport", "web", "powderSnow"})
    void respectsLegitimateStasisAndPendingTeleports(String exemption) {
        switch (exemption) {
            case "flight" -> player.isFlying = true;
            case "vehicle" -> when(player.inVehicle()).thenReturn(true);
            case "water" -> {
                block(8, 40, 8, "water");
                player.wasTouchingWater = true;
            }
            case "lava" -> {
                block(8, 40, 8, "lava");
                player.wasTouchingLava = true;
            }
            case "climbing" -> {
                block(8, 40, 8, "ladder");
                player.isClimbing = true;
            }
            case "gravity" -> player.hasGravity = false;
            case "web" -> block(8, 40, 8, "cobweb");
            case "powderSnow" -> block(8, 40, 8, "powder_snow");
            case "levitation" -> when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION)).thenReturn(OptionalInt.of(0));
            case "ground" -> {
                player.onGround = true;
                block(8, 39, 8, "stone");
            }
            case "teleport" -> when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
            default -> throw new AssertionError(exemption);
        }
        stall();
        verify(check, never()).flag(any(Verbose.Writer.class));
        assertNull(pendingTeleport);
    }

    @Test
    void releasesHitsAfterSafeWaterLandingTeleportAndMc263Confirm() {
        block(8, 35, 8, "water");
        stall();
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        verify(platform).resetFallDistance();

        PacketReceiveEvent beforeConfirm = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(beforeConfirm);
        verify(beforeConfirm).setCancelled(true);

        player.packetStateData.lastPacketWasTeleport = true;
        check.onPacketReceive(event(PacketType.Play.Client.TELEPORT_CONFIRM));
        player.packetStateData.lastPacketWasTeleport = false;

        PacketReceiveEvent attack = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attack);
        verify(attack, never()).setCancelled(true);
    }

    @Test
    void cancelledTeleportAndHighPriorFallDoNotGiveFreeNoFallOrReleaseHitLock() {
        when(platform.teleportAsync(any())).thenReturn(CompletableFuture.completedFuture(false));
        stall();
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        verify(platform, never()).resetFallDistance();

        player.packetStateData.lastPacketWasTeleport = true;
        check.onPacketReceive(move(player.x, player.y, player.z));
        player.packetStateData.lastPacketWasTeleport = false;
        PacketReceiveEvent attack1 = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attack1);
        verify(attack1).setCancelled(true);

        when(platform.teleportAsync(any())).thenReturn(CompletableFuture.completedFuture(true));
        when(platform.getFallDistance()).thenReturn(12.0f);
        nowMs += 1500;
        pendingTeleport = null;
        check.onPacketReceive(event(PacketType.Play.Client.PONG));
        assertNotNull(pendingTeleport);
        pendingTeleport.run();
        verify(platform, never()).resetFallDistance();
        ArgumentCaptor<Float> fallCaptor = ArgumentCaptor.forClass(Float.class);
        verify(platform).setFallDistance(fallCaptor.capture());
        assertTrue(fallCaptor.getValue() > 12.0f);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void requiresRealGroundSupportAndZeroFallToReleaseHits(boolean supported) {
        stall();
        player.onGround = player.lastOnGround = true;
        if (supported) block(8, 39, 8, "stone");
        check.onPacketReceive(move(player.x, player.y, player.z, true));
        PacketReceiveEvent attack = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attack);
        verify(attack, times(supported ? 0 : 1)).setCancelled(true);
    }

    @Test
    void supportedGroundClaimDoesNotReleaseBankedFallDistance() {
        stall();
        player.onGround = player.lastOnGround = true;
        player.fallDistance = 100;
        block(8, 39, 8, "stone");
        check.onPacketReceive(move(player.x, player.y, player.z, true));
        PacketReceiveEvent attack = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attack);
        verify(attack).setCancelled(true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"INTERACT", "INTERACT_AT", "ATTACK"})
    void blocksLegacyAttacksButAllowsOtherInteractions(String action) {
        stall();
        var interaction = WrapperPlayClientInteractEntity.InteractAction.valueOf(action);
        PacketReceiveEvent event = event(PacketType.Play.Client.INTERACT_ENTITY,
                new WrapperPlayClientInteractEntity(5, interaction, Vector3d.zero(), InteractionHand.MAIN_HAND, false));
        check.onPacketReceive(event);
        verify(event, times(action.equals("ATTACK") ? 1 : 0)).setCancelled(true);
    }

    @Test
    void unackedSetbackAfterPostTeleportTxNotExemptAndRespawnCancelsTicket() {
        Vector3d sbPos = new Vector3d(8.5, 40.0, 8.5);
        SetBackData sb = new SetBackData(
                new TeleportData(sbPos, 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 5, 1),
                0, 0, null, false, false);
        when(player.getSetbackTeleportUtil().getRequiredSetBack()).thenReturn(sb);
        player.lastTransactionReceived.set(10);

        stall();
        assertNotNull(pendingTeleport);
        check.onRespawnRegionThread();
        pendingTeleport.run();
        verify(platform, never()).teleportAsync(any());
    }

    @Test
    void actionListenerAppliesStallGateBeforeChangingGlidingState() throws ReflectiveOperationException {
        stall();
        when(player.checkManager.get(ElytraN.class)).thenReturn(check);
        PacketReceiveEvent action = event(PacketType.Play.Client.ENTITY_ACTION,
                new WrapperPlayClientEntityAction(1, WrapperPlayClientEntityAction.Action.START_FLYING_WITH_ELYTRA, 0));
        PlayerDataManager original = GrimAPI.INSTANCE.getPlayerDataManager();
        PlayerDataManager players = mock(PlayerDataManager.class);
        when(players.getPlayer(action.getUser())).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);
        try {
            new PacketEntityAction().onPacketReceive(action);
            verify(action).setCancelled(true);
            assertFalse(player.isGliding);
            verify(player, never()).canGlide();
        } finally {
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", original);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"playerModify", "checkModify", "disabledGrim", "disabledCheck", "config", "exempt"})
    void permissionChangesAlsoDisableExistingHitLock(String gate) throws ReflectiveOperationException {
        stall();
        doCallRealMethod().when(check).shouldModifyPackets();
        assertTrue(check.shouldModifyPackets());
        switch (gate) {
            case "playerModify" -> player.noModifyPacketPermission = true;
            case "checkModify" -> GrimPlayerFixture.set(check, "noModifyPacketPermission", true);
            case "disabledGrim" -> player.disableGrim = true;
            case "disabledCheck" -> GrimPlayerFixture.set(check, "isEnabled", false);
            case "config" -> GrimPlayerFixture.set(check, "configEnabled", false);
            case "exempt" -> GrimPlayerFixture.set(check, "exemptPermission", true);
            default -> throw new AssertionError(gate);
        }
        assertFalse(check.shouldModifyPackets());
        PacketReceiveEvent attack = event(PacketType.Play.Client.ATTACK);
        check.onPacketReceive(attack);
        verify(attack, never()).setCancelled(true);
    }

    @Test
    void zeroGravityAttributeExemptsAndLowTpsGatesGlidingStall() {
        player.isGliding = true;
        when(loader.getPlatformServer().getTPS()).thenReturn(15.0);
        for (int i = 0; i < 4; i++) {
            nowMs += 300;
            check.onPacketReceive(event(PacketType.Play.Client.PONG));
        }
        verify(check, never()).flag(any(Verbose.Writer.class));

        when(loader.getPlatformServer().getTPS()).thenReturn(20.0);
        player.gravity = 0.0;
        when(player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY)).thenReturn(0.0);
        nowMs += 500;
        check.onPacketReceive(event(PacketType.Play.Client.PONG));
        verify(check, never()).flag(any(Verbose.Writer.class));
    }
}
