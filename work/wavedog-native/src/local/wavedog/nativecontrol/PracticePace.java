package local.wavedog.nativecontrol;

import java.util.Objects;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/** One per actor; probes and policy evaluation still run between motor updates. */
final class PracticePace {
    private static final NamespacedKey KEY = Objects.requireNonNull(
            NamespacedKey.fromString("wavedogdifficulty:training_level"));
    private String match;
    private int nextTick;
    private int interval;
    private double correction;

    void begin(String currentMatch, Player opponent, int tick) {
        if (Objects.equals(currentMatch, match)) return;
        match = currentMatch;
        String level = opponent.hasMetadata("wavedog-native-player") ? null :
                opponent.getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        interval = "easy".equals(level) ? 5 : "normal".equals(level) ? 3 : 0;
        correction = interval == 5 ? 0.55 : interval == 3 ? 0.80 : 1;
        nextTick = tick + interval;
    }

    boolean ready(int tick) {
        if (interval == 0) return true;
        if (tick < nextTick) return false;
        nextTick = tick + interval;
        return true;
    }

    int interval() { return interval; }

    // Preserve closing speed. Reduce lateral and retreat corrections near the opponent.
    void adjustSpacing(NativeControl.Actor actor, Player opponent) {
        if (interval == 0) return;
        Player bot = actor.player();
        if (!bot.isOnGround() || NativeControl.reach(bot, opponent) > 5) return;
        var pos = bot.getLocation();
        var target = opponent.getLocation();
        double dx = target.getX() - pos.getX(), dz = target.getZ() - pos.getZ();
        double length = Math.hypot(dx, dz);
        if (length < 0.001) return;
        double yaw = Math.toRadians(pos.getYaw());
        double forwardAxis = (-Math.sin(yaw)*dx + Math.cos(yaw)*dz)/length;
        double leftAxis = (Math.cos(yaw)*dx + Math.sin(yaw)*dz)/length;
        var handle = actor.handle;
        double closing = Math.max(0, handle.zza*forwardAxis + handle.xxa*leftAxis);
        handle.zza = (float)(handle.zza*correction + closing*forwardAxis*(1-correction));
        handle.xxa = (float)(handle.xxa*correction + closing*leftAxis*(1-correction));
    }
}
