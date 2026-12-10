package local.wavedog.practice;

import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class Difficulty extends JavaPlugin {
    private enum Level { easy, normal, expert }
    private NamespacedKey key;

    @Override public void onEnable() {
        key = new NamespacedKey(this, "training_level");
    }
    private Level level(Player p) {
        String saved = p.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        for (Level value : Level.values()) if (value.name().equals(saved)) return value;
        return Level.expert;
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players: /wdlevel easy|normal|expert. Default: expert.");
            return true;
        }
        if (args.length == 1) {
            if (p.hasMetadata("wavedog-duel-owner")) {
                p.sendMessage("请在两局之间切换难度。"); return true;
            }
            for (Level value : Level.values()) if (value.name().equalsIgnoreCase(args[0])) {
                p.getPersistentDataContainer().set(key, PersistentDataType.STRING, value.name());
                p.sendMessage("训练档位已保存：" + value.name()); return true;
            }
            return false;
        }
        if (args.length != 0) return false;
        p.sendMessage("当前：" + level(p).name() + "。入门每5刻调整动作，进阶每3刻；高手使用原反应。入门和进阶的近身横移、后撤修正较弱，三档伤害相同。");
        return true;
    }
    @Override public List<String> onTabComplete(CommandSender s, Command c, String l, String[] args) {
        return args.length == 1 ? List.of("easy", "normal", "expert").stream()
                .filter(v -> v.startsWith(args[0])).toList() : List.of();
    }
}
