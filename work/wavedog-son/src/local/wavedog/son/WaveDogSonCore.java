package local.wavedog.son;

import com.google.gson.*;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import io.papermc.paper.event.player.PlayerShieldDisableEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.CrossbowMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/** Referee and receipts only; the selected backend owns every combat input. */
public final class WaveDogSonCore extends JavaPlugin implements Listener, PluginMessageListener {
    private static final String CHANNEL="wavedogson:control", BOT="WaveDogSon";
    private final Gson json=new Gson();
    private PluginCommand mainCommand;
    private CommandExecutor originalMain, wrappedMain;
    private String token, match, opponent, policySha="unknown";
    private int preparedAt, startAt;
    private long heartbeat;
    private boolean ready, active, preparing, learning;
    private final Map<Long,Intent> intents=new HashMap<>();
    private Intent actual;
    private final java.util.concurrent.BlockingQueue<String> records=new java.util.concurrent.LinkedBlockingQueue<>(16384);
    private volatile boolean writing;
    private Thread writer;
    private static final class Intent {
        final long id; final String kind; final UUID target; final int requested;
        int actualTick=-1; boolean consumed;
        Intent(long id,String kind,UUID target,int tick){this.id=id;this.kind=kind;this.target=target;this.requested=tick;}
    }
    @Override public void onEnable(){
        try {
            Files.createDirectories(getDataFolder().toPath());
            token=UUID.randomUUID().toString();
            Files.writeString(getDataFolder().toPath().resolve("client-token.txt"),token);
        } catch(Exception e){throw new IllegalStateException(e);}
        getServer().getMessenger().registerIncomingPluginChannel(this,CHANNEL,this);
        getServer().getMessenger().registerOutgoingPluginChannel(this,CHANNEL);
        getServer().getPluginManager().registerEvents(this,this);
        Objects.requireNonNull(getCommand("wavedogson")).setExecutor(this);
        installReservation();
        writing=true;
        writer=new Thread(()->{
            Path file=getDataFolder().toPath().resolve("native-events.jsonl");
            while(writing||!records.isEmpty())try{
                String line=records.poll(250,java.util.concurrent.TimeUnit.MILLISECONDS);
                if(line!=null)Files.writeString(file,line+"\n",StandardOpenOption.CREATE,StandardOpenOption.APPEND);
            }catch(InterruptedException e){break;}catch(Exception e){getLogger().warning("Native journal: "+e);}
        },"WaveDogSon-native-journal");writer.setDaemon(true);writer.start();
        getServer().getScheduler().runTaskTimer(this,this::tick,1,1);
    }
    @Override public void onDisable(){if(mainCommand!=null&&mainCommand.getExecutor()==wrappedMain)mainCommand.setExecutor(originalMain);releaseReservation();finish("plugin-disable",null);writing=false;
        try{if(writer!=null)writer.join(2000);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
    private Player bot(){return Bukkit.getPlayerExact(BOT);}
    private boolean authenticated(Player p){
        var auth=Bukkit.getPluginManager().getPlugin("AuthMe");
        if(auth==null)return true;
        try{Class<?> api=Class.forName("fr.xephi.authme.api.v3.AuthMeApi",true,auth.getClass().getClassLoader());
            Object instance=api.getMethod("getInstance").invoke(null);
            return (boolean)api.getMethod("isAuthenticated",Player.class).invoke(instance,p);
        }catch(Exception e){return false;}
    }
    private void send(Map<String,Object> row){Player p=bot();if(p==null)return;
        var data=new LinkedHashMap<String,Object>(row);data.put("serverTick",Bukkit.getCurrentTick());
        if(match!=null)data.put("matchId",match);
        var nativeController=Bukkit.getPluginManager().getPlugin("WaveDogNativeControl");
        if(nativeController!=null&&nativeController.isEnabled())try{
            if(Boolean.TRUE.equals(nativeController.getClass().getMethod("receiveCore",String.class,Map.class).invoke(nativeController,BOT,data)))return;
        }catch(ReflectiveOperationException error){throw new IllegalStateException("Native control transport failed",error);}
        p.sendPluginMessage(this,CHANNEL,json.toJson(data).getBytes(StandardCharsets.UTF_8));}
    private void record(String type,Map<String,Object> fields){
        var row=new LinkedHashMap<String,Object>();row.put("at",java.time.Instant.now().toString());
        row.put("type",type);row.put("serverTick",Bukkit.getCurrentTick());row.put("matchId",match);row.putAll(fields);
        if(!records.offer(json.toJson(row)))getLogger().severe("Native journal full; record incomplete");
    }
    @Override public void onPluginMessageReceived(String channel,Player source,byte[] bytes){
        if(!CHANNEL.equals(channel)||!source.getName().equals(BOT)||!authenticated(source)||bytes.length>16000)return;
        try{
            JsonObject row=json.fromJson(new String(bytes,StandardCharsets.UTF_8),JsonObject.class);
            if(!token.equals(row.get("token").getAsString()))return;
            String type=row.get("type").getAsString();
            if(type.equals("heartbeat")){
                heartbeat=System.currentTimeMillis();ready=row.has("modelReady")&&row.get("modelReady").getAsBoolean();
                if(row.has("policySha"))policySha=row.get("policySha").getAsString();
                // Recover a persisted receipt after an old client or a lost
                // acknowledgement, never by clearing the gate on a timeout.
                if(!learning&&!active&&!preparing)releaseReservation();
                if(learning&&!active&&!preparing&&match!=null){
                    Path runtime=Path.of(System.getProperty("wavedog.workspace","D:/CodexWorkspace/ban")+"/work/wavedog-son/runtime");
                    Path report=runtime.resolve(match+"-report.json"),trained=runtime.resolve(match+"-training.json");
                    if(Files.isRegularFile(report)&&Files.isRegularFile(trained)){
                        JsonObject saved=json.fromJson(Files.readString(trained),JsonObject.class);
                        JsonObject bout=json.fromJson(Files.readString(report),JsonObject.class);
                        String event=saved.get("event").getAsString();
                        if((event.equals("trained")||event.equals("trained_partial"))
                            &&"Punengbho".equals(saved.get("fighter").getAsString())&&match.equals(bout.get("matchId").getAsString())
                            &&bout.get("frames").getAsInt()>0&&Files.isRegularFile(Path.of(bout.get("completedFrames").getAsString()))){
                            learning=false;record("shared_merge_recovered",Map.of("sha256",saved.get("sha256").getAsString()));
                            Bukkit.broadcastMessage("§b[WaveDogSon] 本局轨迹、学习回执及检查点已保存，开战入口已就绪。");
                        }
                        if(event.equals("evaluation_saved")&&saved.has("trainingSkipped")&&saved.get("trainingSkipped").getAsBoolean()
                            &&"Punengbho".equals(saved.get("fighter").getAsString())&&match.equals(bout.get("matchId").getAsString())
                            &&bout.get("frames").getAsInt()>0&&Files.isRegularFile(Path.of(bout.get("completedFrames").getAsString()))
                            &&Path.of(saved.get("file").getAsString()).toAbsolutePath().normalize().equals(
                                runtime.resolve("../model/evaluations/"+match+".json.gz").toAbsolutePath().normalize())
                            &&Files.isRegularFile(Path.of(saved.get("file").getAsString()))){
                            learning=false;record("evaluation_saved_recovered",Map.of("sha256",saved.get("checkpointSha256").getAsString()));
                            Bukkit.broadcastMessage("§b[WaveDogSon] 本局冻结验收轨迹已保存，权重未更新，开战入口已就绪。");
                        }
                    }
                }
                send(Map.of("type","heartbeat_ack","active",active,"preparing",preparing));return;
            }
            if(type.equals("reviewed")&&row.has("matchId")){
                record("qwen_review",Map.of("reviewedMatchId",row.get("matchId").getAsString()));
                Bukkit.broadcastMessage("§b[WaveDogSon] Qwen 对局复盘已保存（"+row.get("matchId").getAsString().substring(0,8)+"）。");return;
            }
            if(!row.has("matchId")||!Objects.equals(match,row.get("matchId").getAsString()))return;
            if(type.equals("attack_intent")&&active){
                Player target=Bukkit.getPlayerExact(opponent);
                if(target==null||!opponent.equals(row.get("target").getAsString()))return;
                long id=row.get("attackId").getAsLong();
                intents.put(id,new Intent(id,row.get("kind").getAsString(),target.getUniqueId(),Bukkit.getCurrentTick()));
            }else if(type.equals("merged")){
                if(!row.has("persisted")||!row.get("persisted").getAsBoolean()){
                    record("merge_not_persisted",Map.of("reason","missing durable client receipt"));return;
                }
                learning=false;record("shared_merge",Map.of("sha256",row.get("sha256").getAsString()));
                Bukkit.broadcastMessage("§b[WaveDogSon] 本局分身已汇总：PPO 更新 GRU / Transformer / 门控，检查点已保存。");
            }else if(type.equals("learning_error")){
                learning=true;record("learning_error",Map.of("reason",row.get("reason").getAsString()));
                Bukkit.broadcastMessage("§c[WaveDogSon] 本局学习尚未成功，原始轨迹已保留。");
            }
        }catch(Exception e){getLogger().warning("Invalid WaveDogSon control message: "+e.getClass().getSimpleName());}
    }
    private void tick(){
        // These are the player's own HUD/item states, never hidden opponent
        // telemetry. A use packet is a request, not confirmation of blocking.
        Player own=bot();
        if(own!=null&&!own.getDisplayName().equals("WaveDogSon")){
            own.setDisplayName("WaveDogSon");own.setPlayerListName("WaveDogSon");
            var scoreboard=Bukkit.getScoreboardManager().getMainScoreboard();
            var team=scoreboard.getTeam("wd-son");
            if(team==null)team=scoreboard.registerNewTeam("wd-son");
            team.setPrefix("");team.addEntry(BOT);
        }
        if(active&&own!=null)send(Map.of("type","self_state",
            "shieldCooldown",own.getCooldown(Material.SHIELD),"shielding",own.isBlocking(),
            "using",own.hasActiveItem(),"useTicks",own.getHandRaisedTime(),
            "activeItem",own.hasActiveItem()?own.getActiveItem().getType().name():"AIR",
            "charge",own.getCooledAttackStrength(0),"held",own.getInventory().getHeldItemSlot(),
            "fallDistance",own.getFallDistance()));
        intents.values().removeIf(i->Bukkit.getCurrentTick()-i.requested>6);
        if((active||preparing)&&(bot()==null||!ready||System.currentTimeMillis()-heartbeat>6000)){
            finish("controller-offline",null);return;}
        if(preparing&&(startAt-Bukkit.getCurrentTick())>0&&(startAt-Bukkit.getCurrentTick())%20==0){
            int seconds=(startAt-Bukkit.getCurrentTick())/20;
            for(Player player:new Player[]{bot(),Bukkit.getPlayerExact(opponent)})if(player!=null)
                player.sendTitle("§e"+seconds,"§f准备对战",0,25,0);
        }
        if(preparing&&Bukkit.getCurrentTick()>=startAt){
            for(Player player:new Player[]{bot(),Bukkit.getPlayerExact(opponent)})if(player!=null){
                for(var metadata:player.getMetadata("wavedog-preparation-cage"))if(metadata.getOwningPlugin()==this
                    &&metadata.value() instanceof java.util.List<?> states)for(Object value:states)
                        if(value instanceof org.bukkit.block.BlockState state&&state.getBlock().getType()==Material.GLASS)
                            state.update(true,false);
                player.removeMetadata("wavedog-preparation-cage",this);
                player.sendTitle("§a开始！","",0,20,5);
            }
            preparing=false;active=true;
            send(Map.of("type","start","opponent",opponent));record("start",Map.of("opponent",opponent,"policySha",policySha));
            Player p=Bukkit.getPlayerExact(opponent);if(p!=null)p.sendMessage("§bWaveDogSon 对战开始。");
        }
    }
    private ItemStack crossbow(){
        ItemStack item=new ItemStack(Material.CROSSBOW);CrossbowMeta meta=(CrossbowMeta)item.getItemMeta();
        meta.addChargedProjectile(new ItemStack(Material.ARROW));item.setItemMeta(meta);return item;
    }
    private void equipBot(Player p){
        // Build and validate the entire kit BEFORE clearing either player's
        // inventory. Both sides and the kit command call this exact method.
        var config=org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
            getDataFolder().toPath().resolve("uhc-kit.yml").toFile());
        var cells=new LinkedHashMap<Integer,ItemStack>();
        for(String row:config.getStringList("items")){
            String[] parts=row.split(",",-1);
            if(parts.length<3)throw new IllegalStateException("Invalid UHC kit row");
            int slot=Integer.parseInt(parts[0]),amount=Integer.parseInt(parts[2]);
            Material material=Material.matchMaterial(parts[1]);
            if(slot<0||slot>40||cells.containsKey(slot)||material==null||amount<1||amount>material.getMaxStackSize())
                throw new IllegalStateException("Invalid UHC kit slot/material/count");
            ItemStack item=material==Material.CROSSBOW?crossbow():new ItemStack(material,amount);
            if(parts.length>3&&!parts[3].isEmpty())for(String entry:parts[3].split("\\|")){
                String[] pair=entry.split(":");
                var enchantment=org.bukkit.Registry.ENCHANTMENT.get(NamespacedKey.minecraft(pair[0]));
                if(pair.length!=2||enchantment==null)throw new IllegalStateException("Invalid UHC enchantment");
                item.addUnsafeEnchantment(enchantment,Integer.parseInt(pair[1]));
            }
            cells.put(slot,item);
        }
        if(cells.get(0)==null||cells.get(0).getType()!=Material.DIAMOND_SWORD
            ||cells.get(7)==null||cells.get(7).getType()!=Material.DIAMOND_AXE
            ||cells.get(40)==null||cells.get(40).getType()!=Material.SHIELD||cells.size()<16)
            throw new IllegalStateException("UHC kit is incomplete or breaks the AI slot layout");
        var i=p.getInventory();i.clear();for(var cell:cells.entrySet())i.setItem(cell.getKey(),cell.getValue());
        i.setHeldItemSlot(0);
        for(var effect:p.getActivePotionEffects())p.removePotionEffect(effect.getType());
        p.setAbsorptionAmount(0);p.setFireTicks(0);p.setFallDistance(0);p.setExhaustion(0);
        p.setGameMode(GameMode.SURVIVAL);p.setHealth(Math.min(20,p.getMaxHealth()));p.setFoodLevel(20);p.setSaturation(5);
        p.setCooldown(Material.SHIELD,0);p.setNoDamageTicks(0);
        p.getPersistentDataContainer().set(new NamespacedKey(this,"kit-profile"),org.bukkit.persistence.PersistentDataType.STRING,"modern-uhc-v1");
        p.updateInventory();
    }
    private void humanKit(Player p){
        equipBot(p);
    }
    private Location startLocation(Player p){
        // ARENA_PREPARATION_V2: all commands/buttons use the lower arena.
        World arena=Bukkit.getWorld("world");if(arena==null)return null;
        int first=Math.floorMod(Bukkit.getCurrentTick()/20,8);
        for(int turn=0;turn<8;turn++){
            double angle=(first+turn)*Math.PI/4;
            double x=Math.floor(1014.5+Math.cos(angle)*6)+.5;
            double z=Math.floor(1014.5+Math.sin(angle)*6)+.5;
            Location botAt=new Location(arena,x,221,z),humanAt=new Location(arena,2029-x,221,2029-z);
            boolean clear=true;
            for(Location at:new Location[]{botAt,humanAt}){
                if(!at.clone().add(0,-1,0).getBlock().getType().isSolid()){clear=false;break;}
                for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++)for(int dy=0;dy<=3;dy++)
                    if(!at.clone().add(dx,dy,dz).getBlock().getType().isAir())clear=false;
            }
            if(clear){botAt.setYaw((float)Math.toDegrees(Math.atan2(-(humanAt.getX()-x),humanAt.getZ()-z)));return botAt;}
        }
        return null;
    }
    private void finish(String reason,String winner){
        if(!active&&!preparing)return;
        for(Player player:new Player[]{bot(),opponent==null?null:Bukkit.getPlayerExact(opponent)})if(player!=null){
            for(var metadata:player.getMetadata("wavedog-preparation-cage"))if(metadata.getOwningPlugin()==this
                &&metadata.value() instanceof java.util.List<?> states)for(Object value:states)
                    if(value instanceof org.bukkit.block.BlockState state&&state.getBlock().getType()==Material.GLASS)
                        state.update(true,false);
            player.removeMetadata("wavedog-preparation-cage",this);
            player.removeMetadata("wavedog-duel-owner",this);player.resetTitle();
        }
        boolean hadFrames=active;active=preparing=false;learning=hadFrames;
        send(Map.of("type","end","reason",reason,"winner",winner==null?"":winner,"hadFrames",hadFrames));
        record("end",Map.of("reason",reason,"winner",winner==null?"":winner));
        var entry=Bukkit.getPluginManager()==null?null:Bukkit.getPluginManager().getPlugin("WaveDogArenaEntry");
        if(entry!=null&&entry.getConfig().isConfigurationSection("duel-return")){
            var config=entry.getConfig();World lobby=Bukkit.getWorld(config.getString("duel-return.world","world"));
            if(lobby!=null){
                Location at=new Location(lobby,config.getDouble("duel-return.x"),config.getDouble("duel-return.y"),
                    config.getDouble("duel-return.z"),(float)config.getDouble("duel-return.yaw"),0);
                for(Player player:new Player[]{bot(),opponent==null?null:Bukkit.getPlayerExact(opponent)})if(player!=null){
                    if(player.isDead())player.setMetadata("wavedog-return-after-duel",new org.bukkit.metadata.FixedMetadataValue(this,at.clone()));
                    else {player.setFallDistance(0);player.teleport(at);}
                }
                record("duel_return",Map.of("world",lobby.getName(),"x",at.getX(),"y",at.getY(),"z",at.getZ()));
            }
        }
        World arena=Bukkit.getWorld("world");int removed=0;
        if(arena!=null)for(Entity entity:arena.getEntities()){
            if(!(entity instanceof Item)&&!(entity instanceof ExperienceOrb))continue;
            Location l=entity.getLocation();
            if(l.getX()<990||l.getX()>1039||l.getZ()<990||l.getZ()>1039||l.getY()<219||l.getY()>240)continue;
            entity.remove();removed++;
        }
        record("arena_cleanup",Map.of("phase","end","removed",removed));
        Player p=opponent==null?null:Bukkit.getPlayerExact(opponent);
        if(p!=null)p.sendMessage("§bWaveDogSon 本局结束："+(winner==null?reason:"胜者 "+winner)+"。正在保存与汇总。");
    }
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args){
        if(!sender.hasPermission("wavedog.control"))return true;
        String sub=args.length>0?args[0].toLowerCase(Locale.ROOT):"status";
        if(sub.equals("status")){
            sender.sendMessage("§bWaveDogSon "+(bot()!=null&&bot().hasMetadata("wavedog-native-player")?"服务端玩家=":"协议玩家=")+(bot()!=null)+"，控制器="+ready+"，对局="+(active?"进行中":preparing?"准备中":"空闲")
                +"，汇总="+learning+"，权重="+policySha.substring(0,Math.min(16,policySha.length())));return true;}
        if(sub.equals("kit")||sub.equals("kitcheck")){
            Player target=args.length==2?Bukkit.getPlayerExact(args[1]):sender instanceof Player p?p:null;
            if(target==null){sender.sendMessage("/wavedogson "+sub+" 玩家名");return true;}
            if(sub.equals("kitcheck")){
                var data=new LinkedHashMap<String,Object>();data.put("player",target.getName());
                data.put("profile",target.getPersistentDataContainer().get(new NamespacedKey(this,"kit-profile"),org.bukkit.persistence.PersistentDataType.STRING));
                var contents=new ArrayList<Map<String,Object>>();var inv=target.getInventory();
                for(int slot=0;slot<=40;slot++){
                    ItemStack item=inv.getItem(slot);if(item==null||item.getType().isAir())continue;
                    var cell=new LinkedHashMap<String,Object>();cell.put("slot",slot);cell.put("material",item.getType().name());cell.put("amount",item.getAmount());
                    cell.put("enchantments",item.getEnchantments().toString());
                    if(item.getItemMeta() instanceof CrossbowMeta crossbow)cell.put("loaded",crossbow.hasChargedProjectiles());
                    contents.add(cell);
                }
                data.put("items",contents);sender.sendMessage(json.toJson(data));return true;
            }
            if(active||preparing||learning||busyMain(target)||target.isDead()||!authenticated(target)
                ||target.getGameMode()!=GameMode.SURVIVAL){sender.sendMessage("§e结束对局、保存记录并登录后才能初始化 UHC Kit。");return true;}
            for(var value:target.getMetadata("wavedog-last-combat"))if(Bukkit.getCurrentTick()-value.asInt()<100){
                sender.sendMessage("§e脱离交战 5 秒后再领取 UHC Kit。");return true;}
            equipBot(target);sender.sendMessage("§b"+target.getName()+" 的高版本 UHC Kit 已完整初始化。");return true;
        }
        if(sub.equals("setupcheck")){
            Player subject=args.length==2?Bukkit.getPlayerExact(args[1]):bot();
            if(subject==null){sender.sendMessage("§c玩家未在线。");return true;}
            Location at=startLocation(subject);
            if(at==null){sender.sendMessage("§c竞技场无安全玻璃罩站位。");return true;}
            sender.sendMessage(json.toJson(Map.of("arena","world","bot",List.of(at.getX(),at.getY(),at.getZ()),
                "human",List.of(2029-at.getX(),221.0,2029-at.getZ()),"prepareTicks",200,"glassPerPlayer",33,
                "readOnly",true)));return true;
        }
        if(sub.equals("stop")){
            if(!active&&!preparing&&learning&&match!=null){
                // A disconnect can lose the original end packet. Request the
                // durable client receipt again; never clear learning blindly.
                send(Map.of("type","end","reason","operator-stop-recovery","winner","","hadFrames",true));
            }else finish("operator-stop",null);
            sender.sendMessage("§b已停止 WaveDogSon 对战，轨迹保存后开放入口。");return true;}
        if(!sub.equals("duel")||args.length!=2){sender.sendMessage("/WaveDogSon duel 玩家名 | kit 玩家名 | stop | status");return true;}
        if(active||preparing||learning){sender.sendMessage("§e请先结束当前对局并等待学习汇总。");return true;}
        Player target=Bukkit.getPlayerExact(args[1]), bot=bot();
        if(bot==null||!ready||System.currentTimeMillis()-heartbeat>5000){sender.sendMessage("§cWaveDogSon 协议客户端或共享模型尚未就绪。");return true;}
        if(target==null||target==bot||target.isDead()||target.getName().startsWith("NBot")
            ||target.getGameMode()!=GameMode.SURVIVAL||!authenticated(target)||!authenticated(bot)){
            sender.sendMessage("§c目标须为已登录、存活的生存模式真人玩家。");return true;}
        Player brother=Bukkit.getPlayerExact("WaveDogBrother");
        if(busyMain(target)||brother!=null&&(brother==target||brother.hasMetadata("wavedog-duel-owner"))){
            sender.sendMessage("§e已有对局，请先结束该局。");return true;
        }
        Location at=startLocation(target);
        if(at==null){sender.sendMessage("§c附近没有安全站位，请在空旷平地发起对战。");return true;}
        match=UUID.randomUUID().toString();opponent=target.getName();intents.clear();actual=null;
        World arena=Bukkit.getWorld("world");int removed=0;
        if(arena!=null)for(Entity entity:arena.getEntities()){
            if(!(entity instanceof Item)&&!(entity instanceof ExperienceOrb))continue;
            Location l=entity.getLocation();
            if(l.getX()<990||l.getX()>1039||l.getZ()<990||l.getZ()>1039||l.getY()<219||l.getY()>240)continue;
            entity.remove();removed++;
        }
        record("arena_cleanup",Map.of("phase","prepare","removed",removed));
        Location humanAt=new Location(at.getWorld(),2029-at.getX(),221,2029-at.getZ());
        humanAt.setYaw((float)Math.toDegrees(Math.atan2(-(at.getX()-humanAt.getX()),at.getZ()-humanAt.getZ())));
        equipBot(bot);humanKit(target);
        // Teleports and glass are referee setup; never combat movement.
        if(!target.teleport(humanAt)||!bot.teleport(at)){
            sender.sendMessage("§c准备传送失败，未开始对战。");return true;
        }
        for(Player player:new Player[]{bot,target}){
            var states=new ArrayList<org.bukkit.block.BlockState>();Location center=player.getLocation();
            for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++)for(int dy=0;dy<=3;dy++){
                if(dy<3&&dx==0&&dz==0)continue;
                var block=center.clone().add(dx,dy,dz).getBlock();
                states.add(block.getState());block.setType(Material.GLASS,false);
            }
            player.setMetadata("wavedog-preparation-cage",new org.bukkit.metadata.FixedMetadataValue(this,states));
            player.setMetadata("wavedog-duel-owner",new org.bukkit.metadata.FixedMetadataValue(this,BOT));
            player.sendTitle("§e10","§f玻璃罩将在倒计时结束后消失",0,25,0);
        }
        preparedAt=Bukkit.getCurrentTick();startAt=preparedAt+200;preparing=true;
        send(Map.of("type","prepare","opponent",opponent,"startAfterTicks",200));
        sender.sendMessage("§bWaveDogSon（独立协议玩家，逐帧记录）将在 10 秒后对战 "+opponent+"。");
        target.sendMessage("§b已安排你对战 WaveDogSon，10 秒玻璃罩准备。使用 /WaveDogSon stop 停止。");
        record("prepare",Map.of("opponent",opponent,"policySha",policySha));return true;
    }
    private boolean participant(Player p){return p.getName().equals(BOT)||p.getName().equals(opponent);}
    @EventHandler(priority=EventPriority.HIGHEST) public void preparationDamage(EntityDamageEvent e){
        if(preparing&&e.getEntity() instanceof Player p&&participant(p))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.MONITOR) public void packet(PrePlayerAttackEntityEvent e){
        if(e.getPlayer().getName().equals(BOT))actual=null;
        if(!active||!e.getPlayer().getName().equals(BOT)||!(e.getAttacked() instanceof Player target)
            ||!target.getName().equals(opponent))return;
        Intent found=intents.values().stream().filter(i->!i.consumed&&i.actualTick<0&&i.target.equals(target.getUniqueId())
            &&Bukkit.getCurrentTick()-i.requested<=2).max(Comparator.comparingLong(i->i.id)).orElse(null);
        if(found==null){record("unclaimed_attack_packet",Map.of("target",target.getName()));return;}
        found.actualTick=Bukkit.getCurrentTick();if(e.willAttack())actual=found;
        send(Map.of("type","attack_packet","attackId",found.id,"kind",found.kind,"willAttack",e.willAttack()));
        record("attack_packet",Map.of("attackId",found.id,"kind",found.kind,"target",target.getName(),"willAttack",e.willAttack()));
    }
    @EventHandler(priority=EventPriority.MONITOR) public void damage(EntityDamageByEntityEvent e){
        if(!active||!(e.getEntity() instanceof Player victim)||!participant(victim))return;
        Player attacker=e.getDamager() instanceof Player p?p:e.getDamager() instanceof Projectile shot&&shot.getShooter() instanceof Player p?p:null;
        if(attacker==null||!participant(attacker)||attacker==victim)return;
        boolean melee=e.getDamager() instanceof Player;
        double shield=e.isApplicable(EntityDamageEvent.DamageModifier.BLOCKING)?e.getDamage(EntityDamageEvent.DamageModifier.BLOCKING):0;
        if(melee&&!e.isCancelled()&&victim.getName().equals(BOT)&&shield<-.001){
            var block=Map.<String,Object>of("type","blocked_melee","attacker",attacker.getName(),"blockId",Bukkit.getCurrentTick(),"shieldDisabled",victim.hasCooldown(Material.SHIELD));
            send(block);record("blocked_melee",block);
        }
        long id=-1;
        if(melee&&attacker.getName().equals(BOT)&&actual!=null&&!actual.consumed&&actual.target.equals(victim.getUniqueId())
            &&Bukkit.getCurrentTick()-actual.actualTick<=1){id=actual.id;actual.consumed=true;}
        var row=new LinkedHashMap<String,Object>();row.put("type","damage");row.put("attacker",attacker.getName());row.put("victim",victim.getName());
        row.put("amount",e.getFinalDamage());row.put("cancelled",e.isCancelled());row.put("melee",melee);row.put("attackId",id);
        row.put("nativeCritical",e.isCritical());row.put("shieldModifier",shield);
        send(row);record("damage",row);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void disable(PlayerShieldDisableEvent e){
        if(active&&e.getPlayer().getName().equals(BOT)){
            send(Map.of("type","shield_disabled","cooldownTicks",e.getCooldown()));
            record("shield_disabled",Map.of("cooldownTicks",e.getCooldown()));
        }
    }
    @EventHandler public void death(PlayerDeathEvent e){
        if(!active||!participant(e.getEntity()))return;
        e.setKeepInventory(true);e.getDrops().clear();e.setKeepLevel(true);e.setDroppedExp(0);
        finish("death",e.getEntity().getName().equals(BOT)?opponent:BOT);
    }
    @EventHandler public void quit(PlayerQuitEvent e){if((active||preparing)&&participant(e.getPlayer()))finish("disconnect",null);
        if(e.getPlayer().getName().equals(BOT))ready=false;}
    @EventHandler(priority=EventPriority.HIGHEST) public void respawn(PlayerRespawnEvent e){
        if(e.getPlayer().getName().equals(BOT))ready=false;
        for(var value:e.getPlayer().getMetadata("wavedog-return-after-duel"))
            if(value.getOwningPlugin()==this&&value.value() instanceof Location at)e.setRespawnLocation(at);
        e.getPlayer().removeMetadata("wavedog-return-after-duel",this);
    }
    private void installReservation(){
        mainCommand=Bukkit.getPluginCommand("wavedog_punengbho");
        if(mainCommand==null)throw new IllegalStateException("Main WaveDog command missing");
        originalMain=mainCommand.getExecutor();
        wrappedMain=(sender,cmd,label,args)->{
            if(args.length==2&&args[0].equalsIgnoreCase("duel")){
                Player target=Bukkit.getPlayerExact(args[1]);
                if(target!=null&&(active||preparing||learning)&&participant(target)){
                    sender.sendMessage("§e该玩家已在 WaveDogson 对局中，请等本局结束。");return true;
                }
            }
            return originalMain.onCommand(sender,cmd,label,args);
        };
        mainCommand.setExecutor(wrappedMain);
    }
    private boolean busyMain(Player target){
        var core=Bukkit.getPluginManager().getPlugin("PunengbhoProtocolCore");
        if(core==null)return false;
        try{
            var a=core.getClass().getDeclaredField("active");var p=core.getClass().getDeclaredField("preparing");
            var l=core.getClass().getDeclaredField("learning");
            var o=core.getClass().getDeclaredField("opponent");a.setAccessible(true);p.setAccessible(true);l.setAccessible(true);o.setAccessible(true);
            return (a.getBoolean(core)||p.getBoolean(core)||l.getBoolean(core))&&(target.getName().equals(o.get(core))||target.getName().equals("WaveDog"));
        }catch(ReflectiveOperationException error){return true;}
    }
    private void releaseReservation(){
        for(Player p:Bukkit.getOnlinePlayers())p.removeMetadata("wavedog-duel-owner",this);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void isolateDuel(EntityDamageByEntityEvent e){
        if(!active&&!preparing||!(e.getEntity() instanceof Player victim))return;
        Player attacker=e.getDamager() instanceof Player p?p:e.getDamager() instanceof Projectile shot&&shot.getShooter() instanceof Player p?p:null;
        if(attacker!=null&&(participant(victim)||participant(attacker))&&!(participant(victim)&&participant(attacker)))e.setCancelled(true);
    }

}
