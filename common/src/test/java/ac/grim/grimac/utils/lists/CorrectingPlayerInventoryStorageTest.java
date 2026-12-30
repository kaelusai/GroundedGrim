package ac.grim.grimac.utils.lists;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.manager.AttackCooldownHandler;
import ac.grim.grimac.manager.TickManager;
import ac.grim.grimac.manager.tick.impl.TickInventory;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.platform.api.player.PlatformInventory;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.scheduler.EntityScheduler;
import ac.grim.grimac.platform.api.scheduler.PlatformScheduler;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.LogUtil;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.latency.CompensatedInventory;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CorrectingPlayerInventoryStorageTest {

    private GrimPlayer player;
    private PlatformPlayer platformPlayer;
    private PlatformInventory platformInventory;
    private CorrectingPlayerInventoryStorage storage;
    private TickManager tickManager;
    private TickManager originalTickManager;
    private PlatformLoader originalLoader;
    private ServerVersion originalServerVersion;
    private List<Runnable> scheduledCallbacks;
    private EntityScheduler entityScheduler;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        originalServerVersion = PacketEvents.getAPI().getServerManager().getVersion();
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);

        player = GrimPlayerFixture.player();
        platformPlayer = mock(PlatformPlayer.class);
        platformInventory = mock(PlatformInventory.class);
        when(platformPlayer.getInventory()).thenReturn(platformInventory);
        GrimPlayerFixture.set(player, "platformPlayer", platformPlayer);
        GrimPlayerFixture.set(player, "attackCooldown", mock(AttackCooldownHandler.class));
        CompensatedInventory compensatedInventory = new CompensatedInventory(player);
        compensatedInventory.isPacketInventoryActive = true;
        GrimPlayerFixture.set(player, "inventory", compensatedInventory);
        storage = compensatedInventory.inventory.getInventoryStorage();

        originalTickManager = GrimAPI.INSTANCE.getTickManager();
        tickManager = new TickManager();
        tickManager.currentTick = 10;
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "tickManager", tickManager);

        scheduledCallbacks = new ArrayList<>();
        entityScheduler = mock(EntityScheduler.class);
        doAnswer(inv -> {
            scheduledCallbacks.add(inv.getArgument(2));
            return null;
        }).when(entityScheduler).execute(any(), any(), any(), any(), anyLong());
        PlatformScheduler scheduler = mock(PlatformScheduler.class);
        when(scheduler.getEntityScheduler()).thenReturn(entityScheduler);
        PlatformLoader loader = mock(PlatformLoader.class);
        when(loader.getScheduler()).thenReturn(scheduler);
        originalLoader = GrimAPI.INSTANCE.getLoader();
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", loader);

        when(platformInventory.getStackForSync(anyInt(), anyInt(), any())).thenReturn(ItemStack.EMPTY);
        when(platformInventory.getOpenInventoryKey()).thenReturn("PLAYER");
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "tickManager", originalTickManager);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", originalLoader);
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(originalServerVersion);
    }

    @Test
    void coalescesPendingAndPeriodicMismatchesIntoSingleDeferredRefresh() {
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(4).build();
        ItemStack bread = ItemStack.builder().type(ItemTypes.BREAD).amount(2).build();
        ItemStack sword = ItemStack.builder().type(ItemTypes.IRON_SWORD).amount(1).build();

        // Refresh must not be scheduled until all mismatched slots finish setItem and lastWrite
        when(platformInventory.getStackForSync(eq(0), eq(36), any())).thenAnswer(inv -> {
            assertTrue(scheduledCallbacks.isEmpty());
            return apple;
        });
        when(platformInventory.getStackForSync(eq(1), eq(37), any())).thenAnswer(inv -> {
            assertTrue(scheduledCallbacks.isEmpty());
            return bread;
        });
        when(platformInventory.getStackForSync(eq(2), eq(38), any())).thenAnswer(inv -> {
            assertTrue(scheduledCallbacks.isEmpty());
            return sword;
        });

        storage.handleClientClaimedSlotSet(36);
        storage.handleClientClaimedSlotSet(37);

        player.lastTransactionSent.set(30);
        player.lastTransactionReceived.set(25);
        tickManager.currentTick = 190; // 190 % 5 == 0, (190 / 5) % 46 == 38
        storage.tickWithBukkit();

        assertEquals(1, scheduledCallbacks.size());
        assertEquals(ItemTypes.APPLE, storage.getItem(36).getType());
        assertEquals(ItemTypes.BREAD, storage.getItem(37).getType());
        assertEquals(ItemTypes.IRON_SWORD, storage.getItem(38).getType());

        // lastWrite must advance to lastTransactionSent (30), not stay at lastTransactionReceived (25)
        player.lastTransactionReceived.set(30);
        assertFalse(storage.isSlotOnClient(36));
        assertFalse(storage.isSlotOnClient(37));
        assertFalse(storage.isSlotOnClient(38));

        player.lastTransactionReceived.set(31);
        assertTrue(storage.isSlotOnClient(36));
        assertTrue(storage.isSlotOnClient(37));
        assertTrue(storage.isSlotOnClient(38));

        scheduledCallbacks.get(0).run();
        verify(platformPlayer, times(1)).updateInventory();
    }

    @Test
    void clearsClientClaimedEmptySlotsForAllCoalescedMismatches() {
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();
        ItemStack bread = ItemStack.builder().type(ItemTypes.BREAD).amount(1).build();

        when(platformInventory.getStackForSync(eq(0), eq(36), any())).thenReturn(apple);
        when(platformInventory.getStackForSync(eq(1), eq(37), any())).thenReturn(bread);

        storage.handleClientClaimedSlotSet(36);
        storage.handleClientClaimedEmpty(36);
        storage.handleClientClaimedSlotSet(37);
        storage.handleClientClaimedEmpty(37);

        tickManager.currentTick = 21;
        storage.tickWithBukkit();

        assertEquals(1, scheduledCallbacks.size());
        assertFalse(storage.isClientClaimedEmpty(36));
        assertFalse(storage.isClientClaimedEmpty(37));
    }

    @Test
    void preservesCoalescingAcrossUnmappedSlots() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_8_8);
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();
        ItemStack bread = ItemStack.builder().type(ItemTypes.BREAD).amount(1).build();

        when(platformInventory.getStackForSync(eq(0), eq(36), any())).thenReturn(apple);
        when(platformInventory.getStackForSync(eq(1), eq(37), any())).thenReturn(bread);

        storage.handleClientClaimedSlotSet(36);
        storage.handleClientClaimedSlotSet(8);
        storage.handleClientClaimedSlotSet(45);
        storage.handleClientClaimedSlotSet(37);

        tickManager.currentTick = 21;
        storage.tickWithBukkit();

        assertEquals(1, scheduledCallbacks.size());
        assertEquals(ItemTypes.APPLE, storage.getItem(36).getType());
        assertEquals(ItemTypes.BREAD, storage.getItem(37).getType());
        verify(platformInventory, never()).getStackForSync(anyInt(), eq(8), any());
        verify(platformInventory, never()).getStackForSync(anyInt(), eq(45), any());
    }

    @Test
    void defersInFlightServerChangesUntilFortyTickCapAndCoalescesAfterCap() {
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();
        ItemStack bread = ItemStack.builder().type(ItemTypes.BREAD).amount(1).build();
        ItemStack sword = ItemStack.builder().type(ItemTypes.IRON_SWORD).amount(1).build();

        when(platformInventory.getStackForSync(eq(0), eq(36), any())).thenReturn(apple);
        when(platformInventory.getStackForSync(eq(1), eq(37), any())).thenReturn(bread);
        when(platformInventory.getStackForSync(eq(2), eq(38), any())).thenReturn(sword);

        player.lastTransactionSent.set(10);
        player.lastTransactionReceived.set(10);
        storage.handleServerCorrectSlot(36);
        storage.handleClientClaimedSlotSet(36); // due tick 15
        storage.handleClientClaimedSlotSet(37); // due tick 15

        tickManager.currentTick = 21; // 6 ticks past due (< 40)
        storage.tickWithBukkit();

        assertEquals(1, scheduledCallbacks.size());
        assertTrue(storage.getItem(36).isEmpty());
        assertEquals(ItemTypes.BREAD, storage.getItem(37).getType());
        verify(platformInventory, never()).getStackForSync(eq(0), eq(36), any());

        scheduledCallbacks.clear();
        tickManager.currentTick = 50;
        storage.handleClientClaimedSlotSet(38); // due tick 55

        tickManager.currentTick = 56; // 41 ticks past due for slot 36 (>= 40)
        storage.tickWithBukkit();

        assertEquals(1, scheduledCallbacks.size());
        assertEquals(ItemTypes.APPLE, storage.getItem(36).getType());
        assertEquals(ItemTypes.IRON_SWORD, storage.getItem(38).getType());
    }

    @Test
    void schedulesRefreshInFinallyWhenLaterSlotThrows() {
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();
        AtomicInteger syncCalls = new AtomicInteger();

        when(platformInventory.getStackForSync(eq(0), eq(36), any())).thenAnswer(inv -> {
            if (syncCalls.incrementAndGet() == 2) {
                throw new IllegalStateException("sync failed");
            }
            return apple;
        });
        when(platformInventory.getStackForSync(eq(1), eq(37), any())).thenAnswer(inv -> {
            if (syncCalls.incrementAndGet() == 2) {
                throw new IllegalStateException("sync failed");
            }
            return apple;
        });

        storage.handleClientClaimedSlotSet(36);
        storage.handleClientClaimedSlotSet(37);
        tickManager.currentTick = 21;

        assertThrows(IllegalStateException.class, storage::tickWithBukkit);
        assertEquals(1, scheduledCallbacks.size());

        scheduledCallbacks.get(0).run();
        verify(platformPlayer, times(1)).updateInventory();
    }

    @Test
    void refreshesWrittenSlotEvenIfHeldItemHookFails() {
        queueCorrection();
        var hook = new IllegalStateException("cooldown");
        doThrow(hook).when(player.attackCooldown).updateHeldItem(false);
        player.lastTransactionSent.set(14);

        assertSame(hook, assertThrows(IllegalStateException.class, storage::tickWithBukkit));
        assertEquals(ItemTypes.APPLE, storage.getItem(36).getType());
        player.lastTransactionReceived.set(14);
        assertFalse(storage.isSlotOnClient(36));
        assertEquals(1, scheduledCallbacks.size());
        scheduledCallbacks.get(0).run();
        verify(platformPlayer).updateInventory();
    }

    @Test
    void retriesRejectedRefreshOncePerScanAndPreservesTheHookFailure() {
        queueCorrection();
        var hook = new IllegalStateException("cooldown");
        var rejected = new IllegalStateException("rejected");
        doThrow(hook).when(player.attackCooldown).updateHeldItem(false);
        rejectOnce(rejected);

        assertSame(hook, assertThrows(IllegalStateException.class, storage::tickWithBukkit));
        assertArrayEquals(new Throwable[]{rejected}, hook.getSuppressed());
        tickManager.currentTick++;
        storage.tickWithBukkit();
        tickManager.currentTick++;
        storage.tickWithBukkit();
        assertEquals(1, scheduledCallbacks.size());
        scheduledCallbacks.get(0).run();
        verify(platformPlayer).updateInventory();
    }

    @Test
    void limitsFailedSubmissionsAndStillChecksLaterPlayers() throws ReflectiveOperationException {
        queueCorrection();
        var rejected = new IllegalStateException("rejected");
        doThrow(rejected).when(entityScheduler).execute(eq(platformPlayer), any(), any(), any(), anyLong());

        var original = GrimAPI.INSTANCE.getPlayerDataManager();
        var players = mock(PlayerDataManager.class);
        GrimPlayer second = GrimPlayerFixture.player();
        var secondInventory = new CompensatedInventory(second);
        GrimPlayerFixture.set(second, "inventory", secondInventory);
        var other = mock(PlatformPlayer.class);
        GrimPlayerFixture.set(second, "platformPlayer", other);
        var inventory = mock(PlatformInventory.class);
        when(other.getInventory()).thenReturn(inventory);
        when(inventory.getStackForSync(anyInt(), anyInt(), any())).thenReturn(ItemStack.EMPTY);
        storage.handleClientClaimedEmpty(37);
        secondInventory.inventory.getInventoryStorage().handleClientClaimedSlotSet(36);
        when(players.getEntries()).thenReturn(List.of(player, second));

        try (var log = mockStatic(LogUtil.class)) {
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);
            var tick = new TickInventory();
            for (int i = 26; i <= 29; ++i) {
                tickManager.currentTick = i;
                tick.tick();
                verify(inventory).getStackForSync(eq(0), eq(36), any());
                assertFalse(storage.isClientClaimedEmpty(37));
            }
            verify(entityScheduler, times(3)).execute(eq(platformPlayer), any(), any(), any(), anyLong());
            log.verify(() -> LogUtil.warn(anyString(), same(rejected)), times(1));
        } finally {
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", original);
        }
    }

    @Test
    void retryDefersToNeedResendWhenPacketInventoryTurnsInactive() {
        queueCorrection();
        rejectOnce(new IllegalStateException("rejected"));
        assertThrows(IllegalStateException.class, storage::tickWithBukkit);
        player.inventory.isPacketInventoryActive = false;
        player.inventory.needResend = true;
        when(platformInventory.getOpenInventoryKey()).thenReturn("ANVIL");
        tickManager.currentTick++;
        storage.tickWithBukkit();
        assertEquals(1, scheduledCallbacks.size());
        scheduledCallbacks.get(0).run();
        verify(platformPlayer, never()).updateInventory();
        assertTrue(player.inventory.needResend);

        when(platformInventory.getOpenInventoryKey()).thenReturn("PLAYER");
        tickManager.currentTick++;
        storage.tickWithBukkit();
        scheduledCallbacks.get(1).run();
        verify(platformPlayer).updateInventory();
        assertFalse(player.inventory.needResend);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ANVIL", "HORSE"})
    void checksLiveMenuOnEntityThreadBeforeTheWindowTransactionIsAcknowledged(String menu) {
        queueCorrection();
        storage.tickWithBukkit();
        verify(platformInventory, never()).getOpenInventoryKey();
        when(platformInventory.getOpenInventoryKey()).thenReturn(menu);
        scheduledCallbacks.get(0).run();
        verify(platformPlayer, never()).updateInventory();
    }

    @ParameterizedTest
    @ValueSource(strings = {"hopper", "generic_9x6"})
    void stillRefreshesTrackedContainers(String menu) {
        queueCorrection();
        when(platformInventory.getOpenInventoryKey()).thenReturn(menu);
        storage.tickWithBukkit();
        scheduledCallbacks.get(0).run();
        verify(platformPlayer).updateInventory();
    }

    @Test
    void overlappingScanCannotConsumeTheSameRefreshTwice() {
        queueCorrection();
        doAnswer(inv -> {
            if (scheduledCallbacks.isEmpty()) {
                scheduledCallbacks.add(inv.getArgument(2));
                storage.tickWithBukkit();
            } else {
                fail("refresh submitted again while the first submission was in progress");
            }
            return null;
        }).when(entityScheduler).execute(any(), any(), any(), any(), anyLong());
        storage.tickWithBukkit();
        verify(entityScheduler).execute(any(), any(), any(), any(), anyLong());
    }

    private void queueCorrection() {
        var apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();
        when(platformInventory.getStackForSync(eq(0), eq(36), any())).thenReturn(apple);
        storage.handleClientClaimedSlotSet(36);
        tickManager.currentTick = 21;
    }

    private void rejectOnce(RuntimeException failure) {
        doThrow(failure).doAnswer(inv -> {
            scheduledCallbacks.add(inv.getArgument(2));
            return null;
        }).when(entityScheduler).execute(any(), any(), any(), any(), anyLong());
    }

    @Test
    void recoversAfterDroppedTaskAndKeepsNeedResendIndependent() {
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();

        when(platformInventory.getStackForSync(eq(0), eq(36), any())).thenReturn(apple);
        storage.handleClientClaimedSlotSet(36);
        tickManager.currentTick = 21;
        storage.tickWithBukkit();
        assertEquals(1, scheduledCallbacks.size());

        // Drop the first callback (never run it) and verify the next scan still schedules a refresh
        scheduledCallbacks.clear();
        when(platformInventory.getStackForSync(eq(0), eq(36), any())).thenReturn(ItemStack.EMPTY);
        when(platformInventory.getOpenInventoryKey()).thenReturn("PLAYER");
        player.inventory.needResend = true;
        storage.handleClientClaimedSlotSet(36);
        tickManager.currentTick = 31;
        storage.tickWithBukkit();

        assertEquals(2, scheduledCallbacks.size());
        scheduledCallbacks.forEach(Runnable::run);
        verify(platformPlayer, times(2)).updateInventory();
        assertFalse(player.inventory.needResend);
    }
}
