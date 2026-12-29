package ac.grim.grimac.checks.impl.combat;

import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.checks.Check;
import ac.grim.grimac.checks.GrimProcessor;
import ac.grim.grimac.checks.impl.prediction.OffsetHandler;
import ac.grim.grimac.checks.impl.verbose.VerboseCodecs;
import ac.grim.grimac.manager.LastInstanceManager;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.LandingUncertainty;
import ac.grim.grimac.predictionengine.PointThreeEstimator;
import ac.grim.grimac.predictionengine.UncertaintyHandler;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import ac.grim.grimac.utils.latency.CompensatedWorld;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.Collisions;
import ac.grim.grimac.utils.nmsutil.StuckSpeed;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.enums.Type;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GroundCriticalsFixTest {

    @BeforeAll
    static void init() throws ClassNotFoundException {
        GrimPlayerFixture.initializePacketEvents();
        Class.forName(VerboseCodecs.class.getName());
    }

    private static GrimPlayer basePlayer() throws ReflectiveOperationException {
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));
        PointThreeEstimator pointThree = mock(PointThreeEstimator.class);
        when(pointThree.isNearClimbable()).thenReturn(false);
        when(pointThree.closeEnoughToGroundToStepWithPointThree(any(), anyDouble())).thenReturn(false);
        GrimPlayerFixture.set(player, "pointThreeEstimator", pointThree);
        GrimPlayerFixture.set(player.compensatedEntities, "entityMap", new Int2ObjectOpenHashMap<PacketEntity>());
        when(player.compensatedEntities.getSlowFallingAmplifier()).thenReturn(OptionalInt.empty());
        when(player.inVehicle()).thenReturn(false);
        when(player.exemptOnGround()).thenCallRealMethod();
        player.actualMovement = new Vector3dm();
        player.stuckSpeedMultiplier = StuckSpeed.NONE;
        return player;
    }

    @Test
    void landingUpperBoundClampsNormalAirAndPreservesSpecialPhysics() throws Exception {
        GrimPlayer player = basePlayer();
        VectorData falling = new VectorData(new Vector3dm(0, -0.0784, 0), VectorData.VectorType.Normal);

        // 1.18.2+ normal air: -0.08 * 0.98 + 0.0002 = -0.0782 (forces floor hit from sub-0.001 lift)
        assertEquals(-0.0782, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);

        // <=1.18.1 normal air: -0.08 * 0.98 + 0.03 = -0.0484 (allows hidden lily-pad step-off, blocks sub-0.001 lift)
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_18);
        when(player.getMovementThreshold()).thenReturn(0.03);
        assertEquals(-0.0484, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);

        // Slow Falling on 1.18.2+: -0.01 * 0.98 + 0.0002 = -0.0096
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        when(player.getMovementThreshold()).thenReturn(0.0002);
        when(player.compensatedEntities.getSlowFallingAmplifier()).thenReturn(OptionalInt.of(0));
        assertEquals(-0.0096, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        when(player.compensatedEntities.getSlowFallingAmplifier()).thenReturn(OptionalInt.empty());

        // Custom low gravity below client 0.003 zeroing threshold stays 0.0
        when(player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY)).thenReturn(0.002);
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        when(player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY)).thenReturn(0.08);

        assertEquals(-0.02, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.02), 1e-6);
        assertEquals(0.4, LandingUncertainty.computeUpperBound(player, falling, false, 0.4, -0.5), 1e-6);

        player.wasTouchingWater = true;
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        player.wasTouchingWater = false;

        player.wasTouchingLava = true;
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        player.wasTouchingLava = false;

        player.isClimbing = true;
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        player.isClimbing = false;

        when(player.pointThreeEstimator.isNearClimbable()).thenReturn(true);
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        when(player.pointThreeEstimator.isNearClimbable()).thenReturn(false);

        player.uncertaintyHandler.isSteppingOnHoney = true;
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        player.uncertaintyHandler.isSteppingOnHoney = false;

        player.uncertaintyHandler.isSteppingNearBubbleColumn = true;
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        player.uncertaintyHandler.isSteppingNearBubbleColumn = false;

        when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION)).thenReturn(OptionalInt.of(0));
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        when(player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION)).thenReturn(OptionalInt.empty());

        VectorData cobweb = new VectorData(new Vector3dm(0, -0.00392, 0), VectorData.VectorType.Normal);
        cobweb.stuckSpeedMultiplier = StuckSpeed.COBWEB;
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, cobweb, false, 0.0, -0.5), 1e-6);

        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, true, 0.0, -0.5), 1e-6);

        player.isFlying = true;
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
        player.isFlying = false;

        when(player.inVehicle()).thenReturn(true);
        assertEquals(0.0, LandingUncertainty.computeUpperBound(player, falling, false, 0.0, -0.5), 1e-6);
    }

    @Test
    void wallPushDoesNotLeakIsStepMovementAndExemptOnGroundRequiresUpwardMotion() throws Exception {
        GrimPlayer player = basePlayer();
        when(player.getMaxUpStep()).thenReturn(0.6f);
        player.lastOnGround = true;
        player.boundingBox = new SimpleCollisionBox(0.4, 64.0, 0.2, 1.0, 65.8, 0.8, false);
        player.actualMovement = new Vector3dm(0.0, 0.0, 0.0);

        ClientVersion blockVer = CompensatedWorld.blockVersion;
        WrappedBlockState air = WrappedBlockState.getDefaultState(blockVer, StateTypes.AIR);
        WrappedBlockState stone = WrappedBlockState.getDefaultState(blockVer, StateTypes.STONE);
        WrappedBlockState bottomSlab = WrappedBlockState.getDefaultState(blockVer, StateTypes.STONE_SLAB);
        bottomSlab.setTypeData(Type.BOTTOM);

        Map<Vector3i, WrappedBlockState> blocks = new HashMap<>();
        BaseChunk[] sections = new BaseChunk[24];
        for (int s : new int[]{7, 8}) { // y=48..63 and y=64..79
            BaseChunk section = mock(BaseChunk.class);
            int baseY = (s << 4) - 64;
            when(section.get(any(ClientVersion.class), anyInt(), anyInt(), anyInt(), eq(false))).thenAnswer(inv ->
                    blocks.getOrDefault(new Vector3i(inv.getArgument(1), baseY + (int) inv.getArgument(2), inv.getArgument(3)), air));
            sections[s] = section;
        }
        Column column = new Column(0, 0, sections, new long[sections.length], 0);
        when(player.compensatedWorld.getChunk(0, 0)).thenReturn(column);
        when(player.compensatedWorld.getBlock(anyInt(), anyInt(), anyInt())).thenAnswer(inv ->
                blocks.getOrDefault(new Vector3i(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)), air));

        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 1; z++) {
                blocks.put(new Vector3i(x, 63, z), stone);
            }
        }
        blocks.put(new Vector3i(1, 64, 0), stone);
        blocks.put(new Vector3i(1, 65, 0), stone);

        VectorData candidate = new VectorData(new Vector3dm(0.2, -0.0784, 0.0), VectorData.VectorType.Normal);
        Vector3dm wallResult = Collisions.collide(player, 0.2, -0.0784, 0.0, -0.0784, candidate);
        assertEquals(0.0, wallResult.getX(), 1e-6);
        assertFalse(player.uncertaintyHandler.isStepMovement, "Pushing a 2-block wall must not set isStepMovement");
        assertFalse(player.exemptOnGround());

        blocks.put(new Vector3i(1, 64, 0), bottomSlab);
        blocks.remove(new Vector3i(1, 65, 0));

        player.actualMovement = new Vector3dm(0.2, 0.5, 0.0);
        Collisions.collide(player, 0.2, -0.0784, 0.0, -0.0784, null);
        assertFalse(player.uncertaintyHandler.isStepMovement, "Probe collide(data=null) must not mutate isStepMovement");

        Vector3dm stepResult = Collisions.collide(player, 0.2, -0.0784, 0.0, -0.0784, candidate);
        assertEquals(0.5, stepResult.getY(), 1e-6);
        assertTrue(player.uncertaintyHandler.isStepMovement);
        assertTrue(player.exemptOnGround(), "Upward step-up remains exemptOnGround");

        // Drop-step (actualMovement.y <= 0) keeps isStepMovement for vehicle logic, but does NOT exempt ground
        player.actualMovement = new Vector3dm(0.2, -0.1875, 0.0);
        assertTrue(player.uncertaintyHandler.isStepMovement);
        assertFalse(player.exemptOnGround());
        player.actualMovement = new Vector3dm(0.2, 0.0, 0.0);
        assertFalse(player.exemptOnGround());
    }

    @Test
    void offsetHandlerSetbacksUpwardMicroHopImmediatelyWithoutHorizontalFps() throws Exception {
        GrimPlayer player = basePlayer();
        OffsetHandler handler = mock(OffsetHandler.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(handler, "player", player);
        GrimPlayerFixture.set(handler, "verbose", new VerboseBuf());
        GrimPlayerFixture.set(handler, "threshold", 0.001);
        GrimPlayerFixture.set(handler, "immediateSetbackThreshold", 0.1);
        GrimPlayerFixture.set(handler, "maxAdvantage", 1.0);
        GrimPlayerFixture.set(handler, "maxCeiling", 4.0);
        GrimPlayerFixture.set(handler, "setbackViolationThreshold", 1.0);
        GrimPlayerFixture.set(handler, "setbackDecayMultiplier", 0.999);
        doAnswer(inv -> {
            GrimPlayerFixture.set(handler, "violations", (float) (handler.getViolations() + 1.0));
            return true;
        }).when(handler).flag(any(Verbose.Writer.class), any());

        PositionUpdate update = mock(PositionUpdate.class);

        player.actualMovement = new Vector3dm(0.08, 0.0, 0.0);
        player.uncertaintyHandler.offsetY = 0.0;
        handler.onPredictionComplete(new PredictionComplete(0.08, update, true));
        verify(player.getSetbackTeleportUtil(), never()).executeViolationSetback();

        player.actualMovement = new Vector3dm(0.0, 0.0785, 0.0);
        player.uncertaintyHandler.offsetY = 0.0785;
        player.uncertaintyHandler.lastExplosionOrKb.reset();
        handler.onPredictionComplete(new PredictionComplete(0.0785, update, true));
        verify(player.getSetbackTeleportUtil(), never()).executeViolationSetback();

        player.uncertaintyHandler.lastExplosionOrKb.expire();
        handler.onPredictionComplete(new PredictionComplete(0.0785, update, true));
        verify(player.getSetbackTeleportUtil(), times(1)).executeViolationSetback();

        GrimPlayerFixture.set(handler, "immediateSetbackThreshold", Double.MAX_VALUE);
        handler.onPredictionComplete(new PredictionComplete(0.0785, update, true));
        verify(player.getSetbackTeleportUtil(), times(1)).executeViolationSetback();
    }

    @Test
    void behaviorECatchesClientAttackPreservesBufferOnVerticalCollisionAndExemptsLegitArcs() throws Exception {
        GrimPlayer player = basePlayer();
        PacketEntity target = mock(PacketEntity.class);
        when(target.getType()).thenReturn(EntityTypes.PLAYER);
        player.compensatedEntities.entityMap.put(42, target);
        player.onGround = false;
        player.packetStateData.packetPlayerOnGround = false;
        player.fallDistance = 0.0001;

        BehaviorE check = mock(BehaviorE.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(check, "player", player);
        GrimPlayerFixture.set(check, "verbose", new VerboseBuf());
        GrimPlayerFixture.set(check, "minFallDistance", 0.07);
        GrimPlayerFixture.set(check, "playersOnly", true);
        doReturn(true).when(check).flag(anyString());

        send(check, PacketType.Play.Client.ATTACK, new WrapperPlayClientAttack(42));
        send(check, PacketType.Play.Client.ATTACK, new WrapperPlayClientAttack(42));
        verify(check, never()).flag(anyString());

        player.verticalCollision = true;
        send(check, PacketType.Play.Client.INTERACT_ENTITY, new WrapperPlayClientInteractEntity(
                42, WrapperPlayClientInteractEntity.InteractAction.ATTACK, null, Optional.empty(), Optional.empty()));
        player.verticalCollision = false;
        verify(check, never()).flag(anyString());

        send(check, PacketType.Play.Client.ATTACK, new WrapperPlayClientAttack(42));
        verify(check, times(1)).flag(anyString());

        GrimPlayerFixture.set(check, "buffer", 2.0);
        player.uncertaintyHandler.lastExplosionOrKb.reset();
        for (int i = 0; i < 6; i++) {
            player.uncertaintyHandler.lastExplosionOrKb.tick();
        }
        player.fallDistance = 0.015;
        send(check, PacketType.Play.Client.ATTACK, new WrapperPlayClientAttack(42));
        verify(check, times(1)).flag(anyString());

        player.uncertaintyHandler.lastExplosionOrKb.expire();
        player.isClimbing = true;
        send(check, PacketType.Play.Client.CLIENT_TICK_END, null);
        player.isClimbing = false;
        for (int i = 0; i < 4; i++) {
            send(check, PacketType.Play.Client.CLIENT_TICK_END, null);
        }
        player.fallDistance = 0.042;
        send(check, PacketType.Play.Client.ATTACK, new WrapperPlayClientAttack(42));
        verify(check, times(1)).flag(anyString());
    }

    private static void send(BehaviorE check, PacketTypeCommon type, PacketWrapper<?> wrapper) {
        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        when(event.getUser()).thenReturn(mock(User.class));
        when(event.getServerVersion()).thenReturn(ServerVersion.V_26_3);
        when(event.getPacketType()).thenReturn(type);
        when(event.getLastUsedWrapper()).thenCallRealMethod();
        doCallRealMethod().when(event).setLastUsedWrapper(any());
        if (wrapper != null) {
            event.setLastUsedWrapper(wrapper);
        }
        check.onPacketReceive(event);
    }
}
