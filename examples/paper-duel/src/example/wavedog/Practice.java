package example.wavedog;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class Practice extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("请在游戏中输入 /practiceaxe。");
            return true;
        }
        PluginCommand duel = Bukkit.getPluginCommand("wavedogcommand:wavedog");
        if (duel == null || !duel.getPlugin().isEnabled()) {
            player.sendMessage("请检查 WaveDogCommand 是否已启用。");
            return true;
        }
        // 由原插件检查玩家权限、生存状态、核心和对局条件。
        duel.execute(player, "wavedog", new String[] {"duel", player.getName()});
        return true;
    }
}
