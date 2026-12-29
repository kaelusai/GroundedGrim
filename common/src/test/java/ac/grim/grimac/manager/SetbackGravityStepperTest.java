package ac.grim.grimac.manager;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.PointThreeEstimator;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.TeleportData;
import ac.grim.grimac.utils.math.Vector3dm;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SetbackGravityStepperTest {
    private final Map<Vector3i, WrappedBlockState> blocks = new HashMap<>();
    private final BaseChunk[] sections = new BaseChunk[24];
    private GrimPlayer player;
    private SetbackGravityStepper stepper;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        blocks.clear();
        player = GrimPlayerFixture.player();
        player.x = 8.5;
        player.y = 87.7;
        player.z = 8.5;
        player.gravity = 0.08;
        player.hasGravity = true;
        player.actualMovement = new Vector3dm();
        player.clientVelocity = new Vector3dm();
        GrimPlayerFixture.set(player, "pointThreeEstimator", mock(PointThreeEstimator.class));
        player.getSetbackTeleportUtil().hasAcceptedSpawnTeleport = true;
        when(player.getSetbackTeleportUtil().insideUnloadedChunk()).thenReturn(false);
        when(player.getTransactionPing()).thenReturn(50);
        when(player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY)).thenReturn(0.08);
        when(player.compensatedWorld.getMinHeight()).thenReturn(-64);
        when(player.compensatedWorld.getChunk(anyInt(), anyInt()))
                .thenReturn(new Column(0, 0, sections, new long[sections.length], 0));
        WrappedBlockState air = WrappedBlockState.getDefaultState(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion, StateTypes.AIR);
        when(player.compensatedWorld.getBlock(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                blocks.getOrDefault(new Vector3i(call.getArgument(0), call.getArgument(1), call.getArgument(2)), air));
        stepper = new SetbackGravityStepper();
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

    @Test
    void advanceIgnoredSetbackAppliesGravityAndNonNullVelocityInMidAir() {
        Vector3d start = new Vector3d(8.5, 87.7, 8.5);
        SetBackData ignored = new SetBackData(
                new TeleportData(start, 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 10, -1),
                0, 0, null, false, true, 10_000L);

        SetBackData next = stepper.advanceIgnoredSetback(player, ignored, 10_250L);
        assertFalse(next.isPlugin());
        assertNotNull(next.getVelocity());
        assertTrue(next.getVelocity().getY() < -0.25);
        assertTrue(next.getTeleportData().getLocation().getY() < 87.0);

        SetBackData second = stepper.advanceIgnoredSetback(player, next, 10_500L);
        assertTrue(second.getTeleportData().getLocation().getY() < next.getTeleportData().getLocation().getY() - 1.0);
    }

    @Test
    void airSetbackChainLeavesFirstSetbackIntactThenForcesDescentAndStopsAtFloor() {
        setBlock(8, 86, 8, "stone");
        Vector3d pos = new Vector3d(8.5, 87.7, 8.5);
        Vector3dm zeroVel = new Vector3dm();

        SetbackGravityStepper.StepResult first = stepper.enforceAirSetbackChain(player, pos, zeroVel, 10_000L, false);
        assertEquals(87.7, first.pos().getY(), 1e-6);

        SetbackGravityStepper.StepResult second = stepper.enforceAirSetbackChain(player, pos, zeroVel, 10_250L, false);
        assertEquals(87.0, second.pos().getY(), 1e-6);
        assertTrue(second.hitGround());
        assertEquals(-0.08 * 0.98, second.vel().getY(), 1e-6);
    }

    @Test
    void respectsGeometryAtPosAndExcludesElytraRiptideExternalVelocityAndMidDropHardEntity() {
        Vector3d pos = new Vector3d(8.5, 87.7, 8.5);
        assertTrue(SetbackGravityStepper.canApplyGravity(player, pos));

        // Poisoned player.wasTouchingWater from a spoofed blocked tick must NOT disable gravity in clean air.
        player.wasTouchingWater = true;
        assertTrue(SetbackGravityStepper.canApplyGravity(player, pos));
        player.wasTouchingWater = false;

        setBlock(8, 87, 8, "water");
        assertFalse(SetbackGravityStepper.canApplyGravity(player, pos));
        blocks.clear();

        player.isGliding = true;
        assertFalse(SetbackGravityStepper.canApplyGravity(player, pos));
        player.isGliding = false;
        player.riptideSpinAttackTicks = 5;
        assertFalse(SetbackGravityStepper.canApplyGravity(player, pos));
        player.riptideSpinAttackTicks = 0;

        setBlock(8, 87, 8, "ladder");
        assertFalse(SetbackGravityStepper.canApplyGravity(player, pos));
        blocks.clear();

        when(player.compensatedWorld.isNearHardEntity(any())).thenReturn(true);
        assertFalse(SetbackGravityStepper.canApplyGravity(player, pos));
        when(player.compensatedWorld.isNearHardEntity(any())).thenReturn(false);

        when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION)).thenReturn(OptionalInt.of(0));
        assertFalse(SetbackGravityStepper.canApplyGravity(player, pos));
        when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION)).thenReturn(OptionalInt.empty());

        // Slow Falling reduces gravity only when falling (velY <= 0), not during upward jumps.
        when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.SLOW_FALLING)).thenReturn(OptionalInt.of(0));
        SetbackGravityStepper.StepResult slowDown = SetbackGravityStepper.stepGravity(player, pos, new Vector3dm(), 1);
        assertEquals(87.7 - 0.01 * 0.98, slowDown.pos().getY(), 1e-6);
        SetbackGravityStepper.StepResult slowUp = SetbackGravityStepper.stepGravity(player, pos, new Vector3dm(0, 0.42, 0), 1);
        assertEquals((0.42 - 0.08) * 0.98, slowUp.vel().getY(), 1e-6);
        when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.SLOW_FALLING)).thenReturn(OptionalInt.empty());

        setBlock(8, 90, 8, "stone");
        SetbackGravityStepper.StepResult bonk = SetbackGravityStepper.stepGravity(player, new Vector3d(8.5, 88.1, 8.5), new Vector3dm(0, 0.42, 0), 1);
        assertFalse(bonk.hitGround());
        assertEquals(-0.08 * 0.98, bonk.vel().getY(), 1e-6);
        blocks.clear();

        Vector3dm kbVel = new Vector3dm(0.2, 0.4, 0.0);
        stepper.enforceAirSetbackChain(player, pos, new Vector3dm(), 10_000L, false);
        SetbackGravityStepper.StepResult kbRes = stepper.enforceAirSetbackChain(player, pos, kbVel, 10_200L, true);
        assertEquals(0.4, kbRes.vel().getY(), 1e-6);
        assertEquals(87.7, kbRes.pos().getY(), 1e-6);

        setBlock(8, 86, 8, "stone");
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_8);
        Vector3d legacyFloor = new Vector3d(8.5, 87.0 + 1e-7, 8.5);
        assertTrue(SetbackGravityStepper.hasGroundSupport(player, legacyFloor));
        var lkg = new SetbackTeleportUtil.SetbackPosWithVector(legacyFloor, new Vector3dm(0, -0.0784, 0));
        assertSame(lkg, stepper.stepSingleTick(player, lkg));
    }

    @Test
    void teleportDataModifyVectorZeroesAbsoluteAxesWhenVelocityIsNullOn1212Plus() {
        when(player.supportsEndTick()).thenReturn(true);
        player.lastWasClimbing = 0.2;
        player.canSwimHop = true;
        Vector3dm vel = new Vector3dm(0.4, 0.5, -0.3);

        TeleportData absTp = new TeleportData(
                new Vector3d(8.5, 87.7, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 1, -1);
        absTp.modifyVector(player, vel);
        assertEquals(0.0, vel.getX(), 1e-6);
        assertEquals(0.0, vel.getY(), 1e-6);
        assertEquals(0.0, vel.getZ(), 1e-6);
        assertEquals(0.0, player.lastWasClimbing, 1e-6);
        assertFalse(player.canSwimHop);

        Vector3dm relVel = new Vector3dm(0.4, 0.5, -0.3);
        TeleportData relY = new TeleportData(
                new Vector3d(8.5, 87.7, 8.5), 0, 0, null, RelativeFlag.DELTA_Y, 1, -1);
        relY.modifyVector(player, relVel);
        assertEquals(0.0, relVel.getX(), 1e-6);
        assertEquals(0.5, relVel.getY(), 1e-6);
        assertEquals(0.0, relVel.getZ(), 1e-6);
    }

    @Test
    void pongWithholdingAndCumulativeDebtDefeatInterleavedSlowMoAndBurstReset() {
        setBlock(8, 69, 8, "stone");
        when(player.getTransactionPing()).thenReturn(30);

        Vector3d firstPos = new Vector3d(8.5, 71.1768, 8.5);
        SetbackGravityStepper.StepResult first = stepper.enforceAirSetbackChain(
                player, firstPos, new Vector3dm(0.2, -0.1524, 0), 10_000L, false, false);
        assertEquals(71.1768, first.pos().getY(), 1e-6);

        player.onGround = false;
        player.y = 71.0244;
        stepper.onValidMove(player, 10_235L);

        when(player.getTransactionPing()).thenReturn(200);
        SetbackGravityStepper.StepResult second = stepper.enforceAirSetbackChain(
                player, new Vector3d(8.5, 71.0244, 8.5), new Vector3dm(0.2, -0.2277, 0), 10_240L, false, false);
        assertEquals(3, second.stepsApplied());
        assertEquals(70.1213, second.pos().getY(), 1e-3);
        assertEquals(0.2 * Math.pow(0.91, 3), second.vel().getX(), 1e-6);

        stepper.reset();
        when(player.getTransactionPing()).thenReturn(30);
        stepper.enforceAirSetbackChain(player, new Vector3d(8.5, 87.7, 8.5), new Vector3dm(0, -0.15, 0), 20_000L, false, false);
        for (int i = 1; i <= 4; i++) {
            player.y = 87.7 - 0.2 * i;
            stepper.onValidMove(player, 20_400L);
        }
        SetbackGravityStepper.StepResult afterBurst = stepper.enforceAirSetbackChain(
                player, new Vector3d(8.5, 86.9, 8.5), new Vector3dm(0, -0.2, 0), 20_430L, false, false);
        assertTrue(afterBurst.stepsApplied() >= 3);
        assertTrue(afterBurst.pos().getY() < 86.0);
    }

    @Test
    void stopsBeforeEnteringLavaAndIgnoresSpoofedClientChunk() {
        setBlock(8, 86, 8, "lava");
        Vector3d aboveLava = new Vector3d(8.5, 87.05, 8.5);
        SetbackGravityStepper.StepResult single = SetbackGravityStepper.stepGravity(
                player, aboveLava, new Vector3dm(0.2, -0.2, 0), 1);
        assertEquals(0, single.stepsApplied());
        assertEquals(87.05, single.pos().getY(), 1e-6);
        blocks.clear();

        // Client spoofing player.x into an unloaded chunk must not disable gravity at loaded setback pos.
        player.x = 5000.0;
        when(player.getSetbackTeleportUtil().insideUnloadedChunk()).thenReturn(true);
        when(player.getSetbackTeleportUtil().isInsideUnloadedChunkAt(8.5, 8.5)).thenReturn(false);
        assertTrue(SetbackGravityStepper.canApplyGravity(player, new Vector3d(8.5, 87.7, 8.5)));
    }

    @Test
    void sustainedValidAirFallResetsChainAndHighPingPlayerIsNotOverStepped() {
        when(player.getTransactionPing()).thenReturn(200);

        stepper.enforceAirSetbackChain(player, new Vector3d(8.5, 87.7, 8.5), new Vector3dm(0, -0.15, 0), 10_000L, false, false);

        player.onGround = false;
        player.y = 87.55;
        stepper.onValidMove(player, 10_245L);

        // High-ping legit player: 250ms elapsed - 200ms initial RTT budget = 1 expected tick, 1 valid tick observed.
        SetbackGravityStepper.StepResult highPing = stepper.enforceAirSetbackChain(
                player, new Vector3d(8.5, 87.55, 8.5), new Vector3dm(0, -0.22, 0), 10_250L, false, false);
        assertEquals(87.55, highPing.pos().getY(), 1e-6);

        for (int i = 1; i <= 4; i++) {
            player.y = 87.55 - 0.2 * i;
            stepper.onValidMove(player, 10_250L + 50L * i);
        }

        SetbackGravityStepper.StepResult afterReset = stepper.enforceAirSetbackChain(
                player, new Vector3d(8.5, 86.75, 8.5), new Vector3dm(), 10_600L, false, false);
        assertEquals(86.75, afterReset.pos().getY(), 1e-6);
    }
}
