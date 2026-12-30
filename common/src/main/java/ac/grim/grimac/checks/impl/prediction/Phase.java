package ac.grim.grimac.checks.impl.prediction;

import ac.grim.grimac.checks.Check;
import ac.grim.grimac.checks.CheckData;
import ac.grim.grimac.checks.type.PostPredictionListener;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.enums.Pose;
import ac.grim.grimac.utils.math.GrimMath;
import ac.grim.grimac.utils.nmsutil.Collisions;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@CheckData(name = "Phase", stableKey = "grim.prediction.phase", description = "Moved into a solid block during movement prediction", setback = 1, decay = 0.005f)
public class Phase extends Check implements PostPredictionListener {
    private static final double EPS = SimpleCollisionBox.COLLISION_EPSILON;

    private @Nullable SimpleCollisionBox oldBB;
    private final AtomicReference<SimpleCollisionBox> pendingSeedBB = new AtomicReference<>();
    private final PhaseTraversalTracker traversalTracker = new PhaseTraversalTracker();
    private boolean dirtyThisTick;

    public Phase(GrimPlayer player) {
        super(player);
        oldBB = player.boundingBox;
    }

    public boolean wasDirtyLastTick() {
        return dirtyThisTick;
    }

    public void seedOldBB(@NotNull SimpleCollisionBox box) {
        pendingSeedBB.set(box.copy());
    }

    public void resetOldBB(@NotNull SimpleCollisionBox box) {
        pendingSeedBB.set(null);
        this.oldBB = box;
        this.traversalTracker.reset(player, box);
    }

    public void clearAnchor() {
        pendingSeedBB.set(null);
        this.oldBB = null;
        this.traversalTracker.clear();
    }

    public void clearTraversalState() {
        this.traversalTracker.clear();
    }

    @Override
    public void onPredictionComplete(final PredictionComplete predictionComplete) {
        dirtyThisTick = false;

        SimpleCollisionBox seeded = pendingSeedBB.getAndSet(null);
        if (seeded != null) {
            oldBB = seeded;
            traversalTracker.clear();
        }

        if (predictionComplete.getData().isTeleport()) {
            oldBB = player.boundingBox;
            traversalTracker.reset(player, player.boundingBox);
            reward();
            return;
        }

        if (player.getSetbackTeleportUtil().blockOffsets || !predictionComplete.isChecked()) {
            traversalTracker.clear();
            oldBB = player.boundingBox;
            reward();
            return;
        }

        if (oldBB == null) {
            traversalTracker.clear();
            if (player.getSetbackTeleportUtil().hasAcceptedSpawnTeleport) {
                oldBB = player.boundingBox;
                traversalTracker.reset(player, player.boundingBox);
            }
            reward();
            return;
        }

        SimpleCollisionBox newBB = player.boundingBox;
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        Collisions.getCollisionBoxes(player, newBB, boxes, false);

        PhaseTraversalTracker.Evaluation evaluation = traversalTracker.evaluate(player, oldBB, newBB, boxes);
        if (evaluation == PhaseTraversalTracker.Evaluation.CLEAN && isImpossibleCrawlEntry(oldBB)) {
            evaluation = PhaseTraversalTracker.Evaluation.VIOLATION;
        }

        if (evaluation == PhaseTraversalTracker.Evaluation.VIOLATION) {
            if (flag()) {
                dirtyThisTick = true;
                // Use >= so default setbackvl: 1 setbacks on the first flag instead of leaving the hitbox inside the wall.
                if (!isNoSetbackPermission() && violations >= getSetbackVL()) {
                    player.getSetbackTeleportUtil().executeViolationSetback();
                }
                return;
            }
        } else if (evaluation == PhaseTraversalTracker.Evaluation.DEEPENING) {
            dirtyThisTick = true;
        }

        oldBB = player.boundingBox;
        reward();
    }

    private boolean isImpossibleCrawlEntry(@NotNull SimpleCollisionBox previousBB) {
        if (player.inVehicle() || player.prePoseBoundingBox == null) return false;
        if ((player.prePose != Pose.STANDING && player.prePose != Pose.CROUCHING) || player.pose != Pose.SWIMMING) {
            return false;
        }
        if (player.wasSwimming || player.isSwimming || player.wasGliding || player.isGliding
                || player.wasTouchingWater || player.isInBed
                || player.isRiptidePose || player.riptideSpinAttackTicks >= 0
                || player.packetStateData.tryingToRiptide
                || (player.predictedVelocity != null && player.predictedVelocity.isTrident())) {
            return false;
        }
        if (!player.compensatedWorld.activePistons.isEmpty() || !player.compensatedWorld.openShulkerBoxes.isEmpty()) {
            return false;
        }

        double threshold = player.getMovementThreshold();
        if (!Collisions.isEmpty(player, previousBB.copy().expand(threshold))) {
            return false;
        }

        List<SimpleCollisionBox> preBoxes = new ArrayList<>();
        Collisions.getCollisionBoxes(player, player.prePoseBoundingBox, preBoxes, false);
        for (SimpleCollisionBox box : preBoxes) {
            if (!player.prePoseBoundingBox.isIntersected(box) || previousBB.isIntersected(box)) continue;
            if (traversalTracker.isLegacyGlitchyBlock(player, box)) continue;
            if (box.minY >= previousBB.maxY - EPS) continue;
            int bx = GrimMath.floor((box.minX + box.maxX) * 0.5);
            int by = GrimMath.floor((box.minY + box.maxY) * 0.5);
            int bz = GrimMath.floor((box.minZ + box.maxZ) * 0.5);
            if (player.compensatedWorld.wasRecentlyChangedByServer(bx, by, bz)) continue;
            return true;
        }
        return false;
    }
}
