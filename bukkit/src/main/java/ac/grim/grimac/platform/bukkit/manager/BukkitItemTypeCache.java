package ac.grim.grimac.platform.bukkit.manager;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReferenceArray;

final class BukkitItemTypeCache {
    private static final AtomicReferenceArray<ItemType> CACHE = new AtomicReferenceArray<>(Material.values().length);

    private BukkitItemTypeCache() {
    }

    static @Nullable ItemType resolve(@Nullable ItemStack stack, ServerVersion version) {
        if (stack == null || stack.getAmount() <= 0) return null;
        Material material = stack.getType();
        if (material == null || material.isLegacy()) return null;
        if (material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR) {
            return null;
        }
        int ordinal = material.ordinal();
        if (ordinal < 0 || ordinal >= CACHE.length()) return null;
        ItemType cached = CACHE.get(ordinal);
        if (cached != null) {
            return cached == ItemTypes.AIR ? null : cached;
        }

        NamespacedKey key = material.getKey();
        ItemType type = ItemTypes.getByName(key.toString());
        if (type != null) {
            ClientVersion protocol = version.toClientVersion();
            ResourceLocation name = type.getName();
            int id = type.getId(protocol);
            if (id < 0 || ItemTypes.getById(protocol, id) != type
                    || !key.getNamespace().equals(name.getNamespace()) || !key.getKey().equals(name.getKey())) {
                type = null;
            }
        }
        // Cache AIR as a negative sentinel for materials without a direct ItemType match.
        CACHE.compareAndSet(ordinal, null, type != null ? type : ItemTypes.AIR);
        return type;
    }

    static void clearForTests() {
        for (int i = 0; i < CACHE.length(); i++) {
            CACHE.set(i, null);
        }
    }
}
