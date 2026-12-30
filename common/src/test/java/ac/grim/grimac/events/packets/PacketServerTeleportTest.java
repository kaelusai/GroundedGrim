package ac.grim.grimac.events.packets;

import ac.grim.grimac.checks.impl.prediction.Phase;
import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.manager.CheckManager;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.anyBoolean;
import static org.mockito.Mockito.anyString;

class PacketServerTeleportTest {
    private ConfigManager originalConfig;

    @BeforeAll
    static void initialize() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @org.junit.jupiter.api.BeforeEach
    void setupConfig() throws Exception {
        originalConfig = GrimAPI.INSTANCE.getConfigManager().getConfig();
        ConfigManager config = mock(ConfigManager.class);
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(c -> c.getArgument(1));
        when(config.getDoubleElse(anyString(), org.mockito.ArgumentMatchers.anyDouble())).thenAnswer(c -> c.getArgument(1));
        when(config.getIntElse(anyString(), org.mockito.ArgumentMatchers.anyInt())).thenAnswer(c -> c.getArgument(1));
        when(config.getStringElse(anyString(), org.mockito.ArgumentMatchers.anyString())).thenAnswer(c -> c.getArgument(1));
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", config);
    }

    @AfterEach
    void restoreConfig() throws Exception {
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", originalConfig);
    }

    @Test
    void firstPositionAnchorsPhaseBeforeTheFirstMovementPacket() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.pose = ac.grim.grimac.utils.enums.Pose.STANDING;
        player.boundingBox = new SimpleCollisionBox(0, 0, 0, 0.6, 1.8, 0.6);

        Phase phase = new Phase(player);
        CheckManager checks = mock(CheckManager.class);
        when(checks.get(Phase.class)).thenReturn(phase);
        PacketWorldBorder border = mock(PacketWorldBorder.class);
        when(border.getMinX()).thenReturn(-30_000_000.0);
        when(border.getMinZ()).thenReturn(-30_000_000.0);
        when(border.getMaxX()).thenReturn(30_000_000.0);
        when(border.getMaxZ()).thenReturn(30_000_000.0);
        when(checks.get(PacketWorldBorder.class)).thenReturn(border);
        GrimPlayerFixture.set(player, "checkManager", checks);

        PacketServerTeleport.initializeFirstPosition(player, 1520.5, 65.0, -1519.5, 90.0f, 0.0f);

        SimpleCollisionBox anchored = phaseOldBB(phase);
        assertSame(player.boundingBox, anchored);
        assertEquals(1520.2, anchored.minX, 1e-6);
        assertEquals(65.0, anchored.minY, 1e-6);
        assertEquals(-1519.8, anchored.minZ, 1e-6);
        assertEquals(1520.8, anchored.maxX, 1e-6);
        assertEquals(66.8, anchored.maxY, 1e-6);
        assertEquals(-1519.2, anchored.maxZ, 1e-6);
    }

    private static SimpleCollisionBox phaseOldBB(Phase phase) throws Exception {
        Field field = Phase.class.getDeclaredField("oldBB");
        field.setAccessible(true);
        return (SimpleCollisionBox) field.get(phase);
    }
}
