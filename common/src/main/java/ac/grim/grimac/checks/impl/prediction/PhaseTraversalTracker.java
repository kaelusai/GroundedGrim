package ac.grim.grimac.checks.impl.prediction;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.PistonData;
import ac.grim.grimac.utils.data.ShulkerData;
import ac.grim.grimac.utils.math.GrimMath;
import ac.grim.grimac.utils.nmsutil.CollisionBounds;
import ac.grim.grimac.utils.nmsutil.Collisions;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.defaulttags.BlockTags;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3i;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

final class PhaseTraversalTracker {
    private static final double EPS = SimpleCollisionBox.COLLISION_EPSILON;
    private static final double SWEEP_SHRINK = 1e-5;
    // Vanilla BlockPush flips sign around +0.29 into a 1-block wall (corner offset 0.21 crosses 0.5).
    private static final double VANILLA_PUSH_FLIP = 0.29;
    private static final double PUSH_SAFETY_MARGIN = 0.03;
    private static final double MIN_PUSH_LIMIT = 0.20;
    private static final double ENTRY_CENTER_MARGIN = 0.10;
    private static final double DEEPEN_FREEZE_DELTA = 1e-4;
    private static final double DEEPEN_FLAG_DELTA = 0.02;
    private static final double MIN_TRACKED_HEIGHT_OVER_FEET = 0.5;
    private static final double SWEPT_HORIZONTAL_TRIGGER = 0.05;
    private static final double SWEPT_VERTICAL_TRIGGER = 0.15;
    private static final double MAX_OPPOSITE_EXIT_DISTANCE = 4.0;

    private final Long2ObjectOpenHashMap<EntryRecord> activeEntries = new Long2ObjectOpenHashMap<>();

    enum Evaluation {
        CLEAN,
        DEEPENING,
        VIOLATION
    }

    void clear() {
        activeEntries.clear();
    }

    void reset(@NotNull GrimPlayer player, @NotNull SimpleCollisionBox box) {
        activeEntries.clear();
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        Collisions.getCollisionBoxes(player, box, boxes, false);
        for (SimpleCollisionBox collided : boxes) {
            if (!box.isIntersected(collided) || isLegacyGlitchyBlock(player, collided)) continue;
            if (!shouldStartTracking(player, box, collided)) continue;
            recordEntry(box, collided);
        }
    }

    Evaluation evaluate(@NotNull GrimPlayer player, @NotNull SimpleCollisionBox oldBB,
                        @NotNull SimpleCollisionBox newBB, @NotNull List<SimpleCollisionBox> newBoxes) {
        boolean deepening = false;
        LongOpenHashSet seenThisTick = null;

        for (SimpleCollisionBox box : newBoxes) {
            if (!newBB.isIntersected(box) || isLegacyGlitchyBlock(player, box)) continue;

            if (!oldBB.isIntersected(box)) {
                return Evaluation.VIOLATION;
            }

            long key = blockKey(box);
            EntryRecord entry = activeEntries.get(key);
            if (entry == null) {
                if (!shouldStartTracking(player, oldBB, box)) continue;
                entry = recordEntry(oldBB, box);
                if (entry == null) continue;
            }

            if (seenThisTick == null) {
                seenThisTick = new LongOpenHashSet(Math.max(4, activeEntries.size()));
            }
            seenThisTick.add(key);

            Evaluation axisEval = checkAxisDeepening(player, entry, oldBB, newBB, box);
            if (axisEval == Evaluation.VIOLATION) {
                return Evaluation.VIOLATION;
            }
            if (axisEval == Evaluation.DEEPENING) {
                deepening = true;
            }
        }

        if (!activeEntries.isEmpty()) {
            Iterator<Long2ObjectOpenHashMap.Entry<EntryRecord>> it = activeEntries.long2ObjectEntrySet().iterator();
            while (it.hasNext()) {
                Long2ObjectOpenHashMap.Entry<EntryRecord> mapEntry = it.next();
                if (seenThisTick != null && seenThisTick.contains(mapEntry.getLongKey())) continue;

                EntryRecord record = mapEntry.getValue();
                if (newBB.isIntersected(record.toBox()) && isStillSuffocating(player, record)) {
                    // Keep the original entry anchor alive even if the player jumped so they cannot reset entryX.
                    Evaluation axisEval = checkAxisDeepening(player, record, oldBB, newBB, record.toBox());
                    if (axisEval == Evaluation.VIOLATION) {
                        return Evaluation.VIOLATION;
                    }
                    if (axisEval == Evaluation.DEEPENING) {
                        deepening = true;
                    }
                    continue;
                }

                if (exitedOppositeSide(player, record, newBB)) {
                    return Evaluation.VIOLATION;
                }
                it.remove();
            }
        }

        if (hasTunneledThroughWall(player, oldBB, newBB)) {
            return Evaluation.VIOLATION;
        }

        return deepening ? Evaluation.DEEPENING : Evaluation.CLEAN;
    }

    boolean isLegacyGlitchyBlock(@NotNull GrimPlayer player, @NotNull SimpleCollisionBox box) {
        if (!player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_8)) return false;
        WrappedBlockState state = player.compensatedWorld.getBlock(
                (box.minX + box.maxX) / 2.0,
                (box.minY + box.maxY) / 2.0,
                (box.minZ + box.maxZ) / 2.0
        );
        return BlockTags.ANVIL.contains(state.getType())
                || state.getType() == StateTypes.CHEST
                || state.getType() == StateTypes.TRAPPED_CHEST;
    }

    private EntryRecord recordEntry(@NotNull SimpleCollisionBox playerBox, @NotNull SimpleCollisionBox blockBox) {
        double centerX = (blockBox.minX + blockBox.maxX) * 0.5;
        double centerZ = (blockBox.minZ + blockBox.maxZ) * 0.5;
        double entryX = (playerBox.minX + playerBox.maxX) * 0.5;
        double entryZ = (playerBox.minZ + playerBox.maxZ) * 0.5;

        int sideX = 0;
        if (entryX < centerX - ENTRY_CENTER_MARGIN && playerBox.minX < blockBox.minX) {
            sideX = -1;
        } else if (entryX > centerX + ENTRY_CENTER_MARGIN && playerBox.maxX > blockBox.maxX) {
            sideX = 1;
        }

        int sideZ = 0;
        if (entryZ < centerZ - ENTRY_CENTER_MARGIN && playerBox.minZ < blockBox.minZ) {
            sideZ = -1;
        } else if (entryZ > centerZ + ENTRY_CENTER_MARGIN && playerBox.maxZ > blockBox.maxZ) {
            sideZ = 1;
        }

        if (sideX == 0 && sideZ == 0) {
            return null;
        }

        int bx = GrimMath.floor(centerX);
        int by = GrimMath.floor((blockBox.minY + blockBox.maxY) * 0.5);
        int bz = GrimMath.floor(centerZ);
        EntryRecord record = new EntryRecord(
                bx, by, bz,
                blockBox.minX, blockBox.minY, blockBox.minZ,
                blockBox.maxX, blockBox.maxY, blockBox.maxZ,
                entryX, entryZ, sideX, sideZ
        );
        activeEntries.put(new Vector3i(bx, by, bz).getSerializedPosition(), record);
        return record;
    }

    private Evaluation checkAxisDeepening(@NotNull GrimPlayer player, @NotNull EntryRecord entry,
                                          @NotNull SimpleCollisionBox oldBB, @NotNull SimpleCollisionBox newBB,
                                          @NotNull SimpleCollisionBox box) {
        // Jumping up onto a single-block falling sand/gravel block should not flag mid-jump.
        boolean jumpingOverSingleBlock = newBB.minY > oldBB.minY + 0.05
                && !suffocatesAtBlock(player, entry.bx, entry.by + 1, entry.bz);
        if (jumpingOverSingleBlock) {
            return Evaluation.CLEAN;
        }

        double pushUncertainty = (player.canSkipTicks() || !player.packetStateData.didLastMovementIncludePosition)
                ? player.getMovementThreshold() : 0.0;
        double deepOffset = Math.max(MIN_PUSH_LIMIT, VANILLA_PUSH_FLIP - pushUncertainty - PUSH_SAFETY_MARGIN);

        double newCenterX = (newBB.minX + newBB.maxX) * 0.5;
        double newCenterZ = (newBB.minZ + newBB.maxZ) * 0.5;

        Evaluation xEval = Evaluation.CLEAN;
        if (entry.sideX != 0 && !suffocatesAtBlock(player, entry.bx + entry.sideX, entry.by, entry.bz)) {
            xEval = evaluateAxis(entry.sideX, entry.entryX, newCenterX, box.minX, box.maxX, deepOffset);
            if (xEval == Evaluation.VIOLATION) return Evaluation.VIOLATION;
        }

        Evaluation zEval = Evaluation.CLEAN;
        if (entry.sideZ != 0 && !suffocatesAtBlock(player, entry.bx, entry.by, entry.bz + entry.sideZ)) {
            zEval = evaluateAxis(entry.sideZ, entry.entryZ, newCenterZ, box.minZ, box.maxZ, deepOffset);
            if (zEval == Evaluation.VIOLATION) return Evaluation.VIOLATION;
        }

        return (xEval == Evaluation.DEEPENING || zEval == Evaluation.DEEPENING)
                ? Evaluation.DEEPENING
                : Evaluation.CLEAN;
    }

    private static Evaluation evaluateAxis(int side, double entryCenter, double newCenter,
                                           double min, double max, double deepOffset) {
        if (side < 0) {
            double flagLimit = min + deepOffset;
            if (newCenter > flagLimit && newCenter > entryCenter + DEEPEN_FLAG_DELTA) {
                return Evaluation.VIOLATION;
            }
            if (newCenter > entryCenter + DEEPEN_FREEZE_DELTA) {
                return Evaluation.DEEPENING;
            }
        } else {
            double flagLimit = max - deepOffset;
            if (newCenter < flagLimit && newCenter < entryCenter - DEEPEN_FLAG_DELTA) {
                return Evaluation.VIOLATION;
            }
            if (newCenter < entryCenter - DEEPEN_FREEZE_DELTA) {
                return Evaluation.DEEPENING;
            }
        }
        return Evaluation.CLEAN;
    }

    private static boolean exitedOppositeSide(@NotNull GrimPlayer player, @NotNull EntryRecord record,
                                              @NotNull SimpleCollisionBox newBB) {
        if (newBB.maxY <= record.minY + EPS || newBB.minY >= record.maxY - EPS) {
            return false;
        }
        double newCenterX = (newBB.minX + newBB.maxX) * 0.5;
        double newCenterZ = (newBB.minZ + newBB.maxZ) * 0.5;
        double midX = (record.minX + record.maxX) * 0.5;
        double midZ = (record.minZ + record.maxZ) * 0.5;

        if (Math.abs(newCenterX - midX) > MAX_OPPOSITE_EXIT_DISTANCE
                || Math.abs(newCenterZ - midZ) > MAX_OPPOSITE_EXIT_DISTANCE) {
            return false;
        }

        boolean crossedX = record.sideX != 0
                && !suffocatesAtBlock(player, record.bx + record.sideX, record.by, record.bz)
                && newBB.maxZ > record.minZ + EPS && newBB.minZ < record.maxZ - EPS
                && (record.sideX < 0 ? newCenterX > midX : newCenterX < midX);
        boolean crossedZ = record.sideZ != 0
                && !suffocatesAtBlock(player, record.bx, record.by, record.bz + record.sideZ)
                && newBB.maxX > record.minX + EPS && newBB.minX < record.maxX - EPS
                && (record.sideZ < 0 ? newCenterZ > midZ : newCenterZ < midZ);
        if (!crossedX && !crossedZ) return false;

        return isStillSuffocating(player, record);
    }

    private boolean hasTunneledThroughWall(@NotNull GrimPlayer player, @NotNull SimpleCollisionBox oldBB,
                                           @NotNull SimpleCollisionBox newBB) {
        // Ground riptide lifts player.lastY in MovementCheckRunner without lifting Phase.oldBB.
        if (player.packetStateData.tryingToRiptide || player.riptideSpinAttackTicks >= 19
                || (player.predictedVelocity != null && player.predictedVelocity.isTrident())) {
            return false;
        }

        double dx = Math.abs(((newBB.minX + newBB.maxX) - (oldBB.minX + oldBB.maxX)) * 0.5);
        double dy = Math.abs(newBB.minY - oldBB.minY);
        double dz = Math.abs(((newBB.minZ + newBB.maxZ) - (oldBB.minZ + oldBB.maxZ)) * 0.5);
        if (dx <= SWEPT_HORIZONTAL_TRIGGER && dz <= SWEPT_HORIZONTAL_TRIGGER && dy <= SWEPT_VERTICAL_TRIGGER) {
            return false;
        }

        SimpleCollisionBox swept = new SimpleCollisionBox(
                Math.min(oldBB.minX, newBB.minX),
                Math.min(oldBB.minY, newBB.minY),
                Math.min(oldBB.minZ, newBB.minZ),
                Math.max(oldBB.maxX, newBB.maxX),
                Math.max(oldBB.maxY, newBB.maxY),
                Math.max(oldBB.maxZ, newBB.maxZ),
                false
        );

        // Collisions.getCollisionBoxes resolves with padded=true, so check the same padded bounds first.
        if (!CollisionBounds.isWithinLimits(player, swept, true)) {
            return false;
        }

        List<SimpleCollisionBox> rawBoxes = new ArrayList<>();
        Collisions.getCollisionBoxes(player, swept, rawBoxes, false);
        if (rawBoxes.isEmpty()) return false;

        double baseMinY = Math.min(oldBB.minY, newBB.minY);
        double maxStepHeight = player.getMaxUpStep() + EPS;

        List<SimpleCollisionBox> blockers = new ArrayList<>();
        for (SimpleCollisionBox box : rawBoxes) {
            if (isLegacyGlitchyBlock(player, box)) continue;
            if (oldBB.isIntersected(box) || newBB.isIntersected(box)) continue;
            // Pre-1.21 clients step up and back down over low narrow blocks within a single tick.
            if (box.maxY - baseMinY <= maxStepHeight) continue;
            if (overlapsDynamicBlock(player, box)) continue;
            int bx = GrimMath.floor((box.minX + box.maxX) * 0.5);
            int by = GrimMath.floor((box.minY + box.maxY) * 0.5);
            int bz = GrimMath.floor((box.minZ + box.maxZ) * 0.5);
            if (player.compensatedWorld.wasRecentlyChangedByServer(bx, by, bz)) continue;
            blockers.add(box);
        }
        if (blockers.isEmpty()) return false;

        SimpleCollisionBox start = oldBB.copy().expand(-SWEEP_SHRINK);
        SimpleCollisionBox end = newBB.copy().expand(-SWEEP_SHRINK);

        // Vanilla resolves collisions axis by axis, so tunneling occurs only if every axial route is blocked.
        return !isAxialRouteClear(start, end, blockers, Axis.Y, Axis.X, Axis.Z)
                && !isAxialRouteClear(start, end, blockers, Axis.Y, Axis.Z, Axis.X)
                && !isAxialRouteClear(start, end, blockers, Axis.X, Axis.Z, Axis.Y)
                && !isAxialRouteClear(start, end, blockers, Axis.Z, Axis.X, Axis.Y);
    }

    private enum Axis {
        X, Y, Z
    }

    private static boolean isAxialRouteClear(@NotNull SimpleCollisionBox start, @NotNull SimpleCollisionBox end,
                                             @NotNull List<SimpleCollisionBox> blockers,
                                             Axis first, Axis second, Axis third) {
        SimpleCollisionBox current = start.copy();
        if (!advanceAxis(current, end, blockers, first)) return false;
        if (!advanceAxis(current, end, blockers, second)) return false;
        return advanceAxis(current, end, blockers, third);
    }

    private static boolean advanceAxis(@NotNull SimpleCollisionBox current, @NotNull SimpleCollisionBox target,
                                       @NotNull List<SimpleCollisionBox> blockers, Axis axis) {
        SimpleCollisionBox segment = current.copy();
        switch (axis) {
            case X -> {
                segment.minX = Math.min(current.minX, target.minX);
                segment.maxX = Math.max(current.maxX, target.maxX);
                current.minX = target.minX;
                current.maxX = target.maxX;
            }
            case Y -> {
                segment.minY = Math.min(current.minY, target.minY);
                segment.maxY = Math.max(current.maxY, target.maxY);
                current.minY = target.minY;
                current.maxY = target.maxY;
            }
            case Z -> {
                segment.minZ = Math.min(current.minZ, target.minZ);
                segment.maxZ = Math.max(current.maxZ, target.maxZ);
                current.minZ = target.minZ;
                current.maxZ = target.maxZ;
            }
        }
        for (SimpleCollisionBox blocker : blockers) {
            if (segment.isIntersected(blocker)) {
                return false;
            }
        }
        return true;
    }

    private static boolean shouldStartTracking(@NotNull GrimPlayer player, @NotNull SimpleCollisionBox playerBox,
                                               @NotNull SimpleCollisionBox blockBox) {
        if (blockBox.maxY <= playerBox.minY + MIN_TRACKED_HEIGHT_OVER_FEET) return false;
        // Only track full-footprint suffocating cubes where vanilla BlockPush applies.
        if (blockBox.maxX - blockBox.minX < 0.99 || blockBox.maxZ - blockBox.minZ < 0.99) return false;
        if (overlapsDynamicBlock(player, blockBox)) return false;

        int bx = GrimMath.floor((blockBox.minX + blockBox.maxX) * 0.5);
        int by = GrimMath.floor((blockBox.minY + blockBox.maxY) * 0.5);
        int bz = GrimMath.floor((blockBox.minZ + blockBox.maxZ) * 0.5);
        return suffocatesAtBlock(player, bx, by, bz);
    }

    private static boolean overlapsDynamicBlock(@NotNull GrimPlayer player, @NotNull SimpleCollisionBox blockBox) {
        for (PistonData piston : player.compensatedWorld.activePistons) {
            for (SimpleCollisionBox pistonBox : piston.boxes) {
                if (pistonBox.isCollided(blockBox)) return true;
            }
        }
        for (ShulkerData shulker : player.compensatedWorld.openShulkerBoxes) {
            if (shulker.getCollision().isCollided(blockBox)) return true;
        }
        return false;
    }

    private static boolean isStillSuffocating(@NotNull GrimPlayer player, @NotNull EntryRecord record) {
        if (!suffocatesAtBlock(player, record.bx, record.by, record.bz)) return false;
        SimpleCollisionBox probe = record.toBox().expand(-EPS);
        return !Collisions.isEmpty(player, probe);
    }

    private static boolean suffocatesAtBlock(@NotNull GrimPlayer player, int x, int y, int z) {
        if (player.compensatedWorld.getBlock(x, y, z).getType().isAir()) return false;
        return Collisions.doesBlockSuffocate(player, x, y, z);
    }

    private static long blockKey(@NotNull SimpleCollisionBox box) {
        int bx = GrimMath.floor((box.minX + box.maxX) * 0.5);
        int by = GrimMath.floor((box.minY + box.maxY) * 0.5);
        int bz = GrimMath.floor((box.minZ + box.maxZ) * 0.5);
        return new Vector3i(bx, by, bz).getSerializedPosition();
    }

    private record EntryRecord(
            int bx, int by, int bz,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double entryX, double entryZ,
            int sideX, int sideZ
    ) {
        SimpleCollisionBox toBox() {
            return new SimpleCollisionBox(minX, minY, minZ, maxX, maxY, maxZ, false);
        }
    }
}
