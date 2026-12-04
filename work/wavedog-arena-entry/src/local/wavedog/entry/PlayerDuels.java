package local.wavedog.entry;

import java.util.*;
import org.bukkit.*;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;

/** Pairs two consenting players and borrows the selected referee's arena and kit. */
final class PlayerDuels implements Listener {
    enum Mode {
        AXE(0,"盾斧","PunengbhoProtocolCore","humanKit"),
        UHC(-1,"UHC","WaveDogSonCore","humanKit"),
        SWORD(-2,"剑斗","WaveDogBrotherCore","equipSword"),
        CRYSTAL(2,"水晶","WaveDogFatherCore","equipCrystal"),
        MACE(-3,"重锤","WaveDogSisterCore","equipMace");

        final int button;
        final String title, core, kitMethod;
        Mode(int button,String title,String core,String kitMethod){
            this.button=button;this.title=title;this.core=core;this.kitMethod=kitMethod;
        }
        static Mode forButton(int index){
            for(var mode:values())if(mode.button==index)return mode;
            throw new IllegalArgumentException("Unknown arena button "+index);
        }
    }

    private record Saved(ItemStack[] inventory,int held,Collection<PotionEffect> effects,double health,
                         double absorption,int food,float saturation,float exhaustion,int fire,Location before){
        static Saved capture(Player player){
            var inventory=player.getInventory();
            var items=Arrays.stream(inventory.getContents()).map(item->item==null?null:item.clone()).toArray(ItemStack[]::new);
            return new Saved(items,inventory.getHeldItemSlot(),List.copyOf(player.getActivePotionEffects()),
                player.getHealth(),player.getAbsorptionAmount(),player.getFoodLevel(),player.getSaturation(),
                player.getExhaustion(),player.getFireTicks(),player.getLocation());
        }
        void restore(Player player){
            player.getInventory().setContents(inventory);
            player.getInventory().setHeldItemSlot(held);
            reset(player);
            if(player.isDead()){player.updateInventory();return;}
            for(var effect:effects)player.addPotionEffect(effect);
            player.setHealth(Math.min(health,player.getMaxHealth()));player.setAbsorptionAmount(absorption);
            player.setFoodLevel(food);player.setSaturation(saturation);player.setExhaustion(exhaustion);
            player.setFireTicks(fire);player.updateInventory();
        }
    }

    private record Round(Mode mode,Player first,Player second,Saved firstSaved,Saved secondSaved,
                         List<BlockState> glass,int startsAt){
        boolean includes(Player player){return first.equals(player)||second.equals(player);}
        Player other(Player player){return first.equals(player)?second:first;}
    }

    private final ArenaEntry entry;
    private final Map<UUID,Mode> waiting=new LinkedHashMap<>();
    private final Map<UUID,Location> respawns=new HashMap<>();
    private Round round;
    private boolean preparingTerrain,preparingPlayers;

    PlayerDuels(ArenaEntry entry){this.entry=entry;}
    boolean inProgress(){return round!=null;}
    String activeKit(Player player){
        return player!=null&&round!=null&&!preparingPlayers&&round.includes(player)?round.mode().name():"";
    }
    boolean activeKit(String kit){return round!=null&&!preparingPlayers&&round.mode().name().equals(kit);}
    void removeFromQueue(Player player){waiting.remove(player.getUniqueId());}

    void toggle(Player player,Mode mode){
        if(waiting.get(player.getUniqueId())==mode){
            removeFromQueue(player);
            player.sendMessage("§e已取消"+mode.title+"匹配。");return;
        }
        if(!eligible(player)||!authenticated(player)){
            player.sendMessage("§c请先登录，并在生存模式下排队。");return;
        }
        var guard=Bukkit.getServicesManager().load(ArenaEntry.Terrain.class);
        if(guard==null){player.sendMessage("§c竞技场管理插件尚未就绪。");return;}
        waiting.put(player.getUniqueId(),mode);
        player.sendMessage("§a已加入"+mode.title+"匹配，再按一次取消。");
        match();
    }

    private boolean eligible(Player player){
        return player!=null&&player.isOnline()&&!player.isDead()&&player.getGameMode()==GameMode.SURVIVAL
            &&!player.hasMetadata("wavedog-native-player")&&!player.hasMetadata("wavedog-duel-owner")
            &&player.getWorld().getName().equals(entry.getConfig().getString("world","world"));
    }
    private static boolean authenticated(Player player){
        var auth=Bukkit.getPluginManager().getPlugin("AuthMe");
        if(auth==null||!auth.isEnabled())return true;
        try{
            var api=Class.forName("fr.xephi.authme.api.v3.AuthMeApi",true,auth.getClass().getClassLoader());
            return (boolean)api.getMethod("isAuthenticated",Player.class).invoke(api.getMethod("getInstance").invoke(null),player);
        }catch(ReflectiveOperationException error){return false;}
    }
    private void match(){
        if(round!=null||preparingTerrain||waiting.size()<2)return;
        var guard=Bukkit.getServicesManager().load(ArenaEntry.Terrain.class);
        if(guard==null)return;
        waiting.keySet().removeIf(id->!eligible(Bukkit.getPlayer(id)));
        var firstByMode=new EnumMap<Mode,UUID>(Mode.class);
        for(var item:waiting.entrySet()){
            var mode=item.getValue();
            var second=item.getKey();
            var first=firstByMode.putIfAbsent(mode,second);
            if(first==null)continue;
            preparingTerrain=guard.preparePlayerDuel(()->{
                preparingTerrain=false;
                if(waiting.get(first)!=mode||waiting.get(second)!=mode)return;
                waiting.remove(first);waiting.remove(second);
                Player a=Bukkit.getPlayer(first),b=Bukkit.getPlayer(second);
                if(eligible(a)&&eligible(b)&&authenticated(a)&&authenticated(b))start(mode,a,b);
            });
            return;
        }
    }

    private void start(Mode mode,Player first,Player second){
        var core=Bukkit.getPluginManager().getPlugin(mode.core);
        if(core==null||!core.isEnabled()){first.sendMessage("§c此 Kit 尚未就绪。");second.sendMessage("§c此 Kit 尚未就绪。");return;}
        var firstSaved=Saved.capture(first);var secondSaved=Saved.capture(second);
        List<BlockState> glass=new ArrayList<>();
        try{
            Location a=(Location)invoke(core,"startLocation",new Class<?>[]{Player.class},first);
            if(a==null)throw new IllegalStateException("竞技场没有空闲站位");
            Location b=mode==Mode.MACE?(Location)invoke(core,"opponentStart",new Class<?>[]{Location.class},a):
                new Location(a.getWorld(),2029-a.getX(),221,2029-a.getZ(),a.getYaw()+180,0);
            if(!first.teleport(a)||!second.teleport(b))throw new IllegalStateException("入场传送未完成");
            equip(core,mode,first);equip(core,mode,second);
            makeCage(a,glass);makeCage(b,glass);
            round=new Round(mode,first,second,firstSaved,secondSaved,glass,Bukkit.getCurrentTick()+200);
            preparingPlayers=true;
            for(var player:List.of(first,second)){
                player.setMetadata("wavedog-duel-owner",new FixedMetadataValue(entry,"players:"+mode.name()));
                player.sendMessage("§b匹配成功："+mode.title+"对决 · "+round.other(player).getName()+"。");
                player.sendTitle("§e10","§f玻璃罩将在倒计时结束后消失",0,25,0);
            }
        }catch(ReflectiveOperationException|RuntimeException error){
            clearGlass(glass);
            firstSaved.restore(first);secondSaved.restore(second);
            first.teleport(firstSaved.before());second.teleport(secondSaved.before());
            first.sendMessage("§c无法开始对决。");second.sendMessage("§c无法开始对决。");
            entry.getLogger().log(java.util.logging.Level.WARNING,"Player duel preparation failed for "+mode,error);
        }
    }

    private static Object invoke(Plugin core,String name,Class<?>[] types,Object... arguments)throws ReflectiveOperationException{
        var method=core.getClass().getDeclaredMethod(name,types);
        method.setAccessible(true);
        return method.invoke(core,arguments);
    }
    private static void equip(Plugin core,Mode mode,Player player)throws ReflectiveOperationException{
        reset(player);
        if(mode==Mode.CRYSTAL){
            var kit=core.getClass().getDeclaredField("crystalPlayerKit");
            kit.setAccessible(true);
            invoke(core,mode.kitMethod,new Class<?>[]{Player.class,ItemStack[].class},player,kit.get(core));
        }else invoke(core,mode.kitMethod,new Class<?>[]{Player.class},player);
    }
    private static void reset(Player player){
        for(var effect:player.getActivePotionEffects())player.removePotionEffect(effect.getType());
        player.setAbsorptionAmount(0);player.setFireTicks(0);player.setFallDistance(0);
        player.setExhaustion(0);player.setCooldown(Material.SHIELD,0);player.setNoDamageTicks(0);
    }
    private static void makeCage(Location center,List<BlockState> glass){
        for(int x=-1;x<=1;x++)for(int z=-1;z<=1;z++)for(int y=0;y<=3;y++){
            if(x==0&&z==0&&y<3)continue;
            var block=center.clone().add(x,y,z).getBlock();
            glass.add(block.getState());block.setType(Material.GLASS,false);
        }
    }
    private static void clearGlass(List<BlockState> glass){
        for(var block:glass)if(block.getBlock().getType()==Material.GLASS)block.update(true,false);
        glass.clear();
    }

    void tick(){
        if(round==null){
            if(Bukkit.getCurrentTick()%10==0)match();
            return;
        }
        if(!preparingPlayers)return;
        int left=round.startsAt()-Bukkit.getCurrentTick();
        if(left>0){
            if(left%20==0)for(var player:List.of(round.first(),round.second()))
                player.sendTitle("§e"+left/20,"§f准备对决",0,25,0);
            return;
        }
        clearGlass(round.glass());preparingPlayers=false;
        for(var player:List.of(round.first(),round.second()))player.sendTitle("§a开打","",0,25,5);
    }

    private Location lobby(Player player,Saved saved){
        var config=entry.getConfig();
        var world=Bukkit.getWorld(config.getString("duel-return.world","world"));
        if(world==null||!config.isConfigurationSection("duel-return"))return saved.before();
        return new Location(world,config.getDouble("duel-return.x"),config.getDouble("duel-return.y"),
            config.getDouble("duel-return.z"),(float)config.getDouble("duel-return.yaw"),0);
    }
    private void finish(Player winner){
        var ended=round;
        if(ended==null)return;
        round=null;preparingPlayers=false;
        clearGlass(ended.glass());
        restore(ended.first(),ended.firstSaved(),winner);
        restore(ended.second(),ended.secondSaved(),winner);
    }
    private void restore(Player player,Saved saved,Player winner){
        player.removeMetadata("wavedog-duel-owner",entry);player.resetTitle();
        saved.restore(player);
        var at=lobby(player,saved);
        if(player.isDead())respawns.put(player.getUniqueId(),at);
        else player.teleport(at);
        player.sendMessage(winner==null?"§e对局已结束。":"§b本局胜者："+winner.getName()+"。");
    }
    void shutdown(){waiting.clear();finish(null);}

    @EventHandler public void quit(PlayerQuitEvent event){
        var player=event.getPlayer();
        removeFromQueue(player);
        if(round!=null&&round.includes(player))finish(round.other(player));
    }
    @EventHandler(priority=EventPriority.HIGHEST) public void death(PlayerDeathEvent event){
        var player=event.getEntity();
        removeFromQueue(player);
        if(round==null||!round.includes(player))return;
        event.setKeepInventory(true);event.getDrops().clear();event.setKeepLevel(true);event.setDroppedExp(0);
        finish(round.other(player));
    }
    @EventHandler(priority=EventPriority.HIGHEST) public void respawn(PlayerRespawnEvent event){
        var at=respawns.remove(event.getPlayer().getUniqueId());
        if(at!=null)event.setRespawnLocation(at);
    }
    @EventHandler(priority=EventPriority.HIGHEST) public void damage(EntityDamageEvent event){
        if(round==null||!(event.getEntity() instanceof Player victim)||!round.includes(victim))return;
        if(preparingPlayers){event.setCancelled(true);return;}
        if(event instanceof EntityDamageByEntityEvent hit){
            Object source=hit.getDamager() instanceof Projectile projectile?projectile.getShooter():hit.getDamager();
            if(source instanceof Player attacker&&!round.includes(attacker))event.setCancelled(true);
        }
    }
    @EventHandler public void interact(PlayerInteractEvent event){
        if(round!=null&&preparingPlayers&&round.includes(event.getPlayer()))event.setCancelled(true);
    }
    @EventHandler public void drop(PlayerDropItemEvent event){
        if(round!=null&&round.includes(event.getPlayer()))event.setCancelled(true);
    }
}
