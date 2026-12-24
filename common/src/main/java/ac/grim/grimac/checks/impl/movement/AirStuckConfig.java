package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.utils.math.GrimMath;

record AirStuckConfig(
        boolean enabled,
        int maxMs,
        int flagCooldownMs,
        int stepIntervalMs,
        double maxStepBlocks,
        boolean allowVoidDescent,
        boolean requireInboundProof,
        double minTps,
        int maxPing,
        int socketFreezeMs,
        int moveCreditMs,
        boolean debug
) {
    static final AirStuckConfig DEFAULT = new AirStuckConfig(
            true, 2000, 3000, 1000, 12.0, true, true, 17.5, 1000, -1, 100, false);

    static AirStuckConfig load(ConfigManager config) {
        boolean enabled = config.getBooleanElse("AirStuck.enabled", true);
        int maxMs = Math.max(5, config.getIntElse("AirStuck.max-ticks", 40)) * 50;
        int flagCooldownMs = Math.max(1, config.getIntElse("AirStuck.flag-cooldown-ticks", 60)) * 50;
        int stepIntervalMs = Math.max(5, config.getIntElse("AirStuck.step-interval-ticks", 20)) * 50;
        double maxStepBlocks = GrimMath.clamp(config.getDoubleElse("AirStuck.max-step-blocks", 12.0), 1.0, 64.0);
        boolean allowVoidDescent = config.getBooleanElse("AirStuck.allow-void-descent", true);
        boolean requireInboundProof = config.getBooleanElse("AirStuck.require-inbound-proof", true);
        double minTps = GrimMath.clamp(config.getDoubleElse("AirStuck.min-tps", 17.5), 0.0, 20.0);
        int maxPing = config.getIntElse("AirStuck.max-ping", 1000);
        int freezeTicks = config.getIntElse("AirStuck.socket-freeze-ticks", -1);
        int socketFreezeMs = freezeTicks <= 0 ? -1 : Math.max(20, freezeTicks) * 50;
        int moveCreditMs = Math.max(0, Math.min(500, config.getIntElse("AirStuck.move-credit-ms", 100)));
        boolean debug = config.getBooleanElse("AirStuck.debug", false);
        return new AirStuckConfig(enabled, maxMs, flagCooldownMs, stepIntervalMs, maxStepBlocks,
                allowVoidDescent, requireInboundProof, minTps, maxPing, socketFreezeMs, moveCreditMs, debug);
    }
}
