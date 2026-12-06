package local.wavedog.arenaguard;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import local.wavedog.entry.ArenaEntry;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Switch;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.ServicePriority;

/** Arena maintenance only; never alters combat inputs, kits or player damage. */
public final class ArenaGuard extends JavaPlugin implements Listener, CommandExecutor {
    private static final int X0=990,X1=1038,Y0=219,Y1=240,Z0=990,Z1=1038;
    private static final int NX=X1-X0+1,NY=Y1-Y0+1,NZ=Z1-Z0+1,COUNT=NX*NY*NZ;
    private static final String MAGIC="WaveDogArenaGuard-v1";
    private static final String BUTTON_HITBOX="wavedog_arena_entry_button_hitbox";
    private World world;
    private BlockData[] baseline;
    private final Map<PluginCommand,CommandExecutor> originals=new LinkedHashMap<>();
    private final Map<PluginCommand,CommandExecutor> wrappers=new LinkedHashMap<>();
    private boolean enabled,initializing,cleaning,failed;
    private int scan,changed,removed,rounds,lastCycleTick;
    private boolean wasFighting;
    private ArenaEntry entry;
    private String lastReason="startup";

    @Override public void onEnable(){
        getConfig().addDefault("enabled",true);
        getConfig().options().copyDefaults(true);saveConfig();
        enabled=getConfig().getBoolean("enabled",true);
        world=Objects.requireNonNull(Bukkit.getWorld("world"),"Main arena world missing");
        entry=(ArenaEntry)Bukkit.getPluginManager().getPlugin("WaveDogArenaEntry");
        Bukkit.getServicesManager().register(ArenaEntry.Terrain.class,this::preparePlayerDuel,this,ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(this,this);
        Objects.requireNonNull(getCommand("wdarenaguard")).setExecutor(this);
        try {load();}catch(Exception error){failed=true;getLogger().severe("Baseline read failed: "+error);}
        wrap("wavedog_punengbho");wrap("wavedogson");
        if(Bukkit.getPluginCommand("wavedogbrother")!=null)wrap("wavedogbrother");
        if(Bukkit.getPluginCommand("wavedogfather")!=null)wrap("wavedogfather");
        if(Bukkit.getPluginCommand("wavedogsister")!=null)wrap("wavedogsister");
        getServer().getScheduler().runTaskTimer(this,this::tick,1,1);
        getLogger().info("Arena terrain preservation="+enabled+"; bounded maintenance, both duel controllers");
    }
    @Override public void onDisable(){
        Bukkit.getServicesManager().unregisterAll(this);
        for(var entry:originals.entrySet())if(entry.getKey().getExecutor()==wrappers.get(entry.getKey()))entry.getKey().setExecutor(entry.getValue());
    }
    private boolean preparePlayerDuel(Runnable start){
        if(failed||initializing||cleaning||fighting())return false;
        if(!enabled){Bukkit.getScheduler().runTask(this,start);return true;}
        clean("before:player-duel",start);
        return true;
    }
    private boolean inside(Location l){
        return l.getWorld()==world&&l.getX()>=X0&&l.getX()<X1+1&&l.getY()>=Y0&&l.getY()<Y1+1&&l.getZ()>=Z0&&l.getZ()<Z1+1;
    }
    private Block block(int i){
        int y=i%NY,q=i/NY,z=q%NZ,x=q/NZ;
        return world.getBlockAt(X0+x,Y0+y,Z0+z);
    }
    private BlockData cleanBaseline(Block b){
        // Floor block Y=220; the ceiling is exactly five block levels above.
        if(b.getX()>=992&&b.getX()<=1036&&b.getZ()>=992&&b.getZ()<=1036&&b.getY()==225)
            return Material.BARRIER.createBlockData();
        // The arena's established design is an open floor. Do not freeze
        // existing player obstacles or referee preparation cages as terrain.
        if(b.getX()>=992&&b.getX()<=1036&&b.getZ()>=992&&b.getZ()<=1036&&b.getY()>=221)
            return Material.AIR.createBlockData();
        if(b.getY()==219)return Material.BEDROCK.createBlockData();
        if(b.getY()==220&&b.getType().isAir())return floor(b.getX(),b.getZ()).createBlockData();
        return b.getBlockData();
    }
    private Material floor(int x,int z){
        if(x>=1013&&x<=1015&&z>=1013&&z<=1015)return Material.YELLOW_TERRACOTTA;
        if(x>=1012&&x<=1016&&z>=1012&&z<=1016)return Material.RED_TERRACOTTA;
        if(x>=1008&&x<=1020&&z>=1008&&z<=1020&&(x==1008||x==1020||z==1008||z==1020))return Material.POLISHED_BLACKSTONE;
        if(x>=1000&&x<=1028&&z>=1000&&z<=1028&&(x==1000||x==1028||z==1000||z==1028))return Material.CUT_SANDSTONE;
        if(x>=992&&x<=1036&&z>=992&&z<=1036&&(x==992||x==1036||z==992||z==1036))return Material.POLISHED_DEEPSLATE;
        return Material.SMOOTH_SANDSTONE;
    }
    private void load()throws IOException{
        Path file=getDataFolder().toPath().resolve("terrain.dat.gz");
        if(!Files.exists(file)){initializing=true;baseline=new BlockData[COUNT];return;}
        try(var in=new DataInputStream(new GZIPInputStream(Files.newInputStream(file)))){
            if(!MAGIC.equals(in.readUTF())||in.readInt()!=COUNT)throw new IOException("Unknown arena baseline");
            int n=in.readInt();if(n<1||n>COUNT)throw new IOException("Invalid palette");
            BlockData[] palette=new BlockData[n];for(int i=0;i<n;i++)palette[i]=Bukkit.createBlockData(in.readUTF());
            baseline=new BlockData[COUNT];
            for(int i=0;i<COUNT;i++){int p=in.readInt();if(p<0||p>=n)throw new IOException("Invalid block palette index");baseline[i]=palette[p];}
        }
        removeOldBaselineButtons();
    }
    private void removeOldBaselineButtons(){
        for(int y:new int[]{222,227})for(int z:new int[]{1030,1032,1034}){
            int i=((992-X0)*NZ+z-Z0)*NY+y-Y0;
            if(baseline[i].getMaterial()==Material.STONE_BUTTON)baseline[i]=Material.AIR.createBlockData();
        }
    }
    private void save(){
        // Bukkit states are serialized on the main thread. Compression and
        // disk writes use the scheduler's I/O thread, never the combat thread.
        var palette=new LinkedHashMap<String,Integer>();int[] indices=new int[COUNT];
        for(int i=0;i<COUNT;i++)indices[i]=palette.computeIfAbsent(baseline[i].getAsString(),key->palette.size());
        String[] data=palette.keySet().toArray(String[]::new);
        Path file=getDataFolder().toPath().resolve("terrain.dat.gz");
        getServer().getScheduler().runTaskAsynchronously(this,()->{
            try{
                Files.createDirectories(file.getParent());Path temp=file.resolveSibling("terrain.dat.gz.tmp");
                try(var out=new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(temp)))){
                    out.writeUTF(MAGIC);out.writeInt(COUNT);out.writeInt(data.length);
                    for(String s:data)out.writeUTF(s);for(int p:indices)out.writeInt(p);
                }
                Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }catch(IOException error){getLogger().severe("Baseline write failed: "+error);}
        });
    }
    private boolean fighting(){
        if(entry.playerDuelInProgress())return true;
        for(String mode:List.of("Father","Sister"))for(int i=1;i<=2;i++){
            var trial=Bukkit.getPluginManager().getPlugin("WaveDog"+mode+"Practice"+i);
            if(trial==null||!trial.isEnabled())continue;
            try {
                var active=trial.getClass().getDeclaredField("active");active.setAccessible(true);
                var preparing=trial.getClass().getDeclaredField("preparing");preparing.setAccessible(true);
                if(active.getBoolean(trial)||preparing.getBoolean(trial))return true;
            }catch(ReflectiveOperationException error){getLogger().severe("Cannot read practice referee: "+error);return true;}
        }
        for(String name:List.of("WaveDogSonTrialOne","WaveDogSonTrialTwo")){
            var trial=Bukkit.getPluginManager().getPlugin(name);
            if(trial==null||!trial.isEnabled())continue;
            try {
                var preparing=trial.getClass().getDeclaredField("preparing");preparing.setAccessible(true);
                if(preparing.getBoolean(trial))return true;
            }catch(ReflectiveOperationException error){getLogger().warning("Cannot read UHC preparation: "+error);return true;}
        }
        for(var entry:Map.of("PunengbhoProtocolCore","WaveDog","WaveDogSonCore","WaveDogSon","WaveDogBrotherCore","WaveDogBrother",
                "WaveDogFatherCore","WaveDogFather","WaveDogSisterCore","WaveDogSister",
                "WaveDogSonTrialOne","WaveDogSon1","WaveDogSonTrialTwo","WaveDogSon2").entrySet()){
            String name=entry.getKey();
            var core=Bukkit.getPluginManager().getPlugin(name);
            if(core==null||!core.isEnabled())continue;
            try{
                var a=core.getClass().getDeclaredField("active");var p=core.getClass().getDeclaredField("preparing");
                var o=core.getClass().getDeclaredField("opponent");a.setAccessible(true);p.setAccessible(true);o.setAccessible(true);
                if(a.getBoolean(core)||p.getBoolean(core)){
                    Player human=Bukkit.getPlayerExact((String)o.get(core));
                    Player bot=Bukkit.getPlayerExact(entry.getValue());
                    if(entry.getValue().equals("WaveDogSister")||human!=null&&inside(human.getLocation())
                        ||bot!=null&&inside(bot.getLocation()))return true;
                }
            }catch(ReflectiveOperationException error){failed=true;getLogger().severe("Cannot read duel state: "+error);return true;}
        }
        return false;
    }
    private void wrap(String name){
        PluginCommand cmd=Objects.requireNonNull(Bukkit.getPluginCommand(name),name);
        CommandExecutor original=cmd.getExecutor();originals.put(cmd,original);
        CommandExecutor wrapper=(sender,command,label,args)->{
            if(args.length!=2||!args[0].equalsIgnoreCase("duel")||!sender.hasPermission("wavedog.control"))
                return original.onCommand(sender,command,label,args);
            Player human=Bukkit.getPlayerExact(args[1]);
            if(human==null)return original.onCommand(sender,command,label,args);
            if(fighting()){
                sender.sendMessage("§e主竞技场已有对局，结束并清理后可开始下一局。");return true;
            }
            if(!enabled)return original.onCommand(sender,command,label,args);
            if(failed||initializing||cleaning){sender.sendMessage("§e竞技场正在恢复，请稍后再按按钮。");return true;}
            // Bounded restore completes before the referee receives DUEL.
            // It therefore cannot modify terrain beneath an active fight.
            clean("before:"+name,()->original.onCommand(sender,command,label,args));
            return true;
        };
        wrappers.put(cmd,wrapper);cmd.setExecutor(wrapper);
    }
    private void clean(String reason,Runnable done){
        if(!enabled||failed||initializing||cleaning||fighting())return;
        cleaning=true;scan=changed=removed=0;lastReason=reason;
        var buttons=new HashMap<Block,BlockData>();
        for(var item:entry.arenaButtons().entrySet()){
            Switch data=(Switch)Material.STONE_BUTTON.createBlockData();
            data.setFace(Switch.Face.WALL);data.setFacing(item.getValue());
            buttons.put(item.getKey(),data);
        }
        var config=entry.getConfig();
        Block oldKit=world.getBlockAt(config.getInt("x"),config.getInt("y"),
            config.getInt("z")+Math.max(1,config.getInt("button-spacing",2)));
        // One small batch per server tick; no world-wide entity scans and no
        // 50,000-block synchronous rewrite on the PvP tick.
        new org.bukkit.scheduler.BukkitRunnable(){
            @Override public void run(){
                if(!isEnabled()||fighting()){cleaning=false;cancel();return;}
                int end=Math.min(COUNT,scan+1500);
                for(;scan<end;scan++){
                    Block b=block(scan);
                    boolean arenaButton=buttons.containsKey(b);
                    BlockData current=b.getBlockData();
                    if(arenaButton&&current instanceof Switch button)button.setPowered(false);
                    BlockData expected=buttons.getOrDefault(b,baseline[scan]);
                    if(b.equals(oldKit)&&expected.getMaterial()==Material.STONE_BUTTON)expected=Material.AIR.createBlockData();
                    if(!current.matches(expected)){b.setBlockData(expected,false);changed++;}
                }
                if(scan<COUNT)return;
                var box=new org.bukkit.util.BoundingBox(X0,Y0,Z0,X1+1,Y1+1,Z1+1);
                for(Entity entity:world.getNearbyEntities(box)){
                    if(entity instanceof Player)continue;
                    if(entity instanceof Interaction&&entity.getScoreboardTags().contains(BUTTON_HITBOX)
                        &&buttons.containsKey(entity.getLocation().getBlock()))continue;
                    if(entity instanceof TextDisplay&&(entity.getScoreboardTags().contains("wavedog_arena_entry_v1")
                        ||entity.getScoreboardTags().contains("wavedog_pvp_guide_20261113")))continue;
                    entity.remove();removed++;
                }
                cleaning=false;lastCycleTick=Bukkit.getCurrentTick();rounds++;
                getLogger().info("Arena restored: reason="+reason+", blocks="+changed+", entities="+removed);
                cancel();if(done!=null)done.run();
            }
        }.runTaskTimer(this,1,1);
    }
    private boolean fatherDuel(Player p){
        if(p==null)return false;
        if(entry.activePlayerKit(p).equals("CRYSTAL"))return true;
        if(p.getName().matches("WaveDogFather[12]")&&p.hasMetadata("wavedog-native-player")){
            var referee=Bukkit.getPluginManager().getPlugin("WaveDogFatherPractice"+p.getName().charAt(p.getName().length()-1));
            if(referee!=null&&referee.isEnabled())try{
                var active=referee.getClass().getDeclaredField("active");active.setAccessible(true);
                if(active.getBoolean(referee))for(var tag:p.getMetadata("wavedog-duel-owner"))
                    if(tag.getOwningPlugin()==referee&&tag.asString().equals(p.getName()))return true;
            }catch(ReflectiveOperationException ignored){}
        }
        var core=Bukkit.getPluginManager().getPlugin("WaveDogFatherCore");
        if(core==null||!core.isEnabled())return false;
        try{
            var flag=core.getClass().getDeclaredField("active");flag.setAccessible(true);
            return flag.getBoolean(core)&&p.getMetadata("wavedog-duel-owner").stream().anyMatch(tag->tag.getOwningPlugin()==core);
        }catch(ReflectiveOperationException error){return false;}
    }
    private boolean temporaryInterior(Block block){
        int x=block.getX(),y=block.getY(),z=block.getZ();
        if(x<992||x>1036||z<992||z>1036||y<221||y>=225||baseline==null)return false;
        var original=baseline[((x-X0)*NZ+z-Z0)*NY+y-Y0];
        return original!=null&&original.getMaterial().isAir();
    }
    private boolean uhcDuel(Player player){
        if(entry.activePlayerKit(player).equals("UHC"))return true;
        String trial=player.getName().equals("WaveDogSon1")?"WaveDogSonTrialOne":
            player.getName().equals("WaveDogSon2")?"WaveDogSonTrialTwo":"";
        if(!trial.isEmpty()&&player.hasMetadata("wavedog-native-player")){
            var referee=Bukkit.getPluginManager().getPlugin(trial);
            if(referee!=null&&referee.isEnabled())try{
                var active=referee.getClass().getDeclaredField("active");active.setAccessible(true);
                for(var tag:player.getMetadata("wavedog-duel-owner"))
                    if(active.getBoolean(referee)&&tag.getOwningPlugin()==referee&&tag.asString().equals(player.getName()))return true;
            }catch(ReflectiveOperationException ignored){}
        }
        var core=Bukkit.getPluginManager().getPlugin("WaveDogSonCore");
        if(core==null||!core.isEnabled())return false;
        try{
            var state=core.getClass().getDeclaredField("active");state.setAccessible(true);
            return state.getBoolean(core)&&player.getMetadata("wavedog-duel-owner").stream()
                .anyMatch(tag->tag.getOwningPlugin()==core&&tag.asString().equals("WaveDogSon"));
        }catch(ReflectiveOperationException error){return false;}
    }
    private void tick(){
        if(!enabled||failed)return;
        boolean busy=fighting();
        if(initializing){
            if(busy)return;
            int end=Math.min(COUNT,scan+1500);
            for(;scan<end;scan++)baseline[scan]=cleanBaseline(block(scan));
            if(scan==COUNT){initializing=false;scan=0;save();clean("initial-enable",null);}
        }else if(!busy&&!cleaning&&wasFighting)clean("round-end",null);
        wasFighting=busy;
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void place(BlockPlaceEvent e){
        // UHC_TOOLS_BOUNDED: only active Son participants, original empty interior.
        if(!enabled||!inside(e.getBlock().getLocation()))return;
        Block b=e.getBlock();
        if(fatherDuel(e.getPlayer())){
            if(!temporaryInterior(b)||!Set.of(Material.OBSIDIAN,Material.GLOWSTONE,Material.RESPAWN_ANCHOR).contains(b.getType()))e.setCancelled(true);
            else e.setBuild(true);
            return;
        }

        if(!uhcDuel(e.getPlayer())||!temporaryInterior(b)){e.setCancelled(true);return;}
        if(b.getType()==Material.COBBLESTONE||b.getType()==Material.COBWEB)e.setBuild(true);
        else e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void breakBlock(BlockBreakEvent e){
        // UHC_TOOLS_BOUNDED: only active Son participants, original empty interior.
        if(!enabled||!inside(e.getBlock().getLocation()))return;
        Block b=e.getBlock();
        if(fatherDuel(e.getPlayer())){if(!temporaryInterior(b))e.setCancelled(true);return;}

        if(!uhcDuel(e.getPlayer())||!temporaryInterior(b))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void bucket(PlayerBucketEmptyEvent e){
        // UHC_TOOLS_BOUNDED: only active Son participants, original empty interior.
        if(!enabled||!inside(e.getBlock().getLocation()))return;
        Block b=e.getBlock();

        if(!uhcDuel(e.getPlayer())||!temporaryInterior(b)
            ||e.getBucket()!=Material.WATER_BUCKET&&e.getBucket()!=Material.LAVA_BUCKET)e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void bucketFill(PlayerBucketFillEvent e){
        // UHC_TOOLS_BOUNDED: only active Son participants, original empty interior.
        if(!enabled||!inside(e.getBlock().getLocation()))return;
        Block b=e.getBlock();

        if(!uhcDuel(e.getPlayer())||!temporaryInterior(b))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void entityPlace(EntityPlaceEvent e){
        if(enabled&&inside(e.getEntity().getLocation())&&!(e.getEntity() instanceof EnderCrystal
            &&fatherDuel(e.getPlayer())&&temporaryInterior(e.getEntity().getLocation().getBlock())))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void hanging(HangingPlaceEvent e){if(enabled&&inside(e.getEntity().getLocation()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void explode(EntityExplodeEvent e){
        boolean crystal=e.getEntity() instanceof EnderCrystal;
        e.blockList().removeIf(b->blastProtected(b)&&!(crystal&&b.getType()==Material.GLOWSTONE&&temporaryInterior(b)));
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void blockExplode(BlockExplodeEvent e){e.blockList().removeIf(this::blastProtected);}
    private boolean blastProtected(Block b){
        if(b.getWorld()!=world)return false;
        if(inside(b.getLocation()))return true;
        int x=b.getX(),y=b.getY(),z=b.getZ();
        if(y<218||y>240)return false;
        return x>=1042&&x<=1074&&z>=944&&z<=976||x>=1098&&x<=1146&&z>=936&&z<=984;
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void burn(BlockBurnEvent e){if(enabled&&inside(e.getBlock().getLocation()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void fire(BlockIgniteEvent e){if(enabled&&inside(e.getBlock().getLocation()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void fluid(BlockFromToEvent e){
        if(!enabled||!inside(e.getBlock().getLocation())&&!inside(e.getToBlock().getLocation()))return;
        Block from=e.getBlock(),to=e.getToBlock();boolean uhc=entry.activePlayerKit("UHC");
        var core=Bukkit.getPluginManager().getPlugin("WaveDogSonCore");
        if(core!=null&&core.isEnabled())try{
            var state=core.getClass().getDeclaredField("active");state.setAccessible(true);uhc|=state.getBoolean(core);
        }catch(ReflectiveOperationException error){getLogger().fine("UHC core state not available.");}
        for(String name:List.of("WaveDogSonTrialOne","WaveDogSonTrialTwo")){
            var trial=Bukkit.getPluginManager().getPlugin(name);
            if(trial!=null&&trial.isEnabled())try{
                var active=trial.getClass().getDeclaredField("active");active.setAccessible(true);uhc|=active.getBoolean(trial);
            }catch(ReflectiveOperationException ignored){}
        }
        if(!uhc||!temporaryInterior(from)||!temporaryInterior(to))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void piston(BlockPistonExtendEvent e){if(enabled&&(inside(e.getBlock().getLocation())||e.getBlocks().stream().anyMatch(b->inside(b.getLocation())||inside(b.getRelative(e.getDirection()).getLocation()))))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void pistonBack(BlockPistonRetractEvent e){if(enabled&&(inside(e.getBlock().getLocation())||e.getBlocks().stream().anyMatch(b->inside(b.getLocation()))))e.setCancelled(true);}
    @Override public boolean onCommand(CommandSender sender,Command cmd,String label,String[] args){
        if(!sender.hasPermission("wavedog.control"))return true;
        String sub=args.length==0?"status":args[0].toLowerCase(Locale.ROOT);
        if(sub.equals("on")||sub.equals("off")){
            enabled=sub.equals("on");getConfig().set("enabled",enabled);saveConfig();
            if(enabled&&!initializing&&!fighting())clean("operator-enable",null);
        }else if(sub.equals("lobby")){
            if(failed||initializing||cleaning||fighting()){sender.sendMessage("§e等场地空闲后再迁移入口。");return true;}
            removeOldBaselineButtons();
            save();sender.sendMessage("§b入口还原位置已迁移到屏障上方 Y=227，旧位置不再恢复。");
        }else if(sub.equals("ceiling")){
            if(failed||initializing||cleaning){sender.sendMessage("§e场地正在初始化或恢复，请稍后设置屏障顶。");return true;}
            BlockData roof=Material.BARRIER.createBlockData();
            for(int x=992;x<=1036;x++)for(int z=992;z<=1036;z++)
                baseline[((x-X0)*NZ+z-Z0)*NY+225-Y0]=roof;
            save();sender.sendMessage("§b屏障顶已写入每局还原基准：992 225 992 至 1036 225 1036。");
        }else if(sub.equals("clean")){
            if(fighting()){sender.sendMessage("§e对局中不重置场地，结束后自动清理。");return true;}
            clean("operator-clean",null);
        }
        sender.sendMessage("§b竞技场地形保持="+enabled+"，初始化="+initializing+"，清理中="+cleaning+"，故障="+failed
            +"，维护次数="+rounds+"，上次修复方块="+changed+"，清除实体="+removed+"，原因="+lastReason);
        return true;
    }
}
