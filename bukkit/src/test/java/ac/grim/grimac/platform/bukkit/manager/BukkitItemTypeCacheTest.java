package ac.grim.grimac.platform.bukkit.manager;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import io.github.retrooper.packetevents.impl.netty.NettyManagerImpl;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BukkitItemTypeCacheTest {
    @BeforeAll
    static void init() {
        PacketEventsAPI<?> api = mock(PacketEventsAPI.class, RETURNS_DEEP_STUBS);
        when(api.getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        when(api.getSettings()).thenReturn(new PacketEventsSettings());
        when(api.getNettyManager()).thenReturn(new NettyManagerImpl());
        PacketEvents.setAPI(api);
    }

    @BeforeEach
    void resetCache() {
        BukkitItemTypeCache.clearForTests();
    }

    @Test
    void resolvesCanonicalUsableMaterialsAndReturnsNullForEmptyOrAir() {
        assertEquals(ItemTypes.APPLE, BukkitItemTypeCache.resolve(stack(Material.APPLE, 3), ServerVersion.V_1_21_11));
        assertEquals(ItemTypes.CROSSBOW, BukkitItemTypeCache.resolve(stack(Material.CROSSBOW, 1), ServerVersion.V_1_21_11));
        assertEquals(ItemTypes.POTION, BukkitItemTypeCache.resolve(stack(Material.POTION, 1), ServerVersion.V_1_21_11));

        assertNull(BukkitItemTypeCache.resolve(null, ServerVersion.V_1_21_11));
        assertNull(BukkitItemTypeCache.resolve(stack(Material.AIR, 1), ServerVersion.V_1_21_11));
        assertNull(BukkitItemTypeCache.resolve(stack(Material.CAVE_AIR, 1), ServerVersion.V_1_21_11));
        assertNull(BukkitItemTypeCache.resolve(stack(Material.VOID_AIR, 1), ServerVersion.V_1_21_11));
        assertNull(BukkitItemTypeCache.resolve(stack(Material.APPLE, 0), ServerVersion.V_1_21_11));
        assertNull(BukkitItemTypeCache.resolve(stack(Material.APPLE, -1), ServerVersion.V_1_21_11));
        assertNull(BukkitItemTypeCache.resolve(stack(Material.LEGACY_APPLE, 1), ServerVersion.V_1_21_11));
    }

    private static ItemStack stack(Material material, int amount) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenReturn(amount);
        return stack;
    }
}
