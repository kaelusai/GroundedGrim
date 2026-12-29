package ac.grim.grimac.checks.impl.misc;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.Check;
import ac.grim.grimac.checks.CheckData;
import ac.grim.grimac.checks.type.PacketReceiveListener;
import ac.grim.grimac.checks.type.PacketSendListener;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.LogUtil;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

@CheckData(name = "PacketLogger", configName = "PacketLogger", decay = 0, setback = -1)
public class PacketLogger extends Check implements PacketReceiveListener, PacketSendListener {

    public enum Filter { MOVEMENT, COMBAT, ABILITIES, ALL }
    public enum Side { C2S, S2C, BOTH }

    private static final Set<PacketTypeCommon> MOVEMENT_PACKETS = Set.of(
            PacketType.Play.Client.PLAYER_POSITION,
            PacketType.Play.Client.PLAYER_ROTATION,
            PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION,
            PacketType.Play.Client.PLAYER_FLYING
    );
    private static final Set<PacketTypeCommon> COMBAT_PACKETS = Set.of(
            PacketType.Play.Client.INTERACT_ENTITY,
            PacketType.Play.Client.ANIMATION
    );
    private static final Set<PacketTypeCommon> ABILITIES_C2S = Set.of(
            PacketType.Play.Client.PLAYER_ABILITIES,
            PacketType.Play.Client.ENTITY_ACTION
    );
    private static final Set<PacketTypeCommon> ABILITIES_S2C = Set.of(
            PacketType.Play.Server.PLAYER_ABILITIES
    );
    private static final DateTimeFormatter FILE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private volatile boolean active;
    private volatile Filter filter = Filter.ALL;
    private volatile Side side = Side.BOTH;
    private volatile int timeoutSeconds;
    private volatile long startTime;
    private volatile int sessionId;
    private final AtomicInteger tickCounter = new AtomicInteger();
    private BufferedWriter writer;

    public PacketLogger(GrimPlayer player) {
        super(player);
    }

    public boolean isActive() { return active; }
    public Filter getFilter() { return filter; }
    public Side getSide() { return side; }
    public int getTimeoutSeconds() { return timeoutSeconds; }
    public void setFilter(Filter f) { this.filter = f; }
    public void setSide(Side s) { this.side = s; }
    public void setTimeoutSeconds(int s) { this.timeoutSeconds = s; }

    public synchronized boolean start() {
        if (active) return false;
        BufferedWriter bw = null;
        try {
            File dir = new File(GrimAPI.INSTANCE.getGrimPlugin().getDataFolder(), "logs" + File.separator + "packets");
            dir.mkdirs();
            String name = player.user.getProfile().getName() + "_" + LocalDateTime.now().format(FILE_FMT) + ".csv";
            bw = new BufferedWriter(new FileWriter(new File(dir, name)));
            bw.write("tick,timestamp,direction,packet_type,data");
            bw.newLine();
            writer = bw;
            tickCounter.set(0);
            startTime = System.currentTimeMillis();
            sessionId++;
            active = true;
            return true;
        } catch (IOException e) {
            if (bw != null) {
                try { bw.close(); } catch (IOException ignored) {}
            }
            LogUtil.error("Failed to start packet logger for " + player.user.getProfile().getName(), e);
            return false;
        }
    }

    public synchronized void stop() {
        if (!active) return;
        active = false;
        if (writer != null) {
            try { writer.flush(); writer.close(); } catch (IOException ignored) {}
            writer = null;
        }
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (!active) return;
        int sid = sessionId;
        if (side == Side.S2C || checkTimeout(sid)) return;

        PacketTypeCommon type = event.getPacketType();
        if (!matches(type, true)) return;
        if (WrapperPlayClientPlayerFlying.isFlying(type)) tickCounter.incrementAndGet();

        write(sid, "C2S", type.getName(), appendCancelled(PacketDataExtractor.extractC2S(event), event.isCancelled()));
    }

    public void onCancelledPacketReceive(PacketReceiveEvent event) {
        if (!active) return;
        int sid = sessionId;
        if (side == Side.S2C || checkTimeout(sid)) return;

        PacketTypeCommon type = event.getPacketType();
        if (!matches(type, true)) return;
        if (WrapperPlayClientPlayerFlying.isFlying(type)) tickCounter.incrementAndGet();

        write(sid, "C2S", type.getName(), appendCancelled(PacketDataExtractor.extractC2S(event), true));
    }

    public void logSilentSetback(double x, double y, double z, int flagsMask, int teleportId) {
        if (!active) return;
        int sid = sessionId;
        if (side == Side.C2S || checkTimeout(sid)) return;
        if (!matches(PacketType.Play.Server.PLAYER_POSITION_AND_LOOK, false)) return;

        write(sid, "S2C", PacketType.Play.Server.PLAYER_POSITION_AND_LOOK.getName(),
                PacketDataExtractor.formatSilentSetback(x, y, z, flagsMask, teleportId));
    }

    private static String appendCancelled(String data, boolean cancelled) {
        if (!cancelled) return data;
        return data.isEmpty() ? "cancelled=true" : data + " cancelled=true";
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (!active) return;
        int sid = sessionId;
        if (side == Side.C2S || checkTimeout(sid)) return;

        PacketTypeCommon type = event.getPacketType();
        if (!matches(type, false)) return;

        write(sid, "S2C", type.getName(), PacketDataExtractor.extractS2C(event));
    }

    private synchronized void write(int expectedSession, String dir, String packet, String data) {
        if (writer == null || !active || sessionId != expectedSession) return;
        try {
            long ts = System.currentTimeMillis() - startTime;
            writer.write(tickCounter.get() + "," + ts + "," + dir + "," + packet + ",\"" + data.replace("\"", "\"\"") + "\"");
            writer.newLine();
        } catch (IOException e) {
            LogUtil.error("PacketLogger write error", e);
            stop();
        }
    }

    private boolean matches(PacketTypeCommon type, boolean c2s) {
        Filter current = filter;
        if (current == Filter.ALL) return true;
        return switch (current) {
            case MOVEMENT -> MOVEMENT_PACKETS.contains(type);
            case COMBAT -> COMBAT_PACKETS.contains(type);
            case ABILITIES -> c2s ? ABILITIES_C2S.contains(type) : ABILITIES_S2C.contains(type);
            default -> true;
        };
    }

    private boolean checkTimeout(int expectedSession) {
        int timeout = timeoutSeconds;
        if (timeout > 0 && System.currentTimeMillis() - startTime > timeout * 1000L) {
            synchronized (this) {
                if (active && sessionId == expectedSession) {
                    stop();
                }
            }
            return true;
        }
        return false;
    }
}
