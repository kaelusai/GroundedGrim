package ac.grim.grimac.utils.data;

import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class BlockTraversalState {
    private static final double EPS = SimpleCollisionBox.COLLISION_EPSILON;
    private static final double CENTER_SIDE_MARGIN = 0.05;

    private boolean entered;
    private boolean crossedThrough;
    private boolean insideNow;
    private int entrySideX;
    private int entrySideY;
    private int entrySideZ;
    private double boxMinX;
    private double boxMinY;
    private double boxMinZ;
    private double boxMaxX;
    private double boxMaxY;
    private double boxMaxZ;

    public boolean isEntered() {
        return entered;
    }

    public boolean isCrossedThrough() {
        return crossedThrough;
    }

    public void step(@NotNull SimpleCollisionBox prevBB, @NotNull SimpleCollisionBox currBB,
                     @NotNull List<SimpleCollisionBox> solidBoxes) {
        if (crossedThrough || solidBoxes.isEmpty()) return;

        SimpleCollisionBox intersected = findIntersectingBox(currBB, solidBoxes);
        if (intersected != null) {
            if (!insideNow) {
                recordEntry(prevBB, intersected);
            }
            return;
        }

        if (insideNow) {
            if (exitedOppositeSide(prevBB, currBB)) {
                crossedThrough = true;
            }
            insideNow = false;
            return;
        }

        for (SimpleCollisionBox box : solidBoxes) {
            if (tunneledThroughInSingleTick(prevBB, currBB, box)) {
                recordBoxBounds(box);
                entered = true;
                crossedThrough = true;
                return;
            }
        }
    }

    public boolean isBlockedBy(@NotNull List<SimpleCollisionBox> serverBoxes) {
        if (!entered || serverBoxes.isEmpty()) return false;
        // Probe the center of the originally blocked box so an open door or unrelated arm does not trigger a resync.
        double cx = (boxMinX + boxMaxX) * 0.5;
        double cy = (boxMinY + boxMaxY) * 0.5;
        double cz = (boxMinZ + boxMaxZ) * 0.5;
        for (SimpleCollisionBox box : serverBoxes) {
            if (cx >= box.minX - EPS && cx <= box.maxX + EPS
                    && cy >= box.minY - EPS && cy <= box.maxY + EPS
                    && cz >= box.minZ - EPS && cz <= box.maxZ + EPS) {
                return true;
            }
        }
        return false;
    }

    private static SimpleCollisionBox findIntersectingBox(@NotNull SimpleCollisionBox currBB,
                                                          @NotNull List<SimpleCollisionBox> boxes) {
        for (SimpleCollisionBox box : boxes) {
            if (currBB.isIntersected(box)) {
                return box;
            }
        }
        return null;
    }

    private void recordEntry(@NotNull SimpleCollisionBox prevBB, @NotNull SimpleCollisionBox box) {
        recordBoxBounds(box);
        entrySideX = sideRelativeTo(prevBB.minX, prevBB.maxX, box.minX, box.maxX);
        entrySideY = sideRelativeTo(prevBB.minY, prevBB.maxY, box.minY, box.maxY);
        entrySideZ = sideRelativeTo(prevBB.minZ, prevBB.maxZ, box.minZ, box.maxZ);

        if (entrySideX == 0 && entrySideY == 0 && entrySideZ == 0) {
            entrySideX = centerSide((prevBB.minX + prevBB.maxX) * 0.5, (box.minX + box.maxX) * 0.5);
            entrySideY = centerSide((prevBB.minY + prevBB.maxY) * 0.5, (box.minY + box.maxY) * 0.5);
            entrySideZ = centerSide((prevBB.minZ + prevBB.maxZ) * 0.5, (box.minZ + box.maxZ) * 0.5);
        }

        entered = true;
        insideNow = true;
    }

    private void recordBoxBounds(@NotNull SimpleCollisionBox box) {
        boxMinX = box.minX;
        boxMinY = box.minY;
        boxMinZ = box.minZ;
        boxMaxX = box.maxX;
        boxMaxY = box.maxY;
        boxMaxZ = box.maxZ;
    }

    private boolean exitedOppositeSide(@NotNull SimpleCollisionBox prevBB, @NotNull SimpleCollisionBox currBB) {
        if (entrySideX < 0 && currBB.minX >= boxMaxX - EPS) {
            double t = crossingFraction(prevBB.minX, currBB.minX, boxMaxX);
            if (overlapsAtFraction(prevBB.minY, prevBB.maxY, currBB.minY, currBB.maxY, t, boxMinY, boxMaxY)
                    && overlapsAtFraction(prevBB.minZ, prevBB.maxZ, currBB.minZ, currBB.maxZ, t, boxMinZ, boxMaxZ)) {
                return true;
            }
        } else if (entrySideX > 0 && currBB.maxX <= boxMinX + EPS) {
            double t = crossingFraction(prevBB.maxX, currBB.maxX, boxMinX);
            if (overlapsAtFraction(prevBB.minY, prevBB.maxY, currBB.minY, currBB.maxY, t, boxMinY, boxMaxY)
                    && overlapsAtFraction(prevBB.minZ, prevBB.maxZ, currBB.minZ, currBB.maxZ, t, boxMinZ, boxMaxZ)) {
                return true;
            }
        }

        if (entrySideZ < 0 && currBB.minZ >= boxMaxZ - EPS) {
            double t = crossingFraction(prevBB.minZ, currBB.minZ, boxMaxZ);
            if (overlapsAtFraction(prevBB.minY, prevBB.maxY, currBB.minY, currBB.maxY, t, boxMinY, boxMaxY)
                    && overlapsAtFraction(prevBB.minX, prevBB.maxX, currBB.minX, currBB.maxX, t, boxMinX, boxMaxX)) {
                return true;
            }
        } else if (entrySideZ > 0 && currBB.maxZ <= boxMinZ + EPS) {
            double t = crossingFraction(prevBB.maxZ, currBB.maxZ, boxMinZ);
            if (overlapsAtFraction(prevBB.minY, prevBB.maxY, currBB.minY, currBB.maxY, t, boxMinY, boxMaxY)
                    && overlapsAtFraction(prevBB.minX, prevBB.maxX, currBB.minX, currBB.maxX, t, boxMinX, boxMaxX)) {
                return true;
            }
        }

        if (entrySideY < 0 && currBB.minY >= boxMaxY - EPS) {
            double t = crossingFraction(prevBB.minY, currBB.minY, boxMaxY);
            if (overlapsAtFraction(prevBB.minX, prevBB.maxX, currBB.minX, currBB.maxX, t, boxMinX, boxMaxX)
                    && overlapsAtFraction(prevBB.minZ, prevBB.maxZ, currBB.minZ, currBB.maxZ, t, boxMinZ, boxMaxZ)) {
                return true;
            }
        } else if (entrySideY > 0 && currBB.maxY <= boxMinY + EPS) {
            double t = crossingFraction(prevBB.maxY, currBB.maxY, boxMinY);
            if (overlapsAtFraction(prevBB.minX, prevBB.maxX, currBB.minX, currBB.maxX, t, boxMinX, boxMaxX)
                    && overlapsAtFraction(prevBB.minZ, prevBB.maxZ, currBB.minZ, currBB.maxZ, t, boxMinZ, boxMaxZ)) {
                return true;
            }
        }

        return false;
    }

    private static boolean tunneledThroughInSingleTick(@NotNull SimpleCollisionBox prevBB,
                                                       @NotNull SimpleCollisionBox currBB,
                                                       @NotNull SimpleCollisionBox box) {
        if (!sweptIntersectsBox(prevBB, currBB, box)) return false;

        int startX = sideRelativeTo(prevBB.minX, prevBB.maxX, box.minX, box.maxX);
        int endX = sideRelativeTo(currBB.minX, currBB.maxX, box.minX, box.maxX);
        if (startX != 0 && startX == -endX) return true;

        int startZ = sideRelativeTo(prevBB.minZ, prevBB.maxZ, box.minZ, box.maxZ);
        int endZ = sideRelativeTo(currBB.minZ, currBB.maxZ, box.minZ, box.maxZ);
        if (startZ != 0 && startZ == -endZ) return true;

        int startY = sideRelativeTo(prevBB.minY, prevBB.maxY, box.minY, box.maxY);
        int endY = sideRelativeTo(currBB.minY, currBB.maxY, box.minY, box.maxY);
        return startY != 0 && startY == -endY;
    }

    private static boolean sweptIntersectsBox(@NotNull SimpleCollisionBox prevBB,
                                              @NotNull SimpleCollisionBox currBB,
                                              @NotNull SimpleCollisionBox box) {
        double halfX = Math.min(prevBB.maxX - prevBB.minX, currBB.maxX - currBB.minX) * 0.5;
        double halfY = Math.min(prevBB.maxY - prevBB.minY, currBB.maxY - currBB.minY) * 0.5;
        double halfZ = Math.min(prevBB.maxZ - prevBB.minZ, currBB.maxZ - currBB.minZ) * 0.5;

        double x0 = (prevBB.minX + prevBB.maxX) * 0.5;
        double y0 = (prevBB.minY + prevBB.maxY) * 0.5;
        double z0 = (prevBB.minZ + prevBB.maxZ) * 0.5;
        double dx = (currBB.minX + currBB.maxX) * 0.5 - x0;
        double dy = (currBB.minY + currBB.maxY) * 0.5 - y0;
        double dz = (currBB.minZ + currBB.maxZ) * 0.5 - z0;

        double tMin = 0.0;
        double tMax = 1.0;

        double[] rangeX = slabRange(x0, dx, box.minX - halfX + EPS, box.maxX + halfX - EPS);
        if (rangeX == null) return false;
        tMin = Math.max(tMin, rangeX[0]);
        tMax = Math.min(tMax, rangeX[1]);
        if (tMin >= tMax) return false;

        double[] rangeY = slabRange(y0, dy, box.minY - halfY + EPS, box.maxY + halfY - EPS);
        if (rangeY == null) return false;
        tMin = Math.max(tMin, rangeY[0]);
        tMax = Math.min(tMax, rangeY[1]);
        if (tMin >= tMax) return false;

        double[] rangeZ = slabRange(z0, dz, box.minZ - halfZ + EPS, box.maxZ + halfZ - EPS);
        if (rangeZ == null) return false;
        tMin = Math.max(tMin, rangeZ[0]);
        tMax = Math.min(tMax, rangeZ[1]);
        return tMin < tMax;
    }

    private static double[] slabRange(double origin, double delta, double min, double max) {
        if (Math.abs(delta) < 1e-12) {
            return (origin > min && origin < max) ? new double[]{0.0, 1.0} : null;
        }
        double inv = 1.0 / delta;
        double t1 = (min - origin) * inv;
        double t2 = (max - origin) * inv;
        return t1 <= t2 ? new double[]{t1, t2} : new double[]{t2, t1};
    }

    private static int sideRelativeTo(double min, double max, double boxMin, double boxMax) {
        if (max <= boxMin + EPS) return -1;
        if (min >= boxMax - EPS) return 1;
        return 0;
    }

    private static int centerSide(double center, double boxCenter) {
        if (center < boxCenter - CENTER_SIDE_MARGIN) return -1;
        if (center > boxCenter + CENTER_SIDE_MARGIN) return 1;
        return 0;
    }

    private static double crossingFraction(double start, double end, double plane) {
        double delta = end - start;
        if (Math.abs(delta) < 1e-12) return 1.0;
        double t = (plane - start) / delta;
        return Math.max(0.0, Math.min(1.0, t));
    }

    private static boolean overlapsAtFraction(double prevMin, double prevMax,
                                              double currMin, double currMax,
                                              double t, double boxMin, double boxMax) {
        double min = prevMin + (currMin - prevMin) * t;
        double max = prevMax + (currMax - prevMax) * t;
        return max > boxMin + EPS && min < boxMax - EPS;
    }
}
