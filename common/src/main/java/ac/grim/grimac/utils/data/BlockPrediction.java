package ac.grim.grimac.utils.data;

import com.github.retrooper.packetevents.util.Vector3i;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public final class BlockPrediction {
    private final Vector3i blockPosition;
    private List<Vector3i> forBlockUpdate;
    private int originalBlockId;
    private final double playerX;
    private final double playerY;
    private final double playerZ;
    private boolean everDifferedFromOriginal;
    private final BlockTraversalState traversal = new BlockTraversalState();

    public BlockPrediction(List<Vector3i> forBlockUpdate, int originalBlockId, double playerX, double playerY, double playerZ) {
        this(null, forBlockUpdate, originalBlockId, playerX, playerY, playerZ);
    }

    public BlockPrediction(Vector3i blockPosition, List<Vector3i> forBlockUpdate, int originalBlockId, double playerX, double playerY, double playerZ) {
        this.blockPosition = blockPosition;
        this.forBlockUpdate = forBlockUpdate;
        this.originalBlockId = originalBlockId;
        this.playerX = playerX;
        this.playerY = playerY;
        this.playerZ = playerZ;
    }
}
