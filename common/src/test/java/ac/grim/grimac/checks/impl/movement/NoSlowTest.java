package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.api.storage.verbose.VerboseRenderContext;
import ac.grim.grimac.checks.impl.verbose.VerboseCodecs;
import ac.grim.grimac.events.packets.PacketPlayerSteer;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.predictions.input.InputTransformer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.data.KnownInput;
import ac.grim.grimac.utils.data.VehicleData;
import ac.grim.grimac.utils.latency.CompensatedInventory;
import ac.grim.grimac.utils.math.Vector3dm;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NoSlowTest {
    private static final double EPS = 1e-6;
    private GrimPlayer player;
    private NoSlow noSlow;
    private ConfigManager originalConfig;
    private PlayerDataManager originalPlayers;
    private int flagCount;
    private int setbackCount;

    @BeforeAll
    static void initPacketEvents() {
        GrimPlayerFixture.initializePacketEvents();
        VerboseCodecs.ensureRegistered();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        originalConfig = GrimAPI.INSTANCE.getConfigManager().getConfig();
        originalPlayers = GrimAPI.INSTANCE.getPlayerDataManager();

        player = GrimPlayerFixture.player();
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        when(player.compensatedWorld.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        GrimPlayerFixture.set(player, "vehicleData", new VehicleData());
        GrimPlayerFixture.set(player, "clientVelocity", new Vector3dm(0.1, 0, 0));

        CompensatedInventory inventory = mock(CompensatedInventory.class);
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();
        when(inventory.getItemInHand(any())).thenReturn(apple);
        GrimPlayerFixture.set(player, "inventory", inventory);

        ConfigManager config = mock(ConfigManager.class);
        when(config.getBooleanElse(anyString(), any(Boolean.class))).thenAnswer(c -> c.getArgument(1));
        when(config.getDoubleElse(anyString(), anyDouble())).thenAnswer(c -> c.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(c -> c.getArgument(1));
        when(config.getStringListElse(anyString(), any())).thenAnswer(c -> c.getArgument(1));
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", config);

        flagCount = 0;
        setbackCount = 0;
        noSlow = spy(new NoSlow(player));
        when(player.checkManager.getNoSlow()).thenReturn(noSlow);
        player.packetStateData.setSlowedByUsingItem(true);
        player.packetStateData.setItemInUseHand(InteractionHand.MAIN_HAND);
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", originalConfig);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", originalPlayers);
    }

    @Test
    void partial032xNoSlowCannotBypassNormalizedBuffer() {
        stubFlagBehavior(false);
        // 0.32x on ground: eff = 0.12 * 0.098 = 0.01176, gain = 0.0784 (ratio = 0.1372).
        for (int tick = 0; tick < 13; tick++) {
            tickMovement(0.01176, 0.0784);
        }
        assertTrue(flagCount >= 1, "expected 0.32x partial NoSlow to flag, buf=" + noSlow.getBuffer());
    }

    @Test
    void cleanAndUnslowedDecayWithoutRetroReturn() {
        stubFlagBehavior(false);
        tickMovement(0.0784, 0.0784);
        assertEquals(0.85, noSlow.getBuffer(), EPS);
        assertTrue(noSlow.wasDirtyLastTick());

        tickMovement(0.0, 0.0784);
        assertEquals(0.80, noSlow.getBuffer(), EPS);
        assertFalse(noSlow.wasDirtyLastTick());

        player.packetStateData.setSlowedByUsingItem(false);
        for (int i = 0; i < 3; i++) {
            tickMovement(0.0, 0.0);
        }
        assertEquals(0.50, noSlow.getBuffer(), EPS);

        player.packetStateData.setSlowedByUsingItem(true);
        tickMovement(0.0, 0.0784);
        assertEquals(0.45, noSlow.getBuffer(), EPS);
    }

    @Test
    void onReloadConfigThresholdIsNotOverwrittenBySubclassInit() throws ReflectiveOperationException {
        ConfigManager customConfig = mock(ConfigManager.class);
        when(customConfig.getBooleanElse(anyString(), any(Boolean.class))).thenAnswer(c -> c.getArgument(1));
        when(customConfig.getDoubleElse(anyString(), anyDouble())).thenAnswer(c -> c.getArgument(1));
        when(customConfig.getDoubleElse(eq("NoSlow.threshold"), anyDouble())).thenReturn(0.025);
        when(customConfig.getStringElse(anyString(), anyString())).thenAnswer(c -> c.getArgument(1));
        when(customConfig.getStringListElse(anyString(), any())).thenAnswer(c -> c.getArgument(1));
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", customConfig);

        NoSlow configured = new NoSlow(player);
        configured.handlePredictionAnalysis(0.02, 0.0784);
        configured.onPredictionComplete(new PredictionComplete(0, normalUpdate(), true));
        assertEquals(0.0, configured.getBuffer(), EPS);
        assertFalse(configured.wasDirtyLastTick());
    }

    @Test
    void flagCooldownPreventsEveryTickSpam() {
        stubFlagBehavior(false);
        // Tick 1: 0.85, Tick 2: 1.70 (flag #1, cooldown=3), Ticks 3-4: suppressed, Tick 5: flag #2
        for (int tick = 0; tick < 4; tick++) {
            tickMovement(0.0784, 0.0784);
        }
        assertEquals(1, flagCount);
        tickMovement(0.0784, 0.0784);
        assertEquals(2, flagCount);
    }

    @Test
    void setbackClampsBufferToPointEightAndNeverLoopsOnCleanTicks() {
        stubFlagBehavior(true);
        tickMovement(0.0784, 0.0784);
        tickMovement(0.0784, 0.0784);
        assertEquals(1, flagCount);
        assertEquals(0.8, noSlow.getBuffer(), EPS);

        for (int i = 0; i < 10; i++) {
            tickMovement(0.0, 0.0784);
        }
        assertEquals(1, flagCount);
        assertEquals(0, setbackCount);
        assertEquals(0.3, noSlow.getBuffer(), EPS);
    }

    @Test
    void shouldBlockMovementFreezesBufferAndFlags() {
        stubFlagBehavior(false);
        tickMovement(0.0784, 0.0784);
        assertEquals(0.85, noSlow.getBuffer(), EPS);

        when(player.getSetbackTeleportUtil().shouldBlockMovement()).thenReturn(true);
        for (int i = 0; i < 5; i++) {
            tickMovement(0.0784, 0.0784);
        }
        assertEquals(0.85, noSlow.getBuffer(), EPS);
        assertEquals(0, flagCount);
        assertFalse(noSlow.wasDirtyLastTick());
    }

    @Test
    void skipsVehicleGlidingTeleportUnloadedAndResetsPerTickStateOnEarlyReturn() {
        stubFlagBehavior(false);
        tickMovement(0.0784, 0.0784);
        assertEquals(0.85, noSlow.getBuffer(), EPS);

        noSlow.didSlotChangeLastTick = true;
        noSlow.handlePredictionAnalysis(0.0784, 0.0784);
        noSlow.onPredictionComplete(new PredictionComplete(0, normalUpdate(), false));
        assertFalse(noSlow.didSlotChangeLastTick);
        assertEquals(0.85, noSlow.getBuffer(), EPS);

        when(player.inVehicle()).thenReturn(true);
        tickMovement(0.0784, 0.0784);
        assertEquals(0.85, noSlow.getBuffer(), EPS);
        when(player.inVehicle()).thenReturn(false);

        player.isGliding = true;
        tickMovement(0.0784, 0.0784);
        assertEquals(0.85, noSlow.getBuffer(), EPS);
        player.isGliding = false;
        player.wasGliding = true;
        tickMovement(0.0784, 0.0784);
        assertEquals(0.85, noSlow.getBuffer(), EPS);
        player.wasGliding = false;

        when(player.compensatedWorld.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);
        tickMovement(0.0784, 0.0784);
        assertEquals(0.85, noSlow.getBuffer(), EPS);
        when(player.compensatedWorld.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);

        PositionUpdate teleport = mock(PositionUpdate.class);
        when(teleport.isTeleport()).thenReturn(true);
        noSlow.handlePredictionAnalysis(0.0784, 0.0784);
        noSlow.onPredictionComplete(new PredictionComplete(0, teleport, true));
        assertEquals(0.8, noSlow.getBuffer(), EPS);

        noSlow.handlePredictionAnalysis(0.0, 0.0784);
        noSlow.onPredictionComplete(new PredictionComplete(0, null, true));
        assertEquals(0.75, noSlow.getBuffer(), EPS);
    }

    @Test
    void setbackTeleportUtilSkipsSavingLastKnownGoodPositionOnDirtyNoSlowTick() throws ReflectiveOperationException {
        SetbackTeleportUtil util = new SetbackTeleportUtil(player);
        Vector3d goodPos = new Vector3d(1.0, 64.0, 1.0);
        util.lastKnownGoodPosition = new SetbackTeleportUtil.SetbackPosWithVector(goodPos, new Vector3dm(0.01, 0, 0));
        player.x = 5.0;
        player.y = 64.0;
        player.z = 5.0;
        player.isFlying = true; // bypass gravity stepping in else-if so position stays exact

        doReturn(true).when(noSlow).wasDirtyLastTick();
        PositionUpdate update = normalUpdate();
        util.onPredictionComplete(new PredictionComplete(0.0, update, true));

        assertEquals(goodPos, util.lastKnownGoodPosition.getPos());

        PositionUpdate tp = mock(PositionUpdate.class);
        when(tp.isTeleport()).thenReturn(true);
        util.onPredictionComplete(new PredictionComplete(0.0, tp, true));
        verify(noSlow, times(1)).clampBufferOnReset();
    }

    @Test
    void verboseTemplateRendersStructuredFields() throws ReflectiveOperationException {
        Field vField = NoSlow.class.getDeclaredField("V");
        vField.setAccessible(true);
        Verbose template = (Verbose) vField.get(null);
        byte[] encoded = template.write(new VerboseBuf())
                .f64(0.0784)
                .f64(0.0784)
                .f64(0.987)
                .f64(1.70)
                .sint(VerboseCodecs.item(ItemTypes.APPLE, ClientVersion.V_1_21_4))
                .uint(VerboseCodecs.enumId(InteractionHand.MAIN_HAND))
                .end()
                .toByteArray();
        String rendered = template.render(encoded, new VerboseRenderContext(ClientVersion.V_1_21_4.getProtocolVersion(), "test"));
        assertTrue(encoded.length > 0);
        assertTrue(rendered.contains("eff="), rendered);
        assertTrue(rendered.contains("gain="), rendered);
        assertTrue(rendered.contains("r="), rendered);
        assertTrue(rendered.contains("buf="), rendered);
        assertTrue(rendered.contains("item="), rendered);
        assertTrue(rendered.contains("hand="), rendered);
    }

    @Test
    void vehicleSteerUsesRawInputAndComputesUnscaledVehicleInputFor1212And1215() throws ReflectiveOperationException {
        User user = mock(User.class);
        PlayerDataManager players = mock(PlayerDataManager.class);
        when(players.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);

        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_5);
        when(player.supportsEndTickPreVia()).thenReturn(true);
        player.packetStateData.setSlowedByUsingItem(true);
        player.isSlowMovement = true;
        player.sneakingSpeedMultiplier = 0.3F;

        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        when(event.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_INPUT);
        when(event.getUser()).thenReturn(user);
        doReturn(new WrapperPlayClientPlayerInput(true, false, true, false, false, false, false))
                .when(event).getLastUsedWrapper();
        new PacketPlayerSteer().onPacketReceive(event);

        // Raw unscaled values preserved for MultiActionsG/InventoryD
        assertEquals(1.0F, player.vehicleData.nextVehicleForward, 1e-5);
        assertEquals(1.0F, player.vehicleData.nextVehicleHorizontal, 1e-5);

        InputTransformer.MODERN_INPUT_TRANSFORMER.updateVehicleInput(player);
        float expectedDiag = (float) (1.0 / Math.sqrt(2.0));
        assertEquals(expectedDiag, player.vehicleData.vehicleForward, 1e-4);
        assertEquals(expectedDiag, player.vehicleData.vehicleHorizontal, 1e-4);

        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        player.packetStateData.knownInput = new KnownInput(true, false, false, true, false, false, false);
        InputTransformer.MODERN_INPUT_TRANSFORMER.updateVehicleInput(player);
        assertEquals(0.98F, player.vehicleData.vehicleForward, 1e-5);
        assertEquals(-0.98F, player.vehicleData.vehicleHorizontal, 1e-5);

        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21);
        when(player.supportsEndTickPreVia()).thenReturn(false);
        player.vehicleData.nextVehicleForward = 0.5F;
        player.vehicleData.nextVehicleHorizontal = -0.25F;
        InputTransformer.MODERN_INPUT_TRANSFORMER.updateVehicleInput(player);
        assertEquals(0.5F, player.vehicleData.vehicleForward, 1e-5);
        assertEquals(-0.25F, player.vehicleData.vehicleHorizontal, 1e-5);
    }

    private void stubFlagBehavior(boolean aboveSetbackVl) {
        // Intercept Check.flagWithSetback(Verbose.Writer) without requiring full DataStore/PunishmentManager.
        doReturn(aboveSetbackVl).when(noSlow).shouldSetback();
        doReturn(false).when(noSlow).setbackIfAboveSetbackVL();
        if (aboveSetbackVl) {
            org.mockito.Mockito.doAnswer(c -> {
                setbackCount++;
                return true;
            }).when(noSlow).setbackIfAboveSetbackVL();
        }
        org.mockito.Mockito.doAnswer(c -> {
            flagCount++;
            return true;
        }).when(noSlow).flagWithSetback(any(Verbose.Writer.class));
    }

    private void tickMovement(double eff, double gain) {
        noSlow.handlePredictionAnalysis(eff, gain);
        noSlow.onPredictionComplete(new PredictionComplete(0, normalUpdate(), true));
    }

    private static PositionUpdate normalUpdate() {
        PositionUpdate update = mock(PositionUpdate.class);
        when(update.isTeleport()).thenReturn(false);
        when(update.getSetback()).thenReturn(null);
        return update;
    }
}
