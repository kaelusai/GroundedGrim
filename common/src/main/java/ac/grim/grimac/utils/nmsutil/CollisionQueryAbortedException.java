package ac.grim.grimac.utils.nmsutil;

public final class CollisionQueryAbortedException extends IllegalStateException {
    private final boolean disconnected;

    public CollisionQueryAbortedException(String message, boolean disconnected) {
        super(message);
        this.disconnected = disconnected;
    }

    public boolean isDisconnected() {
        return disconnected;
    }
}
