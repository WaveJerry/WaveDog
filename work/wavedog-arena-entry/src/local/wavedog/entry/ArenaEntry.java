package local.wavedog.entry;

import java.lang.reflect.*;
import java.util.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Switch;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

/** Self-service entry only. The existing core owns readiness, setup and learning. */
public final class ArenaEntry extends JavaPlugin implements Listener {
    private static final String TAG="wavedog_arena_entry_v1";
    private static final String HITBOX="wavedog_arena_entry_button_hitbox";
    private final Map<UUID,Integer> lastPress=new HashMap<>();
    private static final int[] BOT_BUTTONS={-3,-2,-1,0,2};
    private PlayerDuels playerDuels;
    public interface Terrain {
        boolean preparePlayerDuel(Runnable start);
    }
    @Override public void onEnable(){
        getConfig().addDefault("world","world");
        getConfig().addDefault("x",992);getConfig().addDefault("y",227);getConfig().addDefault("z",1032);
        getConfig().options().copyDefaults(true);saveConfig();
        getServer().getPluginManager().registerEvents(this,this);
        Objects.requireNonNull(getCommand("wdarena")).setExecutor(this);
        playerDuels=new PlayerDuels(this);
        getServer().getPluginManager().registerEvents(playerDuels,this);
        getServer().getScheduler().runTaskTimer(this,playerDuels::tick,1,1);
        if(!getConfig().getBoolean("player-buttons-installed"))
            getServer().getScheduler().runTask(this,()->install(Bukkit.getConsoleSender()));
    }
    @Override public void onDisable(){if(playerDuels!=null)playerDuels.shutdown();}
    public boolean playerDuelInProgress(){return playerDuels!=null&&playerDuels.inProgress();}
    public String activePlayerKit(Player player){return playerDuels==null?"":playerDuels.activeKit(player);}
    public boolean activePlayerKit(String kit){return playerDuels!=null&&playerDuels.activeKit(kit);}
    private Block entry(){
        World w=Bukkit.getWorld(getConfig().getString("world","world"));
        if(w==null)throw new IllegalStateException("Arena world unavailable");
        return w.getBlockAt(getConfig().getInt("x"),getConfig().getInt("y"),getConfig().getInt("z"));
    }
    private int spacing(){return Math.max(1,getConfig().getInt("button-spacing",2));}
    private Block buttonAt(int index){return entry().getRelative(0,0,index*spacing());}
    private Block matchingButtonAt(int index){
        var button=buttonAt(index);
        return button.getWorld().getBlockAt(getConfig().getInt("player-buttons-x",1036),button.getY(),button.getZ());
    }
    private boolean enabledButton(int index){
        return switch(index){
            case -3 -> getConfig().getBoolean("sister-button");
            case -2 -> getConfig().getBoolean("brother-button");
            case 2 -> getConfig().getBoolean("father-button");
            default -> true;
        };
    }
    public Map<Block,BlockFace> arenaButtons(){
        var blocks=new LinkedHashMap<Block,BlockFace>();
        for(int index:BOT_BUTTONS)if(enabledButton(index)){
            blocks.put(buttonAt(index),BlockFace.EAST);
            if(getConfig().getBoolean("player-buttons-installed"))
                blocks.put(matchingButtonAt(index),BlockFace.WEST);
        }
        return blocks;
    }
    private boolean inArena(Player p){
        Location l=p.getLocation();
        return l.getWorld()==entry().getWorld()&&l.getX()>=991&&l.getX()<=1038
            &&l.getZ()>=991&&l.getZ()<=1038&&l.getY()>=220&&l.getY()<=230;
    }
    private void route(Player player,String sub){
        boolean son=sub.endsWith("-son"),brother=sub.endsWith("-brother"),father=sub.endsWith("-father"),sister=sub.endsWith("-sister");
        String coreName=sister?"wavedogsister":father?"wavedogfather":brother?"wavedogbrother":son?"wavedogson":"wavedog_punengbho";
        PluginCommand core=Bukkit.getPluginCommand(coreName);
        var plugin=Bukkit.getPluginManager().getPlugin(sister?"WaveDogSisterCore":father?"WaveDogFatherCore":brother?"WaveDogBrotherCore":son?"WaveDogSonCore":"PunengbhoProtocolCore");
        if(core==null||plugin==null||!plugin.isEnabled()||core.getPlugin()!=plugin){
            player.sendMessage("§cWaveDog 核心未就绪，请稍后再试。");return;
        }
        // A narrowly scoped sender forwards all feedback to the actual clicker.
        // It grants no player permission and can only request their own duel.
        CommandSender feedback=(CommandSender)Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
            new Class<?>[]{CommandSender.class},(proxy,method,args)->{
                if(method.getName().equals("hasPermission")&&args!=null&&args.length==1
                    &&args[0] instanceof String permission&&permission.equals("wavedog.control"))return true;
                try{return method.invoke(player,args);}
                catch(InvocationTargetException e){throw e.getCause();}
            });
        core.execute(feedback,coreName,sub.startsWith("duel")?new String[]{"duel",player.getName()}:new String[]{"status"});
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void press(PlayerInteractEvent e){
        if(e.getAction()!=Action.RIGHT_CLICK_BLOCK||e.getHand()!=EquipmentSlot.HAND
            ||e.getClickedBlock()==null||e.getClickedBlock().getType()!=Material.STONE_BUTTON)return;
        Block button=e.getClickedBlock();
        if(buttonIndex(button)==null)return;
        e.setUseInteractedBlock(Event.Result.DENY);e.setUseItemInHand(Event.Result.DENY);
        pressButton(e.getPlayer(),button);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void pressHitboxAt(PlayerInteractAtEntityEvent e){pressHitbox(e);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void pressHitbox(PlayerInteractEntityEvent e){
        if(e.getHand()!=EquipmentSlot.HAND||!(e.getRightClicked() instanceof Interaction hitbox)
            ||!hitbox.getScoreboardTags().contains(HITBOX))return;
        Block clicked=hitbox.getLocation().getBlock();
        if(buttonIndex(clicked)==null||clicked.getType()!=Material.STONE_BUTTON)return;
        e.setCancelled(true);pressButton(e.getPlayer(),clicked);
    }
    private Integer buttonIndex(Block clicked){
        for(int index:BOT_BUTTONS)if(enabledButton(index)){
            if(clicked.equals(buttonAt(index))||getConfig().getBoolean("player-buttons-installed")
                &&clicked.equals(matchingButtonAt(index)))return index;
        }
        return null;
    }
    private void pressButton(Player p,Block block){
        Integer index=buttonIndex(block);
        if(index==null)return;
        int now=Bukkit.getCurrentTick();
        if(p.hasMetadata("wavedog-duel-owner")){p.sendMessage("§e请先结束当前对局。");return;}
        if(now-lastPress.getOrDefault(p.getUniqueId(),-1000)<10)return;
        lastPress.put(p.getUniqueId(),now);
        animateButton(block);
        if(block.equals(matchingButtonAt(index))){
            playerDuels.toggle(p,PlayerDuels.Mode.forButton(index));
            return;
        }
        playerDuels.removeFromQueue(p);
        if(index==-3){route(p,"duel-sister");return;}
        if(index==-2){route(p,"duel-brother");return;}
        if(index==2){route(p,"duel-father");return;}
        boolean son=index==-1;
        getLogger().info("Arena duel button: "+p.getName()+"; bot="+(son?"WaveDogson":"WaveDog")+"; op="+p.isOp());route(p,son?"duel-son":"duel");
    }
    private void animateButton(Block block){
        if(block.getType()!=Material.STONE_BUTTON||!(block.getBlockData() instanceof Switch pressed)||pressed.isPowered())return;
        Switch released=(Switch)pressed.clone();
        pressed.setPowered(true);
        block.setBlockData(pressed,false);
        Location center=block.getLocation().add(.5,.5,.5);
        World world=block.getWorld();
        world.playSound(center,Sound.BLOCK_STONE_BUTTON_CLICK_ON,.3f,.6f);
        getServer().getScheduler().runTaskLater(this,()->{
            if(!block.getBlockData().equals(pressed))return;
            block.setBlockData(released,false);
            world.playSound(center,Sound.BLOCK_STONE_BUTTON_CLICK_OFF,.3f,.5f);
        },20L);
    }
    private void panel(World world,double x,double y,double z,String text){
        world.spawn(new Location(world,x,y,z),TextDisplay.class,d->{
            d.addScoreboardTag(TAG);d.setText(text);d.setBillboard(Display.Billboard.CENTER);
            d.setLineWidth(300);d.setShadowed(true);d.setPersistent(true);
        });
    }
    private void placeButton(Block button){placeButton(button,BlockFace.EAST);}
    private void placeButton(Block button,BlockFace facing){
        Block backing=button.getRelative(facing.getOppositeFace());
        if(backing.getType().isAir())backing.setType(Material.STONE,false);
        Switch data=(Switch)Bukkit.createBlockData(Material.STONE_BUTTON);
        data.setFace(Switch.Face.WALL);data.setFacing(facing);
        button.setBlockData(data,false);
        World world=button.getWorld();
        for(Interaction e:world.getEntitiesByClass(Interaction.class))if(e.getScoreboardTags().contains(HITBOX)
            &&e.getLocation().getBlock().equals(button))e.remove();
        var spawn=world.getSpawnLocation();int radius=Bukkit.getSpawnRadius();
        // Vanilla's spawn protection blocks block-use packets. The existing
        // button handler can still run from a click on this exact target.
        if(world.getEnvironment()!=World.Environment.NORMAL||radius<=0
            ||Math.max(Math.abs(button.getX()-spawn.getBlockX()),Math.abs(button.getZ()-spawn.getBlockZ()))>radius)return;
        world.spawn(button.getLocation().add(facing==BlockFace.EAST?.18:.82,.36,.5),Interaction.class,e->{
            e.addScoreboardTag(HITBOX);e.setInteractionWidth(.40f);e.setInteractionHeight(.28f);
            e.setInvulnerable(true);e.setPersistent(true);
        });
    }
    private boolean canPlaceButton(Block button,BlockFace facing){
        var backing=button.getRelative(facing.getOppositeFace()).getType();
        return (button.getType().isAir()||button.getType()==Material.STONE_BUTTON)
            &&(backing.isSolid()||backing.isAir());
    }
    private void installExtra(CommandSender sender,String bot,String key,int index,String instructions){
        var core=Bukkit.getPluginManager().getPlugin(bot+"Core");
        if(core==null||!core.isEnabled()){sender.sendMessage("§c"+bot+" 核心未加载。");return;}
        Block button=buttonAt(index);
        if(!canPlaceButton(button,BlockFace.EAST)||!canPlaceButton(matchingButtonAt(index),BlockFace.WEST)){
            sender.sendMessage("§c"+bot+" 按钮位置被占用或缺少支撑。请检查西墙。");return;
        }
        placeButton(button);
        World world=button.getWorld();
        String tag="wavedog_"+key+"_button";
        for(TextDisplay d:world.getEntitiesByClass(TextDisplay.class))if(d.getScoreboardTags().contains(tag))d.remove();
        world.spawn(button.getLocation().add(1.2,2,.5),TextDisplay.class,d->{
            d.addScoreboardTag(TAG);d.addScoreboardTag(tag);
            d.setText("§d§l对战 "+bot+(instructions.isEmpty()?"":"\n§f右键："+instructions+" · 10 秒准备"));
            d.setBillboard(Display.Billboard.CENTER);d.setLineWidth(300);d.setShadowed(true);d.setPersistent(true);
        });
        getConfig().set(key+"-button",true);saveConfig();world.save();
        installMatchingButton(index);
        sender.sendMessage("§d"+bot+" 按钮已安装在 "+button.getX()+" "+button.getY()+" "+button.getZ());
    }
    private void install(CommandSender sender){
        Block previous=entry();
        // The initial site was inside vanilla's spawn-protection=16 square,
        // which rejects non-OP interactions before the Bukkit click handler.
        // Keep server protection and move just this button to the arena wall
        // beyond that square. No player permission or protected area changes.
        if(spacing()==2&&getConfig().getInt("x")==992&&getConfig().getInt("z")==1014){
            getConfig().set("z",1032);saveConfig();
        }
        if(getConfig().getInt("y")==222){getConfig().set("y",227);saveConfig();}
        Block button=entry();World world=button.getWorld();
        for(int index:BOT_BUTTONS)if(enabledButton(index)){
            Block at=buttonAt(index);
            if(!canPlaceButton(at,BlockFace.EAST)||!canPlaceButton(matchingButtonAt(index),BlockFace.WEST)){
                sender.sendMessage("§c按钮位置被占用，检查该列东西两面墙。Z="+at.getZ());return;
            }
        }
        Block kit=buttonAt(1),son=buttonAt(-1);
        if(!previous.equals(button))for(int dz:new int[]{-4,-2,0,2,4}){
            Block old=previous.getRelative(0,0,dz);if(old.getType()==Material.STONE_BUTTON)old.setType(Material.AIR,false);
        }
        if(spacing()!=2&&button.getX()==992&&button.getY()==227)for(int z:new int[]{1028,1030,1032,1034,1036}){
            Block old=world.getBlockAt(992,227,z);
            if(buttonIndex(old)==null&&old.getType()==Material.STONE_BUTTON)old.setType(Material.AIR,false);
        }
        if(spacing()==7&&button.getX()==992&&button.getY()==227&&button.getZ()==1014)
            for(int z:new int[]{994,1004,1024,1034}){
                Block old=world.getBlockAt(992,227,z);
                if(old.getType()==Material.STONE_BUTTON)old.setType(Material.AIR,false);
            }
        for(Interaction e:world.getEntitiesByClass(Interaction.class))if(e.getScoreboardTags().contains(HITBOX))e.remove();
        if(kit.getType()==Material.STONE_BUTTON)kit.setType(Material.AIR,false);
        placeButton(button);placeButton(son);
        int removed=0;
        for(TextDisplay d:world.getEntitiesByClass(TextDisplay.class)){
            Location l=d.getLocation();
            if(l.getX()<990||l.getX()>1039||l.getZ()<990||l.getZ()>1039||l.getY()<220||l.getY()>235)continue;
            String text=d.getText();
            if(d.getScoreboardTags().contains(TAG)||d.getScoreboardTags().contains("wavedog_pvp_guide_20261113")
                ||text.contains("/pvpai")||text.contains("/selfplay")||text.contains("/wavedog")||text.contains("/qwen")){
                d.remove();removed++;
            }
        }
        panel(world,button.getX()+1.2,button.getY()+2,button.getZ()+.5,"§b§l对战 WaveDog\n§f右键：进入下方竞技场对战\n§7盾斧 Kit · 10 秒玻璃罩准备");
        panel(world,son.getX()+1.2,son.getY()+2,son.getZ()+.5,"§e§l对战 WaveDogSon · UHC\n§f右键：双方初始化 UHC Kit 并入场\n§7记录保存后开放 · 10 秒玻璃罩准备");
        if(getConfig().getBoolean("brother-button"))installExtra(sender,"WaveDogBrother","brother",-2,"剑斗 Kit");
        if(getConfig().getBoolean("father-button"))installExtra(sender,"WaveDogFather","father",2,"");
        if(getConfig().getBoolean("sister-button"))installExtra(sender,"WaveDogSister","sister",-3,"重锤与风弹 Kit");
        installMatchingButton(0);installMatchingButton(-1);
        getConfig().set("player-buttons-installed",true);saveConfig();
        world.save();sender.sendMessage("§b西墙挑战机器人，东墙同列匹配真人。");
    }
    private void installMatchingButton(int index){
        Block button=matchingButtonAt(index);
        placeButton(button,BlockFace.WEST);
        var world=button.getWorld();
        String tag="wavedog_player_button_"+index;
        for(TextDisplay display:world.getEntitiesByClass(TextDisplay.class))
            if(display.getScoreboardTags().contains(tag))display.remove();
        world.spawn(button.getLocation().add(-.7,2,.5),TextDisplay.class,display->{
            display.addScoreboardTag(TAG);display.addScoreboardTag(tag);
            display.setText("§a§l真人对决 · "+PlayerDuels.Mode.forButton(index).title+"\n§f右键排队 · 再按取消");
            display.setBillboard(Display.Billboard.CENTER);display.setLineWidth(300);
            display.setShadowed(true);display.setPersistent(true);
        });
    }
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args){
        String sub=args.length==1?args[0].toLowerCase(Locale.ROOT):"help";
        if(sub.equals("returnpoint")){
            if(!sender.isOp()&&!(sender instanceof ConsoleCommandSender))return true;
            // Also apply an explicit administrator edit of the pinned point.
            reloadConfig();
            // Pin ONCE. Subsequent /setworldspawn changes must not move the
            // duel lobby; both referees read this shared in-memory config.
            if(!getConfig().isConfigurationSection("duel-return")){
                World world=Bukkit.getWorld(getConfig().getString("world","world"));
                if(world==null){sender.sendMessage("§c竞技场世界未加载。");return true;}
                Location at=world.getSpawnLocation();
                getConfig().set("duel-return.world",world.getName());
                getConfig().set("duel-return.x",at.getBlockX()+.5);
                getConfig().set("duel-return.y",at.getY());
                getConfig().set("duel-return.z",at.getBlockZ()+.5);
                getConfig().set("duel-return.yaw",at.getYaw());getConfig().set("duel-return.pitch",0);
                saveConfig();
            }
            sender.sendMessage("Fixed duel return: "+getConfig().getConfigurationSection("duel-return").getValues(false));
            return true;
        }
        if(sub.equals("install")){
            if(sender.isOp()||sender instanceof ConsoleCommandSender)install(sender);
            else sender.sendMessage("§c仅管理员可安装入口。");return true;
        }
        if(sub.equals("install-brother")){
            if(sender.isOp()||sender instanceof ConsoleCommandSender)installExtra(sender,"WaveDogBrother","brother",-2,"剑斗 Kit");
            else sender.sendMessage("§c仅管理员可安装入口。");return true;
        }
        if(sub.equals("install-father")){
            if(sender.isOp()||sender instanceof ConsoleCommandSender)installExtra(sender,"WaveDogFather","father",2,"");
            else sender.sendMessage("§c仅管理员可安装入口。");return true;
        }
        if(sub.equals("install-sister")){
            if(sender.isOp()||sender instanceof ConsoleCommandSender){
                int oldSpacing=spacing();boolean oldSister=getConfig().getBoolean("sister-button");
                getConfig().set("button-spacing",7);getConfig().set("sister-button",true);
                try{install(sender);}catch(RuntimeException error){
                    getConfig().set("button-spacing",oldSpacing);getConfig().set("sister-button",oldSister);throw error;
                }
            }
            else sender.sendMessage("§c仅管理员可安装入口。");return true;
        }
        if(!(sender instanceof Player p)){sender.sendMessage("/wdarena install；玩家可用 /wdarena join | status");return true;}
        if(sub.equals("status")){route(p,"status");return true;}
        if(sub.equals("join")){
            if(!p.hasPermission("wavedog.control")){p.sendMessage("§e对战指令仅限管理员。所有玩家请右键场内西南墙上的开战按钮。");return true;}
            if(!inArena(p)){p.sendMessage("§e请进入主竞技场，或右键场内西墙的开战按钮。");return true;}
            route(p,"duel");return true;
        }
        p.sendMessage("§b右键主竞技场西墙石按钮，或 /wdarena join；/wdarena status 查看状态。");return true;
    }
}
