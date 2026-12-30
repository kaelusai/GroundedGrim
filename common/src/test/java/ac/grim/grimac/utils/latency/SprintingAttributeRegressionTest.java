package ac.grim.grimac.utils.latency;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.events.packets.PacketSelfMetadataListener;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.data.packetentity.PacketEntitySelf;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import io.github.retrooper.packetevents.impl.netty.NettyManagerImpl;
import it.unimi.dsi.fastutil.floats.FloatList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SprintingAttributeRegressionTest {
    private static final float WALK_SPEED = 0.1f;

    private GrimPlayer player;
    private User user;
    private PlayerDataManager originalPlayers;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
        assertNotNull(CompensatedWorld.blockVersion);
        when(PacketEvents.getAPI().getNettyManager()).thenReturn(new NettyManagerImpl());
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        player = GrimPlayerFixture.player();
        player.entityID = 55;
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        when(player.canSkipTicks()).thenReturn(false);
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        CompensatedEntities entities = new CompensatedEntities(player);
        entities.self = new PacketEntitySelf(player);
        GrimPlayerFixture.set(player, "compensatedEntities", entities);
        CompensatedInventory inventory = mock(CompensatedInventory.class);
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();
        when(inventory.getItemInHand(any())).thenReturn(apple);
        GrimPlayerFixture.set(player, "inventory", inventory);
        doAnswer(call -> {
            player.lastTransactionSent.incrementAndGet();
            return null;
        }).when(player).sendTransaction();

        user = mock(User.class);
        when(user.getClientVersion()).thenAnswer(call -> player.getClientVersion());
        GrimPlayerFixture.set(player, "user", user);

        originalPlayers = GrimAPI.INSTANCE.getPlayerDataManager();
        PlayerDataManager players = mock(PlayerDataManager.class);
        when(players.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);
    }

    @AfterEach
    void cleanup() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", originalPlayers);
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
    }

    @Test
    void idleTickBetweenServerSprintEchoAndResprintAllowsWalkSpeedWithoutPoint0294() {
        clientTick(true);

        int echoMeta = sendSelfMetadata(List.of(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x08)));
        clientTick(false);
        ack(echoMeta);
        ack(echoMeta + 1);
        player.isSprinting = true;
        player.compensatedEntities.tickSprintingAttribute();
        FloatList speeds = player.compensatedEntities.getPossiblePlayerSpeeds();
        assertTrue(speeds.contains(WALK_SPEED), "Expected 0.10 walk speed to be allowed after idle stop + META(true): " + speeds);
    }

    @Test
    void splitMetadataTransactionWindowPreventsPoint0294FalsePositive() {
        clientTick(true);

        int metaTx = sendSelfMetadata(List.of(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x08)));
        ack(metaTx);
        clientTick(false);
        ack(metaTx + 1);

        player.isSprinting = true;
        player.compensatedEntities.tickSprintingAttribute();
        FloatList speeds = player.compensatedEntities.getPossiblePlayerSpeeds();
        assertTrue(speeds.contains(WALK_SPEED), "Expected 0.10 walk speed to be allowed across split [T, T+1] meta window: " + speeds);
    }

    @Test
    void legacySilentIdleSprintActionFlushesOnPong() {
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_20_3);
        when(player.canSkipTicks()).thenReturn(true);

        clientTick(true);
        int metaTx = sendSelfMetadata(List.of(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x08)));

        player.isSprinting = false;
        player.compensatedEntities.markSprintActionReceived();

        ack(metaTx);
        ack(metaTx + 1);

        player.isSprinting = true;
        player.compensatedEntities.tickSprintingAttribute();
        FloatList speeds = player.compensatedEntities.getPossiblePlayerSpeeds();
        assertTrue(speeds.contains(WALK_SPEED), "Expected silent idle flush on PONG to allow 0.10 walk speed: " + speeds);
    }

    @Test
    void walkingPlayerCannotRetainSprintBonusBypass() {
        float sprintSpeed = player.compensatedEntities.getPlayerSpeed(true);
        float walkSpeed = player.compensatedEntities.getPlayerSpeed(false);
        clientTick(true);
        assertEquals(List.of(sprintSpeed), player.compensatedEntities.getPossiblePlayerSpeeds());

        clientTick(false);
        assertEquals(List.of(walkSpeed), player.compensatedEntities.getPossiblePlayerSpeeds());

        int attrTx = sendSpeedAttribute(false);
        ack(attrTx);
        ack(attrTx + 1);
        clientTick(false);
        assertEquals(List.of(walkSpeed), player.compensatedEntities.getPossiblePlayerSpeeds());
    }

    @Test
    void metadataWithSharedFlagsAndHandStateSendsSinglePostTransaction() {
        int before = player.lastTransactionSent.get();
        List<EntityData<?>> data = new ArrayList<>();
        data.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x08));
        data.add(new EntityData<>(8, EntityDataTypes.BYTE, (byte) 0x01));

        int preTx = sendSelfMetadata(data);
        assertEquals(before + 1, preTx);
        assertEquals(preTx + 1, player.lastTransactionSent.get());
    }

    private void clientTick(boolean sprinting) {
        player.isSprinting = sprinting;
        player.compensatedEntities.tickSprintingAttribute();
        player.lastSprinting = player.isSprinting;
        player.lastSprintingForSpeed = player.isSprinting;
    }

    private int sendSelfMetadata(List<EntityData<?>> entries) {
        WrapperPlayServerEntityMetadata wrapper = new WrapperPlayServerEntityMetadata(player.entityID, new ArrayList<>(entries));
        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(PacketType.Play.Server.ENTITY_METADATA);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_11);
        doReturn(wrapper).when(event).getLastUsedWrapper();
        List<Runnable> afterSend = new ArrayList<>();
        when(event.getTasksAfterSend()).thenReturn(afterSend);
        new PacketSelfMetadataListener().onPacketSend(event);
        int preTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);
        return preTx;
    }

    private int sendSpeedAttribute(boolean sprintModifier) {
        player.sendTransaction();
        int tx = player.lastTransactionSent.get();
        List<WrapperPlayServerUpdateAttributes.PropertyModifier> modifiers = new ArrayList<>();
        if (sprintModifier) {
            modifiers.add(new WrapperPlayServerUpdateAttributes.PropertyModifier(
                    new ResourceLocation("minecraft", "sprinting"),
                    0.3d,
                    WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_TOTAL
            ));
        }
        WrapperPlayServerUpdateAttributes.Property prop = new WrapperPlayServerUpdateAttributes.Property(
                Attributes.MOVEMENT_SPEED, 0.1d, modifiers);
        player.latencyUtils.addRealTimeTask(tx, () -> player.compensatedEntities.updateAttributes(player.entityID, List.of(prop)));
        player.latencyUtils.addRealTimeTask(tx + 1, player.compensatedEntities::confirmSpeedUpdate);
        player.sendTransaction();
        return tx;
    }

    private void ack(int tx) {
        player.lastTransactionReceived.set(tx);
        player.latencyUtils.handleNettySyncTransaction(tx);
    }
}
