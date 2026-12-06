package local.wavedog.nativecontrol;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.phys.*;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.RespawnAnchor;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.*;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Candidate analysis and ordinary player interactions for Father. */
final class CrystalActions {
    private static final int FLOOR=221;
    private static final String TAG="wavedog-father-crystal";
    private static final Map<NativeControl.Actor,Bout> BOUTS=new WeakHashMap<>();
    private static final BlockFace[] SIDES={BlockFace.NORTH,BlockFace.SOUTH,BlockFace.WEST,BlockFace.EAST};
    private static final BlockFace[] SUPPORTS={BlockFace.DOWN,BlockFace.NORTH,BlockFace.SOUTH,BlockFace.WEST,BlockFace.EAST,BlockFace.UP};
    private static final double[][] TOP_AIMS={{.5,.5},{.12,.12},{.12,.88},{.88,.12},{.88,.88}};

    private static final class Bout {
        final String match;
        final Set<Block> placedBlocks=new LinkedHashSet<>();
        final Set<Block> opponentObsidian=new HashSet<>();
        final CrystalPositioning positioning=new CrystalPositioning();
        int decidedTick=-1,pearlUntil=-1,pearlRetry=-1,escapePearlUntil=-1;
        int lastTacticalPearlTick=-1000,lastWallPearlTick=-1000;
        Location lastTacticalPearlOrigin,lastWallPearlOrigin;
        Location miningEnemyPosition;
        Location diveExit;
        int miningObservedTick=-1000, miningClosingTicks;
        double miningClosingSpeed;
        int observedThreatTick=-1;
        int swordClearSince=-1, closeUntil=-1;
        BlastThreat observedThreat;
        boolean hold, swordControl;
        UhcTools.Route lastStride;
        int lastStrideTick=-1000;
        List<Double> blastStride;
        Block reclaimBlock;
        Location anchorMiningStand;
        final Map<Item,Integer> minedDrops=new LinkedHashMap<>();
        final Map<String,Integer> pickups=new LinkedHashMap<>();
        UhcTools.Route waitRoute;
        int appleReturnSlot=-1,appleCount;
        Block pendingAnchor,failedAnchor,opponentAnchor,lastShelterAnchor,shelterFoot;
        Block sealedHead;
        int pendingUntil,retryAnchorAt,opponentAnchorUntil;
        Location shelterStand;
        int shelterCheckAt,shelterFollowUntil,shelterSealedAt;
        Vec3 shelterPressure,firingAnchor;
        int shelterPressureUntil;
        Vec3 lastEnemyBlast;
        int lastEnemyBlastTick=-1000, repeatedBlasts;
        Vec3 lastRetreatedBlast;
        int retreatUntil=-1,retreatReadyAt=-1,retreatSeenAt=-1,counterUntil=-1;
        int pearlContactUntil=-1;
        Location shelterFlank;
        Bout(String match){this.match=match;}
    }
    private record Click(Location aim,BlockHitResult hit){}
    private record CrystalHit(EnderCrystal crystal,Location look,BlastDamage.Score score){}
    private record PearlLanding(Location position,Location impact,int ticks){}
    private record PursuitPearl(Location look,PearlLanding landing,Block blast,boolean anchor,float score){}
    record BlastThreat(Vec3 origin,boolean anchor,float damage,boolean placed){}
    private record PlacedAnchor(Block block,BlastDamage.Score damage){}
    private record BlastRun(Vector heading,float damage){}
    private record EscapePearl(Location look,PearlLanding landing,float damage){}
    private record ShelterAnchor(Block anchor,Block cover,BlastDamage.Score damage){}
    private record ShelterPearl(Location look,PearlLanding landing,ShelterAnchor attack,double score){}
    private record BlastCandidate(Block block,Block cover,Vec3 origin,BlastDamage.Score damage,float value){}
    private record BlastPressure(float score,float retreatDamage,float followUp,String action){}

    static boolean arenaColumn(Location p){
        return p.getWorld().getName().equals("world")&&p.getX()>=992&&p.getX()<1037
            &&p.getZ()>=992&&p.getZ()<1037;
    }
    private static boolean inside(Location p){
        return arenaColumn(p)&&p.getY()>=FLOOR&&p.getY()<225;
    }
    static boolean combatCell(Location p){
        var world=p.getWorld();
        if(arenaColumn(p))return inside(p);
        return p.getBlockY()>=world.getMinHeight()&&p.getBlockY()<world.getMaxHeight()
            &&world.isChunkLoaded(p.getBlockX()>>4,p.getBlockZ()>>4);
    }
    static Map<String,Object> observation(NativeControl.Actor actor,Player opponent,int tick){
        var p=actor.player();int totems=0;
        for(var item:p.getInventory().getContents())if(item!=null&&item.getType()==Material.TOTEM_OF_UNDYING)totems+=item.getAmount();
        boolean arena=inside(p.getLocation())&&inside(opponent.getLocation());
        boolean anchor=anchorReady(actor);
        boolean crystal=amount(p,2,Material.END_CRYSTAL)>0;
        var bout=bout(actor);
        boolean pending=tick<=bout.pendingUntil
            &&bout.pendingAnchor!=null&&bout.pendingAnchor.getBlockData() instanceof RespawnAnchor charged
            &&(charged.getCharges()>0||amount(p,6,Material.GLOWSTONE)>0);
        var own=p.getLocation();
        var enemy=opponent.getLocation();
        boolean activeGround=own.getWorld()==enemy.getWorld()&&combatCell(own)&&combatCell(enemy);
        boolean outOfExplosives=!crystal&&!anchor&&!pending;
        boolean swordOnly=false;
        if(activeGround&&amount(p,0,Material.NETHERITE_SWORD)>0){
            double distance=own.distanceSquared(enemy);
            if(outOfExplosives||distance<=16&&p.hasLineOfSight(opponent)){
                bout.observedThreat=blastThreat(p,opponent,bout,tick);
                bout.observedThreatTick=tick;
                swordOnly=bout.observedThreat==null&&(distance>25||!opponentBlastWindow(opponent,p));
            }
        }
        if(!swordOnly)bout.swordClearSince=-1;
        else if(bout.swordClearSince<0)bout.swordClearSince=tick;
        return Map.of("inArena",arena,"anchorReady",anchor,"crystalReady",crystal,"totems",totems,
            "swordOnly",swordOnly&&tick-bout.swordClearSince>=2);
    }

    private static boolean opponentBlastWindow(Player attacker,Player target){
        var own=attacker.getLocation();
        var enemy=target.getLocation();
        boolean anchors=NativeControl.has(attacker,Material.RESPAWN_ANCHOR)
            &&NativeControl.has(attacker,Material.GLOWSTONE)&&!attacker.hasCooldown(Material.RESPAWN_ANCHOR);
        if(anchors&&select(attacker,target,true,null,own,enemy,null,true)!=null)return true;
        return NativeControl.has(attacker,Material.END_CRYSTAL)&&!attacker.hasCooldown(Material.END_CRYSTAL)
            &&select(attacker,target,false,null,own,enemy,null,true)!=null;
    }
    static boolean enclosed(Location feet){
        var world=feet.getWorld();
        var body=feet.clone().add(0,.6,0);
        int walls=coverSides(world,body);
        if(walls>=3)return true;
        if(feet.getY()>FLOOR+.4&&feet.getY()<=FLOOR+1.3){
            var atFloor=body.clone();atFloor.setY(FLOOR+.6);
            if(coverSides(world,atFloor)>=3)return true;
        }
        return walls>=2&&world.rayTraceBlocks(feet.clone().add(0,1.65,0),
            new Vector(0,1,0),1.25,FluidCollisionMode.NEVER,true)!=null;
    }
    private static int coverSides(World world,Location body){
        int walls=0;
        for(BlockFace side:SIDES)
            if(world.rayTraceBlocks(body,side.getDirection(),1.7,FluidCollisionMode.NEVER,true)!=null)walls++;
        return walls;
    }
    private static Bout bout(NativeControl.Actor actor){
        var current=BOUTS.get(actor);
        if(current==null||!Objects.equals(actor.match,current.match)){
            current=new Bout(actor.match);
            BOUTS.put(actor,current);
        }
        return current;
    }
    static boolean arenaDebris(Block block){
        return combatCell(block.getLocation())&&switch(block.getType()){
            case OBSIDIAN,GLOWSTONE,RESPAWN_ANCHOR -> true;
            default -> false;
        };
    }
    static boolean trackedDebris(NativeControl.Actor actor,Block block){
        return arenaDebris(block)&&bout(actor).placedBlocks.contains(block);
    }

    static boolean anchorMayBeMined(Player player,Player opponent,Block block){
        if(!(block.getBlockData() instanceof RespawnAnchor anchor))return true;
        return (anchor.getCharges()==0&&!NativeControl.has(opponent,Material.GLOWSTONE))
            ||aimBlock(opponent,block,false)==null
            ||BlastDamage.exposureDamage(player,center(block,.5),true,null)<=.75f;
    }

    static void placed(NativeControl.Actor actor,Block block,boolean opponent,int tick){
        if(!arenaDebris(block))return;
        var bout=bout(actor);
        bout.observedThreatTick=-1;
        bout.positioning.terrainChanged(tick);
        bout.placedBlocks.add(block);
        if(opponent&&block.getType()==Material.OBSIDIAN)bout.opponentObsidian.add(block);
        else bout.opponentObsidian.remove(block);
        if(opponent&&block.getType()==Material.RESPAWN_ANCHOR){
            bout.opponentAnchor=block;
            bout.opponentAnchorUntil=tick+10;
        }
    }
    static void minedDrops(NativeControl.Actor actor,Block block,List<Item> drops,int tick){
        var bout=bout(actor);
        if(!bout.placedBlocks.remove(block))return;
        bout.opponentObsidian.remove(block);
        for(var drop:drops)bout.minedDrops.put(drop,tick+100);
    }

    static void pickedMinedDrop(NativeControl.Actor actor,Item drop,int remaining){
        var bout=bout(actor);
        if(!bout.minedDrops.containsKey(drop))return;
        var stack=drop.getItemStack();
        int taken=stack.getAmount()-remaining;
        if(taken>0)bout.pickups.merge(stack.getType().getKey().getKey(),taken,Integer::sum);
        if(remaining==0)bout.minedDrops.remove(drop);
    }
    static void incomingAnchorHit(NativeControl.Actor actor,Location location,int tick){
        var bout=bout(actor);
        var point=new Vec3(location.getX(),location.getY(),location.getZ());
        if(!point.equals(bout.firingAnchor)){
            bout.repeatedBlasts=bout.lastEnemyBlast!=null&&tick-bout.lastEnemyBlastTick<=55
                &&point.distanceToSqr(bout.lastEnemyBlast)<=9?bout.repeatedBlasts+1:1;
            bout.lastEnemyBlast=point;
            bout.lastEnemyBlastTick=tick;
            rememberPressure(bout,point,tick);
            bout.counterUntil=tick+45;
        }
    }
    private static void rememberPressure(Bout bout,Vec3 origin,int tick){
        if(bout.shelterPressure==null||bout.shelterPressure.distanceToSqr(origin)>2.25)bout.shelterFlank=null;
        bout.shelterPressure=origin;
        bout.shelterPressureUntil=tick+75;
    }

    private static boolean anchorReady(NativeControl.Actor actor){
        var p=actor.player();return amount(p,5,Material.RESPAWN_ANCHOR)>0&&amount(p,6,Material.GLOWSTONE)>0
            &&!RespawnAnchorBlock.canSetSpawn(actor.handle.level(),position(p.getLocation().getBlock()));
    }

    static void pearlLanded(NativeControl.Actor actor){
        Bout bout=BOUTS.get(actor);
        if(bout==null||!Objects.equals(bout.match,actor.match))return;
        if(bout.escapePearlUntil>=0){bout.escapePearlUntil=-1;return;}
        bout.pearlUntil=-1;
        bout.decidedTick=-1;
    }

    static boolean equipTotem(Player player){
        var inventory=player.getInventory();
        var offhand=inventory.getItemInOffHand();
        if(offhand.getType()==Material.TOTEM_OF_UNDYING)return false;
        int slot=inventory.first(Material.TOTEM_OF_UNDYING);
        if(slot<0||slot>=36)return false;
        // A main-hand food action can continue while the offhand is refilled.
        if(player.hasActiveItem()&&(player.getActiveItemHand()==org.bukkit.inventory.EquipmentSlot.OFF_HAND
            ||slot==inventory.getHeldItemSlot()))player.clearActiveItem();
        var totem=inventory.getItem(slot);
        inventory.setItem(slot,offhand.getType().isAir()?null:offhand);
        inventory.setItemInOffHand(totem);
        return true;
    }

    private static Vec3 center(Block block,double y){return new Vec3(block.getX()+.5,block.getY()+y,block.getZ()+.5);}
    private static List<Integer> coordinates(Block block){return block==null?List.of():List.of(block.getX(),block.getY(),block.getZ());}
    private static boolean emptyPlacement(Block block){
        if(!combatCell(block.getLocation())||!block.getType().isAir())return false;
        return block.getWorld().getNearbyEntities(new org.bukkit.util.BoundingBox(block.getX(),block.getY(),block.getZ(),
            block.getX()+1,block.getY()+1,block.getZ()+1),e->e instanceof LivingEntity||e instanceof EnderCrystal).isEmpty();
    }
    private static boolean canPlace(Block block){
        return block.getRelative(BlockFace.DOWN).getType().isSolid()&&emptyPlacement(block);
    }
    private static double range(Player player){return Objects.requireNonNull(player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE)).getValue();}
    private static Click aimBlock(Player player,Block block,boolean top){
        return aimBlock(player.getEyeLocation(),range(player),block,top,null);
    }
    private static Click aimBlock(Location eye,double range,Block block,boolean top,Block cover){
        if(!top){
            var side=aimBlock(eye,range,block,.5,.5,.5,false,cover);
            if(side!=null)return side;
        }
        for(var offset:TOP_AIMS){
            var click=aimBlock(eye,range,block,offset[0],.999,offset[1],top,cover);
            if(click!=null)return click;
        }
        return null;
    }
    private static Click aimBlock(Location eye,double range,Block block,double x,double y,double z,boolean top,Block cover){
        var spot=block.getLocation().add(x,y,z);
        if(cover!=null&&blocksRay(eye,cover,new Vec3(spot.getX(),spot.getY(),spot.getZ())))return null;
        var aim=eye.clone().setDirection(spot.toVector().subtract(eye.toVector()));
        var hit=eye.getWorld().rayTraceBlocks(eye,aim.getDirection(),range,FluidCollisionMode.NEVER,true);
        if(hit==null||!block.equals(hit.getHitBlock())||top&&hit.getHitBlockFace()!=BlockFace.UP)return null;
        var at=hit.getHitPosition();var face=hit.getHitBlockFace();
        var faceNms=Direction.valueOf(face.name());
        return new Click(aim,new BlockHitResult(new Vec3(at.getX(),at.getY(),at.getZ()),faceNms,position(block),false));
    }
    private static Click placementClick(Location eye,double reach,Block cell,Block cover,Block second){
        return placementClick(eye,reach,cell,cover,second,false);
    }
    private static Click placementClick(Location eye,double reach,Block cell,Block cover,Block second,boolean allowAnchorSupport){
        for(BlockFace side:SUPPORTS){
            Block support=cell.getRelative(side);
            if(!support.getType().isSolid()||!allowAnchorSupport&&support.getType()==Material.RESPAWN_ANCHOR)continue;
            var face=side.getOppositeFace();
            for(var sample:TOP_AIMS){
                double x=side.getModX()!=0?.5-side.getModX()*.499:sample[0];
                double y=side.getModY()!=0?.5-side.getModY()*.499:sample[1];
                double z=side.getModZ()!=0?.5-side.getModZ()*.499:side.getModX()!=0?sample[0]:sample[1];
                if(second!=null&&blocksRay(eye,second,new Vec3(support.getX()+x,support.getY()+y,support.getZ()+z)))continue;
                var click=aimBlock(eye,reach,support,x,y,z,false,cover);
                if(click!=null&&click.hit().getDirection().name().equals(face.name()))return click;
            }
        }
        return null;
    }
    private static boolean place(NativeControl.Actor actor,int slot,Material material,Block cell){
        Player player=actor.player();
        return emptyPlacement(cell)&&click(actor,slot,material,
            placementClick(player.getEyeLocation(),range(player),cell,null,null))==1&&cell.getType()==material;
    }
    private static BlockPos position(Block b){return new BlockPos(b.getX(),b.getY(),b.getZ());}
    private static Vec3 eye(Player player){var l=player.getEyeLocation();return new Vec3(l.getX(),l.getY(),l.getZ());}
    private static boolean blocksRay(Location start,Block cover,Vec3 target){
        var cube=BlastDamage.cube(cover);var eye=new Vec3(start.getX(),start.getY(),start.getZ());
        return cube.contains(eye)||cube.clip(eye,target).isPresent();
    }
    private static int amount(Player player,int slot,Material expected){
        var item=player.getInventory().getItem(slot);
        return item!=null&&item.getType()==expected?item.getAmount():0;
    }
    private static int click(NativeControl.Actor actor,int slot,Material material,Block block,boolean top){
        return click(actor,slot,material,aimBlock(actor.player(),block,top));
    }
    private static int click(NativeControl.Actor actor,int slot,Material material,Click aim){
        Player player=actor.player();var inv=player.getInventory();int before=amount(player,slot,material);
        if(aim==null||before==0||player.getGameMode()!=GameMode.SURVIVAL||player.hasCooldown(material))return 0;
        int previous=inv.getHeldItemSlot();inv.setHeldItemSlot(slot);player.setRotation(aim.aim().getYaw(),aim.aim().getPitch());
        try{actor.handle.gameMode.useItemOn(actor.handle,actor.handle.level(),actor.handle.getMainHandItem(),InteractionHand.MAIN_HAND,aim.hit());}
        finally{inv.setHeldItemSlot(previous);}
        return before-amount(player,slot,material);
    }

    static boolean safeAttack(BlastDamage.Score score,Player player,Player opponent){
        return score.worthwhile(player,opponent)&&!urgentBlast(score.self(),effectiveHealth(player));
    }

    private static Block select(Player player,Player opponent,boolean anchor,Block excluded){
        return select(player,opponent,anchor,excluded,player.getLocation(),opponent.getLocation());
    }
    private static Block select(Player player,Player opponent,boolean anchor,Block excluded,Location own,Location enemy){
        return select(player,opponent,anchor,excluded,own,enemy,null);
    }

    static float safeBlastValue(Player player,Player opponent,Location own,Location enemy,boolean anchor,boolean crystal){
        float best=0;
        for(boolean useAnchor:new boolean[]{true,false}){
            if(useAnchor?!anchor:!crystal)continue;
            var cell=select(player,opponent,useAnchor,null,own,enemy);
            if(cell==null)continue;
            var cover=!useAnchor&&cell.isEmpty()?cell:null;
            var score=BlastDamage.estimate(player,opponent,center(cell,useAnchor?.5:1),useAnchor,cover,own,enemy);
            if(score.self()<=2.5f&&score.self()<effectiveHealth(player)-3&&safeAttack(score,player,opponent))
                best=Math.max(best,score.value());
        }
        return best;
    }

    private static Block select(Player player,Player opponent,boolean anchor,Block excluded,Location own,Location enemy,Block roof){
        return select(player,opponent,anchor,excluded,own,enemy,roof,false);
    }

    private static Block select(Player player,Player opponent,boolean anchor,Block excluded,Location own,Location enemy,
                                Block roof,boolean checkThreat){
        return select(player,opponent,anchor,excluded,own,enemy,roof,checkThreat,null);
    }

    private static Block select(Player player,Player opponent,boolean anchor,Block excluded,Location own,Location enemy,
                                Block roof,boolean checkThreat,Map<String,Object> receipt){
        var start=own.clone().add(0,player.getEyeHeight(),0);
        var eye=new Vec3(start.getX(),start.getY(),start.getZ());
        var world=player.getWorld();
        var ownBox=player.getBoundingBox().clone().shift(own.toVector().subtract(player.getLocation().toVector()));
        var enemyBox=opponent.getBoundingBox().clone().shift(enemy.toVector().subtract(opponent.getLocation().toVector()));
        double reach=range(player);
        int radius=anchor?2:1;
        boolean arena=arenaColumn(own);
        int bottom=arena?(anchor?FLOOR:FLOOR-1):Math.max(world.getMinHeight(),own.getBlockY()-2);
        int top=arena?(anchor?224:Math.min(223,roof==null?Math.max(own.getBlockY(),enemy.getBlockY()):roof.getY()))
            :Math.min(world.getMaxHeight()-1,own.getBlockY()+3);
        if(checkThreat&&!anchor&&arena)top=223;
        boolean hasBase=checkThreat?NativeControl.has(player,Material.OBSIDIAN):amount(player,1,Material.OBSIDIAN)>0;
        float baseCost=anchor||checkThreat?0:materialStock(player,Material.OBSIDIAN)<=12?2.5f:.35f;
        var candidates=new LinkedHashSet<Block>();
        for(int y=bottom;y<=top;y++){
            for(int dx=-radius;dx<=radius;dx++)for(int dz=-radius;dz<=radius;dz++)
                candidates.add(world.getBlockAt(enemy.getBlockX()+dx,y,enemy.getBlockZ()+dz));
            for(var side:SIDES)for(int distance=1;distance<=3;distance++)
                candidates.add(world.getBlockAt(own.getBlockX()+side.getModX()*distance,y,own.getBlockZ()+side.getModZ()*distance));
        }
        if(checkThreat){
            int search=(int)Math.min(6,Math.ceil(reach));
            for(int y=bottom;y<=top;y++)for(int dx=-search;dx<=search;dx++)for(int dz=-search;dz<=search;dz++)
                candidates.add(world.getBlockAt(own.getBlockX()+dx,y,own.getBlockZ()+dz));
        }
        Block best=null;
        float value=0;
        var shortlist=receipt==null?null:new ArrayList<BlastCandidate>();
        for(var block:candidates){
            if(block.equals(excluded)||eye.distanceToSqr(center(block,.5))>(reach+1)*(reach+1))continue;
            boolean readyBase=!anchor&&(block.getType()==Material.OBSIDIAN||block.getType()==Material.BEDROCK);
            if(!combatCell(block.getLocation())&&!(readyBase&&block.getY()==FLOOR-1&&arenaColumn(block.getLocation())))continue;
            Block hypotheticalBase=null;
            if(anchor){
                if(!emptyPlacement(block)||ownBox.overlaps(BoundingBox.of(block))||enemyBox.overlaps(BoundingBox.of(block))
                    ||checkThreat&&RespawnAnchorBlock.canSetSpawn(((CraftPlayer)player).getHandle().level(),position(block))
                    ||placementClick(start,reach,block,null,null,checkThreat)==null)continue;
            }else{
                var below=block.getRelative(BlockFace.DOWN);
                if(readyBase){
                    if(aimBlock(start,reach,block,false,null)==null)continue;
                }else{
                    if(!hasBase||!canPlace(block)||ownBox.overlaps(BoundingBox.of(block))
                        ||enemyBox.overlaps(BoundingBox.of(block))
                        ||aimBlock(start,reach,below,true,null)==null)continue;
                    hypotheticalBase=block;
                }
                var spawn=block.getRelative(BlockFace.UP);
                var cube=BlastDamage.cube(spawn).expandTowards(0,1,0);
                var entitySpace=new BoundingBox(cube.minX,cube.minY,cube.minZ,cube.maxX,cube.maxY,cube.maxZ);
                var crystalBox=new BoundingBox(cube.minX-.5,cube.minY,cube.minZ-.5,cube.maxX+.5,cube.maxY,cube.maxZ+.5);
                if(!spawn.getType().isAir()||enemyBox.overlaps(entitySpace)||ownBox.overlaps(entitySpace)
                    ||!world.getNearbyEntities(entitySpace).isEmpty()
                    ||NativeControl.sonMeleeLook(start,crystalBox,3)==null)continue;
            }
            if(checkThreat){
                if(BlastDamage.exposureDamage(opponent,center(block,anchor?.5:1),anchor,hypotheticalBase,enemy)>0)return block;
                continue;
            }
            var score=BlastDamage.estimate(player,opponent,center(block,anchor?.5:1),anchor,hypotheticalBase,own,enemy);
            if(roof!=null){
                if(!canBlastRoof(roof,center(block,1),score,player))continue;
                float opening=6+score.target()*.25f-score.self()-(float)center(block,1).distanceTo(center(roof,.5))*.2f;
                if(opening>value){best=block;value=opening;}
            }else if(safeAttack(score,player,opponent)){
                float candidate=score.value()-(hypotheticalBase==null?0:baseCost);
                if(best==null||candidate>value){best=block;value=candidate;}
                if(shortlist!=null)shortlist.add(new BlastCandidate(block,hypotheticalBase,
                    center(block,anchor?.5:1),score,candidate));
            }
        }
        if(shortlist!=null&&shortlist.size()>1){
            shortlist.sort(Comparator.comparingDouble(BlastCandidate::value).reversed());
            var options=shortlist.subList(0,Math.min(4,shortlist.size()));
            var exits=blastResponses(player,opponent,own,enemy);
            BlastPressure choice=null;
            for(var option:options){
                var scored=blastPressure(player,opponent,own,enemy,anchor,option,options,exits);
                if(choice==null||scored.score()>choice.score()){
                    choice=scored;
                    best=option.block();
                }
            }
            if(choice!=null)receipt.put("blastPressure",Map.of("type",anchor?"anchor":"crystal",
                "block",coordinates(best),"score",choice.score(),"retreatDamage",choice.retreatDamage(),
                "followUp",choice.followUp(),"opponentAction",choice.action(),"exits",exits.size()));
        }
        return best;
    }

    private static List<Location> blastResponses(Player player,Player opponent,Location own,Location enemy){
        var exits=new ArrayList<Location>();
        if(!opponent.isOnGround())return exits;
        var away=enemy.toVector().subtract(own.toVector()).setY(0);
        if(away.lengthSquared()<.01)away=player.getEyeLocation().getDirection().setY(0).multiply(-1);
        if(away.lengthSquared()<.01)return exits;
        away.normalize();
        var motion=opponent.getVelocity().setY(0);
        if(motion.lengthSquared()>.045){
            var moving=enemy.clone().add(motion.multiply(2.5));
            if(legalBlastResponse(opponent,moving))exits.add(moving);
        }
        for(int turn:new int[]{0,50,-50,95,-95}){
            var next=enemy.clone().add(away.clone().rotateAroundY(Math.toRadians(turn)).multiply(.85));
            if(legalBlastResponse(opponent,next))exits.add(next);
        }
        return exits;
    }

    private static boolean legalBlastResponse(Player opponent,Location next){
        return combatCell(next)&&next.clone().subtract(0,.2,0).getBlock().getType().isSolid()
            &&UhcTools.crystalEscapePath(opponent,next);
    }

    private static BlastPressure blastPressure(Player player,Player opponent,Location own,Location enemy,boolean anchor,
                                               BlastCandidate first,List<BlastCandidate> options,List<Location> exits){
        var active=opponent.getActiveItem().getType();
        String action=active==Material.GOLDEN_APPLE||active==Material.ENCHANTED_GOLDEN_APPLE?"eating"
            :opponent.hasActiveItem()?"using-item":"free";
        float worst=Math.min(5,first.damage().target()),worstDamage=first.damage().target(),worstFollow=0;
        boolean spare=amount(player,anchor?5:2,anchor?Material.RESPAWN_ANCHOR:Material.END_CRYSTAL)>1
            &&(!anchor||amount(player,6,Material.GLOWSTONE)>1);
        for(var exit:exits){
            float damage=BlastDamage.estimate(player,opponent,first.origin(),anchor,first.cover(),own,exit).target();
            if(damage>=worst)continue;
            float follow=0;
            if(spare&&damage<1.5f){
                for(var second:options){
                    if(second.origin().distanceToSqr(first.origin())<4||second.cover()!=null)continue;
                    var support=anchor?second.block().getRelative(BlockFace.DOWN):second.block();
                    if(support.getType()!=Material.OBSIDIAN&&support.getType()!=Material.BEDROCK)continue;
                    var score=BlastDamage.estimate(player,opponent,second.origin(),anchor,null,own,exit);
                    if(safeAttack(score,player,opponent))follow=Math.max(follow,Math.min(4,score.value())*.4f);
                }
            }
            float reply=damage+follow;
            if(reply<worst){worst=reply;worstDamage=damage;worstFollow=follow;}
        }
        float commitment=action.equals("eating")?Math.min(.45f,first.damage().target()*.07f):0;
        return new BlastPressure(first.value()+.55f*worst+commitment,worstDamage,worstFollow,action);
    }

    private static boolean finishAnchor(NativeControl.Actor actor,Player opponent,Block anchor,BlastDamage.Score score,
                                        Map<String,Object> receipt){
        return finishAnchor(actor,opponent,anchor,score,receipt,false);
    }

    private static boolean finishAnchor(NativeControl.Actor actor,Player opponent,Block anchor,BlastDamage.Score score,
                                        Map<String,Object> receipt,boolean footAnchor){
        var player=actor.player();
        if(!(anchor.getBlockData() instanceof RespawnAnchor data))return false;
        if(footAnchor&&hurtImmune(opponent))return false;
        if(!anchorDamageAllowed(score,player,opponent,footAnchor))return false;
        if(data.getCharges()==0){
            if(click(actor,6,Material.GLOWSTONE,anchor,false)!=1)return false;
            receipt.put("glowstoneConsumed",1);
            score=BlastDamage.estimate(player,opponent,center(anchor,.5),true,null);
        }
        if(!(anchor.getBlockData() instanceof RespawnAnchor charged)||charged.getCharges()==0)return false;
        if(!anchorDamageAllowed(score,player,opponent,footAnchor))return false;
        receipt.put("anchorDamage",Map.of("self",score.self(),"target",score.target(),"charge",charged.getCharges()));
        var bout=bout(actor);
        boolean practice=actor.match!=null&&actor.match.startsWith("practice-crystal-");
        double selfHealth=player.getHealth(),selfAbsorption=player.getAbsorptionAmount();
        double targetHealth=opponent.getHealth(),targetAbsorption=opponent.getAbsorptionAmount();
        int targetTotems=0;
        if(practice)for(var item:opponent.getInventory().getContents())
            if(item!=null&&item.getType()==Material.TOTEM_OF_UNDYING)targetTotems+=item.getAmount();
        bout.firingAnchor=center(anchor,.5);
        try{click(actor,0,Material.NETHERITE_SWORD,anchor,false);}
        finally{bout.firingAnchor=null;}
        if(anchor.getType()==Material.RESPAWN_ANCHOR)return false;
        bout.positioning.madeContact(Bukkit.getCurrentTick());
        receipt.put("anchorDetonated",true);
        if(practice){
            for(var item:opponent.getInventory().getContents())
                if(item!=null&&item.getType()==Material.TOTEM_OF_UNDYING)targetTotems-=item.getAmount();
            receipt.put("anchorOutcome",Map.of("block",coordinates(anchor),
                "ownHealth",List.of(selfHealth,player.getHealth()),
                "ownAbsorption",List.of(selfAbsorption,player.getAbsorptionAmount()),
                "targetHealth",List.of(targetHealth,opponent.getHealth()),
                "targetAbsorption",List.of(targetAbsorption,opponent.getAbsorptionAmount()),
                "targetTotemConsumed",targetTotems>0));
        }
        return true;
    }

    private static boolean anchorDamageAllowed(BlastDamage.Score score,Player player,Player opponent,boolean footAnchor){
        return footAnchor?score.self()<effectiveHealth(player):safeAttack(score,player,opponent);
    }

    private static boolean hurtImmune(Player opponent){
        return opponent.getNoDamageTicks()>opponent.getMaximumNoDamageTicks()/2;
    }

    private static CrystalHit scoreCrystal(Player player,Player opponent,EnderCrystal crystal){
        return scoreCrystal(player,opponent,crystal,null);
    }

    private static CrystalHit scoreCrystal(Player player,Player opponent,EnderCrystal crystal,Block roof){
        if(crystal.isDead()||NativeControl.reach(player,crystal)>3)return null;
        var at=crystal.getLocation();var score=BlastDamage.estimate(player,opponent,new Vec3(at.getX(),at.getY(),at.getZ()),false,null);
        if(roof==null?!safeAttack(score,player,opponent):!canBlastRoof(roof,new Vec3(at.getX(),at.getY(),at.getZ()),score,player))return null;
        Location start=player.getEyeLocation(),look=NativeControl.sonMeleeLook(start,crystal.getBoundingBox(),3);
        if(look==null)return null;
        RayTraceResult ray=player.getWorld().rayTraceEntities(start,look.getDirection(),3,0,
            entity->entity!=player&&entity.isValid()&&(entity instanceof LivingEntity||entity instanceof EnderCrystal));
        if(ray==null||ray.getHitEntity()!=crystal)return null;
        var obstruction=player.getWorld().rayTraceBlocks(start,look.getDirection(),ray.getHitPosition().distance(start.toVector()),FluidCollisionMode.NEVER,true);
        return obstruction==null?new CrystalHit(crystal,look,score):null;
    }
    private static boolean hitCrystal(NativeControl.Actor actor,CrystalHit hit,int tick,Map<String,Object> receipt){
        if(hit==null||actor.lastDispatchTick==tick)return false;
        Player player=actor.player();actor.lastDispatchTick=tick;
        player.setRotation(hit.look().getYaw(),hit.look().getPitch());player.swingMainHand();player.attack(hit.crystal());
        receipt.put("crystalDamage",Map.of("self",hit.score().self(),"target",hit.score().target()));
        if(!hit.crystal().isDead()&&hit.crystal().isValid())return false;
        bout(actor).positioning.madeContact(tick);
        receipt.put("crystalStruck",true);return true;
    }

    private static boolean throwPearl(NativeControl.Actor actor,Location look){
        Player player=actor.player();
        int before=amount(player,7,Material.ENDER_PEARL);
        if(before==0||player.hasCooldown(Material.ENDER_PEARL))return false;
        var inventory=player.getInventory();
        int previous=inventory.getHeldItemSlot();
        inventory.setHeldItemSlot(7);
        player.setRotation(look.getYaw(),look.getPitch());
        try{
            actor.handle.gameMode.useItem(actor.handle,actor.handle.level(),actor.handle.getMainHandItem(),InteractionHand.MAIN_HAND);
        }finally{
            inventory.setHeldItemSlot(previous);
        }
        return amount(player,7,Material.ENDER_PEARL)==before-1;
    }

    private static boolean pearlAvailable(NativeControl.Actor actor,Bout bout,int tick){
        var player=actor.player();
        return tick>=bout.pearlRetry&&tick>bout.pearlUntil&&tick>bout.escapePearlUntil
            &&amount(player,7,Material.ENDER_PEARL)>0&&!player.hasCooldown(Material.ENDER_PEARL)
            &&!actor.handle.handActionLocked();
    }

    private static boolean launchAttackPearl(NativeControl.Actor actor,Bout bout,Location look,PearlLanding landing,
                                             Block blast,String mode,int tick,Map<String,Object> receipt){
        var origin=actor.player().getLocation();
        UhcTools.stopMining(actor);
        if(!throwPearl(actor,look))return false;
        bout.lastTacticalPearlTick=tick;
        bout.lastTacticalPearlOrigin=origin;
        if(mode.equals("wall-withdrawal")){
            bout.lastWallPearlTick=tick;
            bout.lastWallPearlOrigin=origin;
        }
        bout.pearlUntil=tick+landing.ticks()+4;
        var at=landing.position();
        receipt.put("pearlThrown",true);
        receipt.put("pearlMode",mode);
        receipt.put("pearlPlan",Map.of("landing",List.of(at.getX(),at.getY(),at.getZ()),
            "flightTicks",landing.ticks(),"blast",coordinates(blast)));
        hold(bout,receipt);
        return true;
    }

    static boolean returnsToPearlOrigin(double distanceSquared,int elapsed){
        return elapsed<=80&&distanceSquared<=9;
    }

    private static boolean returnsToPearlOrigin(Location origin,PearlLanding landing,int elapsed){
        return origin!=null&&origin.getWorld()==landing.impact().getWorld()
            &&returnsToPearlOrigin(Math.min(origin.distanceSquared(landing.impact()),
                origin.distanceSquared(landing.position())),elapsed);
    }

    private static boolean attackPearlSavesTime(Player player,Bout bout,PearlLanding landing,int tick){
        if(returnsToPearlOrigin(bout.lastWallPearlOrigin,landing,tick-bout.lastWallPearlTick))return false;
        var from=player.getLocation();
        int walkTicks=(int)Math.ceil(from.distance(landing.impact())/.28);
        return walkTicks>=landing.ticks()+6||!UhcTools.crystalEscapePath(player,landing.impact());
    }

    private static PearlLanding predictPearl(NativeControl.Actor actor,Player opponent,Location look){
        var self=actor.player();var level=actor.handle.level();
        Vec3 start=eye(self).subtract(0,.1,0);
        var direction=look.getDirection();var momentum=actor.handle.getDeltaMovement();
        Vec3 speed=new Vec3(direction.getX(),direction.getY(),direction.getZ()).scale(1.5)
            .add(momentum.x,self.isOnGround()?0:momentum.y,momentum.z);
        var enemy=opponent.getBoundingBox();
        var target=new AABB(enemy.getMinX(),enemy.getMinY(),enemy.getMinZ(),enemy.getMaxX(),enemy.getMaxY(),enemy.getMaxZ()).inflate(.35);
        for(int tick=0;tick<12;tick++){
            speed=speed.subtract(0,.03,0);var end=start.add(speed);
            var hit=level.clip(new ClipContext(start,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,actor.handle));
            if(target.contains(start)||target.clip(start,hit.getLocation()).isPresent())return null;
            if(hit.getType()!=HitResult.Type.MISS){
                var p=hit.getLocation();var landing=new Location(self.getWorld(),start.x,start.y,start.z);
                if(hit.getDirection()!=Direction.UP||!combatCell(landing)||landing.getY()-p.y>1.5
                    ||!landing.getBlock().isPassable()||!landing.clone().add(0,1,0).getBlock().isPassable())return null;
                return new PearlLanding(landing,new Location(self.getWorld(),p.x,p.y+.001,p.z),tick+1);
            }
            start=end;speed=speed.scale(.99);
        }
        return null;
    }

    private static PearlLanding incomingPearl(NativeControl.Actor actor,Player opponent){
        var level=actor.handle.level();
        var enemy=((CraftPlayer)opponent).getHandle();
        var own=actor.player().getLocation();
        PearlLanding nearest=null;
        for(var pearl:level.getEntitiesOfClass(ThrownEnderpearl.class,actor.handle.getBoundingBox().inflate(18),
                projectile->projectile.getOwner()==enemy)){
            Vec3 at=pearl.position(),motion=pearl.getDeltaMovement();
            for(int eta=1;eta<=9;eta++){
                motion=motion.subtract(0,.03,0);
                var end=at.add(motion);
                var hit=level.clip(new ClipContext(at,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,pearl));
                var contact=actor.handle.getBoundingBox().inflate(.2).clip(at,hit.getLocation());
                if(hit.getType()!=HitResult.Type.MISS||contact.isPresent()){
                    var impact=contact.orElse(hit.getLocation());
                    var landing=new Location(own.getWorld(),at.x,at.y,at.z);
                    var point=new Location(own.getWorld(),impact.x,impact.y,impact.z);
                    if((own.distanceSquared(landing)<=30.25||own.distanceSquared(point)<=30.25)
                        &&(nearest==null||eta<nearest.ticks()))nearest=new PearlLanding(landing,point,eta);
                    break;
                }
                at=end;motion=motion.scale(.99);
            }
        }
        return nearest;
    }

    static boolean obsidianMiningWindow(NativeControl.Actor actor,Player opponent,boolean continuing){
        var player=actor.player();
        if(opponent==null||opponent.getWorld()!=player.getWorld())return false;
        double gap=opponent.getLocation().toVector().subtract(player.getLocation().toVector()).setY(0).length();
        var bout=bout(actor);
        return miningDistanceSafe(gap,continuing,bout.miningClosingTicks,bout.miningClosingSpeed)
            &&!nearbyEnemyPearl(actor,opponent);
    }

    static boolean miningDistanceSafe(double gap,boolean continuing,int closingTicks,double closingSpeed){
        double minimum=continuing?9.5:12;
        return gap>=minimum&&(closingTicks<4||gap-closingSpeed*6>=minimum);
    }

    private static void observeMiningApproach(Bout bout,Location own,Location enemy,int tick){
        if(bout.miningObservedTick==tick)return;
        var toward=own.toVector().subtract(enemy.toVector()).setY(0);
        double gained=0;
        if(bout.miningEnemyPosition!=null&&tick-bout.miningObservedTick==1&&toward.lengthSquared()>.01){
            var movement=enemy.toVector().subtract(bout.miningEnemyPosition.toVector()).setY(0);
            gained=movement.dot(toward.normalize());
        }
        if(gained>.075&&gained<1.2){
            bout.miningClosingTicks++;
            bout.miningClosingSpeed=bout.miningClosingTicks==1?gained:.65*bout.miningClosingSpeed+.35*gained;
        }else{
            bout.miningClosingTicks=0;
            bout.miningClosingSpeed=0;
        }
        bout.miningObservedTick=tick;
        bout.miningEnemyPosition=enemy;
    }

    private static boolean nearbyEnemyPearl(NativeControl.Actor actor,Player opponent){
        var enemy=((CraftPlayer)opponent).getHandle();
        return !actor.handle.level().getEntitiesOfClass(ThrownEnderpearl.class,actor.handle.getBoundingBox().inflate(24),
            pearl->pearl.getOwner()==enemy).isEmpty();
    }

    static boolean coveredRearExit(NativeControl.Actor actor,Player opponent,Block block){
        var player=actor.player();
        if(opponent==null||player.getWorld()!=opponent.getWorld()
            ||NativeControl.reach(opponent,player)<3.4||opponent.hasLineOfSight(player))return false;
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var toward=enemy.toVector().subtract(own.toVector()).setY(0);
        var cut=block.getLocation().add(.5,.5,.5).toVector().subtract(own.toVector()).setY(0);
        var bout=bout(actor);
        if(cut.dot(toward)>=0||bout.miningClosingTicks>=4
            &&NativeControl.reach(opponent,player)-bout.miningClosingSpeed*6<3.4)return false;
        var eye=opponent.getEyeLocation();
        var to=player.getEyeLocation().toVector().subtract(eye.toVector());
        var wall=eye.getWorld().rayTraceBlocks(eye,to,to.length(),FluidCollisionMode.NEVER,true);
        return wall!=null&&wall.getHitBlock()!=null&&!wall.getHitBlock().equals(block)&&!nearbyEnemyPearl(actor,opponent);
    }

    private static void preparePearlContact(NativeControl.Actor actor,Bout bout,Player opponent,PearlLanding arrival,
                                            int tick,Map<String,Object> receipt){
        var player=actor.player();
        var inventory=player.getInventory();
        UhcTools.stopMining(actor);
        bout.positioning.prepareContact(tick);
        if(inventory.getHeldItemSlot()!=0&&amount(player,0,Material.NETHERITE_SWORD)>0){
            inventory.setHeldItemSlot(0);
            actor.handle.resetAttackStrengthTicker();
            actor.lastSwitchTick=tick;
        }
        bout.pearlContactUntil=tick+arrival.ticks()+4;
        var point=arrival.impact();
        receipt.put("pearlIntercept",Map.of("ticks",arrival.ticks(),"point",List.of(point.getX(),point.getY(),point.getZ()),
            "charge",player.getCooledAttackStrength(.5f)));
        double speed=opponent.getVelocity().setY(0).lengthSquared();
        var weapon=opponent.getInventory().getItemInMainHand();
        var knockback=org.bukkit.enchantments.Enchantment.KNOCKBACK;
        boolean knockbackRisk=opponent.isSprinting()||speed>.095||weapon.getEnchantmentLevel(knockback)>0;
        if(knockbackRisk&&arrival.ticks()<=3&&player.isOnGround()&&pearlAvailable(actor,bout,tick)
            &&effectiveHealth(player)>BlastDamage.pearlDamage(player)+8){
            var aim=player.getEyeLocation().setDirection(new Vector(0,-1,0));
            var selfLanding=predictPearl(actor,opponent,aim);
            if(selfLanding!=null&&selfLanding.ticks()<=2&&player.getLocation().distanceSquared(selfLanding.impact())<=.65
                &&UhcTools.crystalEscapeLanding(player,player.getLocation())&&throwPearl(actor,aim)){
                bout.pearlRetry=tick+14;
                receipt.put("contactPearl",true);
            }
        }
        var look=point.toVector().subtract(player.getEyeLocation().toVector());
        if(look.lengthSquared()>.01){
            var facing=player.getEyeLocation().setDirection(look);
            player.setRotation(facing.getYaw(),facing.getPitch());
        }
        hold(bout,receipt);
    }
    private static boolean pursuitPearl(NativeControl.Actor actor,Player opponent,Bout bout,Vector velocity,
                                         boolean anchor,boolean crystal,int tick,Map<String,Object> receipt){
        var player=actor.player();
        if(!pearlAvailable(actor,bout,tick)||player.getLocation().distanceSquared(opponent.getLocation())<=9)return false;
        bout.pearlRetry=tick+8;
        var plan=planPursuitPearl(actor,opponent,bout,velocity,anchor,crystal,tick);
        return plan!=null&&launchAttackPearl(actor,bout,plan.look(),plan.landing(),plan.blast(),
            plan.anchor()?"anchor":"crystal",tick,receipt);
    }

    private static PursuitPearl planPursuitPearl(NativeControl.Actor actor,Player opponent,Bout bout,Vector velocity,
                                                  boolean anchor,boolean crystal,int tick){
        var player=actor.player();
        var own=player.getLocation();
        var target=opponent.getLocation();
        var eye=player.getEyeLocation();
        var approach=own.toVector().subtract(target.toVector()).setY(0);
        if(approach.lengthSquared()<.01)return null;
        approach.normalize();
        float pearlCost=BlastDamage.pearlDamage(player);
        if(pearlCost+3>=effectiveHealth(player))return null;
        float current=safeBlastValue(player,opponent,own,target,anchor,crystal);
        PursuitPearl best=null;
        var enemy=((CraftPlayer)opponent).getHandle();
        var motion=velocity==null?opponent.getVelocity():velocity;
        for(int angle:new int[]{0,55,-55,95,-95,145,-145}){
            var goal=target.clone().add(approach.clone().rotateAroundY(Math.toRadians(angle)).multiply(3.15));
            if(!combatCell(goal)||eye.distanceSquared(goal)<1)continue;
            var look=eye.clone().setDirection(goal.toVector().subtract(eye.toVector()));
            var landing=predictPearl(actor,opponent,look);
            if(landing==null||!UhcTools.crystalEscapeLanding(player,landing.position())
                ||!UhcTools.crystalEscapeLanding(player,landing.impact())
                ||!attackPearlSavesTime(player,bout,landing,tick))continue;
            var delta=new Vec3(motion.getX(),opponent.isOnGround()?0:motion.getY(),motion.getZ()).scale(Math.min(4,landing.ticks()));
            if(delta.lengthSqr()>2.25)delta=delta.normalize().scale(1.5);
            var travel=net.minecraft.world.entity.Entity.collideBoundingBox(enemy,delta,enemy.getBoundingBox(),enemy.level(),List.of());
            var projected=target.clone().add(travel.x,travel.y,travel.z);
            double distance=landing.position().distanceSquared(projected);
            if(!combatCell(projected)||!favorableHeight(landing.position(),projected)
                ||distance<4||distance>25||own.distanceSquared(landing.position())<1)continue;
            for(boolean useAnchor:new boolean[]{true,false}){
                if(useAnchor?!anchor:!crystal)continue;
                var base=select(player,opponent,useAnchor,null,landing.position(),projected);
                if(base==null)continue;
                Block newBase=(!useAnchor&&base.getType().isAir())?base:null;
                var damage=BlastDamage.estimate(player,opponent,center(base,useAnchor?.5:1),useAnchor,newBase,
                    landing.position(),projected);
                if(damage.self()+pearlCost+3>=effectiveHealth(player)
                    ||hurtImmune(opponent)&&opponent.getNoDamageTicks()-opponent.getMaximumNoDamageTicks()/2>landing.ticks())continue;
                float score=damage.value()-pearlCost-.15f*landing.ticks()
                    +(landing.position().getBlockY()<projected.getBlockY()?.25f:0);
                if(score>Math.max(.75f,current+.65f)&&(best==null||score>best.score()))
                    best=new PursuitPearl(look,landing,base,useAnchor,score);
            }
        }
        return best;
    }

    private static BlastThreat blastThreat(Player player,Player opponent,Bout bout,int tick){
        Block recentAnchor=tick<=bout.opponentAnchorUntil?bout.opponentAnchor:null;
        return blastThreat(player,opponent,recentAnchor,false);
    }

    static BlastThreat blastThreat(Player player,Player opponent){
        return blastThreat(player,opponent,null,true);
    }

    private static BlastThreat blastThreat(Player player,Player opponent,Block recentAnchor,boolean anticipateCrystal){
        if(!combatCell(player.getLocation())||player.getWorld()!=opponent.getWorld()
            ||player.getLocation().distanceSquared(opponent.getLocation())>256)return null;
        var feet=opponent.getLocation().getBlock();
        var wielding=opponent.getInventory().getItemInMainHand().getType();
        boolean loading=wielding==Material.GLOWSTONE||opponent.getInventory().getItemInOffHand().getType()==Material.GLOWSTONE;
        boolean canCharge=loading||NativeControl.has(opponent,Material.GLOWSTONE);
        BlastThreat best=null;
        var world=player.getWorld();
        var level=((CraftPlayer)player).getHandle().level();
        var enemyEye=opponent.getEyeLocation();
        var ownEye=eye(player);
        double reach=range(opponent);
        int search=(int)Math.min(6,Math.ceil(reach));
        int bottom=Math.max(world.getMinHeight(),feet.getY()-search);
        int top=Math.min(world.getMaxHeight()-1,feet.getY()+search);
        if(arenaColumn(feet.getLocation())){bottom=Math.max(FLOOR,bottom);top=Math.min(224,top);}
        var cursor=new BlockPos.MutableBlockPos();
        for(int dx=-search;dx<=search;dx++)for(int dz=-search;dz<=search;dz++)for(int y=bottom;y<=top;y++){
            int x=feet.getX()+dx,z=feet.getZ()+dz;
            var state=level.getBlockState(cursor.set(x,y,z));
            if(!(state.getBlock() instanceof RespawnAnchorBlock)||RespawnAnchorBlock.canSetSpawn(level,cursor))continue;
            var b=world.getBlockAt(x,y,z);
            boolean charged=state.getValue(RespawnAnchorBlock.CHARGE)>0;
            boolean immediate=charged||loading||b.equals(recentAnchor);
            if(!charged&&!canCharge)continue;
            if(!combatCell(b.getLocation()))continue;
            var point=center(b,.5);
            if(ownEye.distanceToSqr(point)>121)continue;
            float damage=BlastDamage.exposureDamage(player,point,true,null);
            if(betterThreat(best,damage,immediate)
                &&aimBlock(enemyEye,reach,b,false,null)!=null)best=new BlastThreat(point,true,damage,immediate);
        }
        for(var entity:opponent.getNearbyEntities(4,4,4))if(entity instanceof EnderCrystal crystal&&NativeControl.reach(opponent,crystal)<=3){
            var at=crystal.getLocation();
            var point=new Vec3(at.getX(),at.getY(),at.getZ());
            if(ownEye.distanceToSqr(point)>169)continue;
            float damage=BlastDamage.exposureDamage(player,point,false,null);
            if(betterThreat(best,damage,true)
                &&NativeControl.sonMeleeLook(enemyEye,crystal.getBoundingBox(),3)!=null)best=new BlastThreat(point,false,damage,true);
        }
        if(best==null&&(wielding==Material.RESPAWN_ANCHOR
            ||opponent.getInventory().getItemInOffHand().getType()==Material.RESPAWN_ANCHOR)){
            var hit=world.rayTraceBlocks(enemyEye,enemyEye.getDirection(),reach,FluidCollisionMode.NEVER,true);
            if(hit!=null&&hit.getHitBlock()!=null&&hit.getHitBlockFace()!=null){
                var intended=hit.getHitBlock().getRelative(hit.getHitBlockFace());
                if(!RespawnAnchorBlock.canSetSpawn(level,position(intended))&&emptyPlacement(intended)){
                    var point=center(intended,.5);
                    float damage=BlastDamage.exposureDamage(player,point,true,null);
                    best=new BlastThreat(point,true,damage,false);
                }
            }
        }
        if(best==null&&anticipateCrystal&&(wielding==Material.END_CRYSTAL
            ||opponent.getInventory().getItemInOffHand().getType()==Material.END_CRYSTAL)){
            var aim=world.rayTraceBlocks(enemyEye,enemyEye.getDirection(),reach,FluidCollisionMode.NEVER,true);
            if(aim!=null&&aim.getHitBlock()!=null){
                Block base=aim.getHitBlock();
                Block spawn=base.getRelative(BlockFace.UP);
                var shape=BoundingBox.of(spawn).expand(0,0,0,0,1,0);
                if((base.getType()==Material.OBSIDIAN||base.getType()==Material.BEDROCK)&&spawn.isEmpty()
                    &&world.getNearbyEntities(shape).isEmpty()){
                    var point=center(base,1);
                    float damage=BlastDamage.exposureDamage(player,point,false,null);
                    if(damage>0)best=new BlastThreat(point,false,damage,false);
                }
            }
        }
        if(anticipateCrystal && (best==null || !best.placed())){
            boolean anchor=canCharge && NativeControl.has(opponent,Material.RESPAWN_ANCHOR);
            boolean crystal=NativeControl.has(opponent,Material.END_CRYSTAL);
            if(anchor || crystal){
                Block body=player.getLocation().getBlock();
                for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++){
                    Block cell=body.getRelative(dx,0,dz);
                    if(enemyEye.distanceSquared(cell.getLocation().add(.5,.5,.5))>(reach+1)*(reach+1)
                        ||!emptyPlacement(cell))continue;
                    if(anchor && !RespawnAnchorBlock.canSetSpawn(level,position(cell))
                        && placementClick(enemyEye,reach,cell,null,null,true)!=null){
                        var point=center(cell,.5);
                        float damage=BlastDamage.exposureDamage(player,point,true,null);
                        if(betterThreat(best,damage,false))best=new BlastThreat(point,true,damage,false);
                    }
                    Block base=cell.getRelative(BlockFace.DOWN);
                    if(crystal && (base.getType()==Material.OBSIDIAN || base.getType()==Material.BEDROCK)
                        && world.getNearbyEntities(BoundingBox.of(cell).expand(0,0,0,0,1,0)).isEmpty()
                        && aimBlock(enemyEye,reach,base,false,null)!=null){
                        var point=center(base,1);
                        float damage=BlastDamage.exposureDamage(player,point,false,null);
                        if(betterThreat(best,damage,false))best=new BlastThreat(point,false,damage,false);
                    }
                }
            }
        }
        return best;
    }

    private static boolean betterThreat(BlastThreat best,float damage,boolean immediate){
        return damage>0&&(best==null||damage*(immediate?1:.65f)>best.damage()*(best.placed()?1:.65f));
    }

    private static boolean avoidRepeatBlast(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                             Map<String,Object> receipt){
        if(bout.repeatedBlasts<2||tick-bout.lastEnemyBlastTick>28)return false;
        var origin=bout.lastEnemyBlast;
        var eye=eye(opponent);
        if(eye.distanceToSqr(origin)>Math.pow(range(opponent)+1.4,2))return false;
        var player=actor.player();
        float exposure=BlastDamage.exposureDamage(player,origin,true,null);
        if(exposure<2.5f)return false;
        if(pressureCover(actor,bout,origin,tick,receipt)!=null){
            receipt.put("repeatAnchorCover",true);hold(bout,receipt);return true;
        }
        var incoming=new BlastThreat(origin,true,exposure,false);
        var route=blastRun(player,opponent,incoming,false);
        if(route==null||route.damage()>exposure-.45f)return false;
        return stepRoute(bout,new UhcTools.Route(route.heading(),"blast-escape-repeat"),receipt);
    }

    static boolean urgentBlast(float damage,double health){
        return damage>0&&(damage>=4||damage>=health);
    }
    private static Vector awayFromBlast(Player player,Player opponent,BlastThreat threat){
        var away=player.getLocation().toVector().subtract(new Vector(threat.origin().x,0,threat.origin().z)).setY(0);
        if(away.lengthSquared()<.01)away=player.getLocation().toVector().subtract(opponent.getLocation().toVector()).setY(0);
        return away.lengthSquared()<.01?new Vector(0,0,1):away.normalize();
    }

    private static BlastRun blastRun(Player player,Player opponent,BlastThreat threat,boolean eating){
        var start=player.getLocation();
        var away=awayFromBlast(player,opponent,threat);
        BlastRun best=null;
        float bestScore=threat.damage();
        for(int angle:new int[]{0,30,-30,60,-60,90,-90,135,-135,180}){
            var heading=away.clone().rotateAroundY(Math.toRadians(angle));
            double step=eating?.45:.8;
            var next=start.clone().add(heading.clone().multiply(step));
            if(!UhcTools.crystalEscapePath(player,next))continue;
            float near=BlastDamage.exposureDamage(player,threat.origin(),threat.anchor(),null,next);
            if(near>threat.damage()+.05f)continue;
            var further=start.clone().add(heading.clone().multiply(step*2));
            float far=UhcTools.crystalEscapePath(player,further)?
                BlastDamage.exposureDamage(player,threat.origin(),threat.anchor(),null,further):near;
            float score=.6f*near+.4f*far;
            if(score<bestScore-.05f){best=new BlastRun(heading,far);bestScore=score;}
        }
        return best;
    }

    private static EscapePearl escapePearl(NativeControl.Actor actor,Player opponent,BlastThreat threat){
        var player=actor.player();
        if(amount(player,7,Material.ENDER_PEARL)==0||player.hasCooldown(Material.ENDER_PEARL))return null;
        float pearlCost=BlastDamage.pearlDamage(player);
        double health=effectiveHealth(player);
        if(pearlCost>=health)return null;
        var start=player.getLocation();
        var eye=player.getEyeLocation();
        var away=awayFromBlast(player,opponent,threat);
        EscapePearl best=null;
        double bestScore=Double.POSITIVE_INFINITY;
        for(int angle:new int[]{0,35,-35,70,-70,110,-110,180})for(double length:new double[]{5,8}){
            var goal=start.clone().add(away.clone().rotateAroundY(Math.toRadians(angle)).multiply(length));
            goal.setY((arenaColumn(goal)?FLOOR:start.getBlockY())+.02);
            if(!combatCell(goal))continue;
            var look=eye.clone().setDirection(goal.toVector().subtract(eye.toVector()));
            var landing=predictPearl(actor,opponent,look);
            if(landing==null||landing.ticks()>7||start.distanceSquared(landing.position())<4
                ||!UhcTools.crystalEscapeLanding(player,landing.position())
                ||!UhcTools.crystalEscapeLanding(player,landing.impact()))continue;
            float damage=pearlCost+Math.max(
                BlastDamage.exposureDamage(player,threat.origin(),threat.anchor(),null,landing.position()),
                BlastDamage.exposureDamage(player,threat.origin(),threat.anchor(),null,landing.impact()));
            double score=damage+.20*landing.ticks();
            if(damage<health&&damage<threat.damage()-.75f&&score<bestScore){
                best=new EscapePearl(look,landing,damage);
                bestScore=score;
            }
        }
        return best;
    }

    static Vector appleBlastHeading(NativeControl.Actor actor,Player opponent){
        var player=actor.player();
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var threat=blastThreat(player,opponent,bout(actor),Bukkit.getCurrentTick());
        var route=threat==null||!urgentBlast(threat.damage(),effectiveHealth(player))?null:blastRun(player,opponent,threat,true);
        if(route!=null)return route.heading();
        if(own.distanceSquared(enemy)<=25&&player.hasLineOfSight(opponent))
            return UhcTools.crystalReposition(player,opponent,true,0);
        return new Vector();
    }

    private static boolean emergencyDefense(NativeControl.Actor actor,Player opponent,Bout bout,BlastThreat threat,int tick,
                                            Map<String,Object> receipt){
        var player=actor.player();
        if(threat!=null&&!urgentBlast(threat.damage(),effectiveHealth(player)))threat=null;
        if(threat==null&&tick>bout.escapePearlUntil)return false;
        var run=threat==null?null:blastRun(player,opponent,threat,false);
        if(threat!=null&&!threat.placed()&&run==null&&tick>bout.escapePearlUntil)return false;
        if(threat!=null){
            receipt.put("incomingBlast",Map.of("type",threat.anchor()?"anchor":"crystal","damage",threat.damage(),
                "origin",List.of(threat.origin().x,threat.origin().y,threat.origin().z),"placed",threat.placed()));
        }
        if(threat!=null&&threat.placed()&&tick>bout.escapePearlUntil&&tick>bout.pearlUntil
            &&(run==null||urgentBlast(run.damage(),effectiveHealth(player)))){
            var pearl=escapePearl(actor,opponent,threat);
            if(pearl!=null&&throwPearl(actor,pearl.look())){
                bout.escapePearlUntil=tick+pearl.landing().ticks()+4;
                var land=pearl.landing().position();
                receipt.put("escapePearl",Map.of("landing",List.of(land.getX(),land.getY(),land.getZ()),
                    "flightTicks",pearl.landing().ticks(),"damage",pearl.damage()));
            }
        }
        if(threat!=null&&run==null&&tick>bout.escapePearlUntil){
            var escape=bout.positioning.escapeBlast(actor,opponent,threat.origin(),threat.anchor(),tick);
            if(escape!=null){
                UhcTools.stopMining(actor);
                return stepRoute(bout,escape,receipt);
            }
            var opening=UhcTools.clearBlastExit(actor,opponent,threat.origin(),threat.anchor(),threat.damage());
            if(opening!=null)return stepRoute(bout,opening,receipt);
        }
        UhcTools.stopMining(actor);
        String action=tick<=bout.escapePearlUntil?"blast-escape-pearl":run==null?"blast-escape-blocked":"blast-escape-run";
        bout.waitRoute=new UhcTools.Route(run==null?new Vector():run.heading(),action);
        waitReceipt(bout,receipt);
        return true;
    }

    private static boolean briefBlastRetreat(NativeControl.Actor actor,Player opponent,Bout bout,BlastThreat threat,int tick,
                                             Map<String,Object> receipt){
        if(threat==null||!threat.placed()||threat.damage()<=1.5)return false;
        if(tick>=bout.retreatReadyAt&&(tick>bout.retreatSeenAt+2||!threat.origin().equals(bout.lastRetreatedBlast))){
            bout.lastRetreatedBlast=threat.origin();
            bout.retreatUntil=tick+1;
            bout.retreatReadyAt=tick+7;
            bout.counterUntil=tick+45;
        }
        bout.retreatSeenAt=tick;
        if(tick>bout.retreatUntil)return false;
        var run=blastRun(actor.player(),opponent,threat,false);
        if(run==null||run.damage()>=effectiveHealth(actor.player()))return false;
        UhcTools.stopMining(actor);
        receipt.put("incomingBlast",Map.of("type",threat.anchor()?"anchor":"crystal","damage",threat.damage(),
            "origin",List.of(threat.origin().x,threat.origin().y,threat.origin().z),"placed",true));
        return stepRoute(bout,new UhcTools.Route(run.heading(),"blast-escape-step"),receipt);
    }

    private static Block pressureCover(NativeControl.Actor actor,Bout bout,Vec3 origin,int tick,Map<String,Object> receipt){
        return pressureCover(actor,bout,origin,true,tick,receipt);
    }

    private static Block pressureCover(NativeControl.Actor actor,Bout bout,Vec3 origin,boolean anchor,int tick,
                                       Map<String,Object> receipt){
        var player=actor.player();
        if(!player.isOnGround()||actor.handle.handActionLocked()||amount(player,1,Material.OBSIDIAN)==0)return null;
        var own=player.getLocation();
        var direction=new Vector(origin.x-own.getX(),0,origin.z-own.getZ());
        if(direction.lengthSquared()<1)return null;
        direction.normalize();
        var eye=player.getEyeLocation();
        double reach=range(player);
        float best=BlastDamage.exposureDamage(player,origin,anchor,null);
        if(best<.65)return null;
        Block choice=null;
        for(double distance:new double[]{.75,1.05,1.4,1.8})for(int turn:new int[]{0,24,-24}){
            var cell=own.clone().add(direction.clone().rotateAroundY(Math.toRadians(turn)).multiply(distance)).getBlock();
            if(!canPlace(cell)||!emptyPlacement(cell)||placementClick(eye,reach,cell,null,null)==null)continue;
            float damage=BlastDamage.exposureDamage(player,origin,anchor,cell);
            if(damage<best-.4){
                best=damage;
                choice=cell;
            }
        }
        if(choice==null)return null;
        UhcTools.stopMining(actor);
        if(!place(actor,1,Material.OBSIDIAN,choice))return null;
        bout.shelterCheckAt=tick;
        receipt.put("siegeDefenseCover",coordinates(choice));
        return choice;
    }

    static Map<String,Object> coverAnchorClick(NativeControl.Actor actor,Block anchor,int tick){
        var player=actor.player();
        if(player.getWorld()!=anchor.getWorld()||!combatCell(anchor.getLocation())
            ||!(anchor.getBlockData() instanceof RespawnAnchor)
            ||RespawnAnchorBlock.canSetSpawn(actor.handle.level(),position(anchor)))return Map.of();
        var origin=center(anchor,.5);
        if(eye(player).distanceToSqr(origin)>81)return Map.of();
        var receipt=new LinkedHashMap<String,Object>();
        var b=bout(actor);
        if(pressureCover(actor,b,origin,tick,receipt)!=null){
            rememberPressure(b,origin,tick);
            receipt.put("anchor",coordinates(anchor));
        }
        return receipt;
    }

    private static UhcTools.Route pressureFlank(Player player,Player opponent,Bout bout,Vec3 origin){
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var across=own.toVector().subtract(enemy.toVector()).setY(0);
        if(across.lengthSquared()<1)return null;
        across.normalize();
        float currentDamage=BlastDamage.exposureDamage(player,origin,true,null);
        double best=Double.POSITIVE_INFINITY;
        for(int turn:new int[]{45,-45,65,-65,25,-25}){
            var direction=across.clone().rotateAroundY(Math.toRadians(turn));
            var stand=enemy.clone().add(direction.multiply(4.55));
            stand.setY(own.getY());
            double distance=own.distanceSquared(stand);
            if(distance<.7||distance>64||!UhcTools.crystalEscapePath(player,stand))continue;
            var targetBox=stand.clone().add(0,player.getEyeHeight(),0);
            if(!combatCell(targetBox))continue;
            float at=BlastDamage.exposureDamage(player,origin,true,null,stand);
            if(at>currentDamage+.65||at>=3.25||at>=effectiveHealth(player))continue;
            var halfway=own.clone().add(stand.toVector().subtract(own.toVector()).multiply(.5));
            float routeDamage=BlastDamage.exposureDamage(player,origin,true,null,halfway);
            if(routeDamage>Math.max(3.25,currentDamage+.75))continue;
            double score=2*at+routeDamage+.28*Math.sqrt(distance);
            if(score<best){bout.shelterFlank=stand;best=score;}
        }
        return bout.shelterFlank==null?null:shelterWalk(own,bout.shelterFlank);
    }

    private static boolean stepRoute(Bout bout,UhcTools.Route route,Map<String,Object> receipt){
        if(route==null)return false;
        bout.waitRoute=route;
        bout.positioning.routeSelected(route.action(),bout.decidedTick);
        if(route.heading().lengthSquared()>.05&&!route.action().startsWith("blast-escape")
            &&!route.action().startsWith("crystal-block-")){
            bout.lastStride=route;
            bout.lastStrideTick=bout.decidedTick;
        }
        waitReceipt(bout,receipt);
        return true;
    }

    private static boolean attackCrystal(NativeControl.Actor actor,Player opponent,Bout bout,boolean hasCrystals,
                                         int tick,Map<String,Object> receipt){
        var player=actor.player();
        if(actor.lastDispatchTick==tick)return false;
        var base=hasCrystals?select(player,opponent,false,null,player.getLocation(),opponent.getLocation(),
            null,false,receipt):null;
        if(base==null)return false;
        UhcTools.stopMining(actor);
        if(!spawnCrystal(actor,opponent,base,tick,receipt))return false;
        receipt.put("crystalMode",true);holdAfterBlast(actor,opponent,bout,receipt);return true;
    }

    static Map<String,Object> execute(NativeControl.Actor actor,Player opponent,Vector velocity,int tick,boolean swordOrder){
        Player player=actor.player();
        if(player.getGameMode()!=GameMode.SURVIVAL||player.getWorld()!=opponent.getWorld())return Map.of();
        Bout bout=bout(actor);
        if(bout.decidedTick==tick){
            if(bout.waitRoute!=null){var repeat=new LinkedHashMap<String,Object>();waitReceipt(bout,repeat);return repeat;}
            if(bout.swordControl&&swordOrder)return Map.of("swordControl",true);
            if(bout.blastStride!=null)return Map.of("holdPosition",true,"blastStride",true,"anchorHeading",bout.blastStride);
            return bout.hold?Map.of("holdPosition",true):Map.of();
        }
        bout.decidedTick=tick;bout.hold=false;bout.waitRoute=null;
        bout.swordControl=false;bout.blastStride=null;
        var receipt=new LinkedHashMap<String,Object>();
        if(!bout.pickups.isEmpty()){
            receipt.put("minedItemsPickedUp",Map.copyOf(bout.pickups));
            bout.pickups.clear();
        }
        restoreAppleSlot(player,bout,receipt);
        restock(player,Material.OBSIDIAN,1);
        restock(player,Material.END_CRYSTAL,2);
        restock(player,Material.RESPAWN_ANCHOR,5);
        restock(player,Material.GLOWSTONE,6);
        if(equipTotem(player))receipt.put("totemEquipped",true);
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        if(!combatCell(own)||!combatCell(enemy))return receipt;
        observeMiningApproach(bout,own,enemy,tick);
        int idle=bout.positioning.observeProgress(player,opponent,tick,receipt);
        double distance=own.distanceSquared(enemy);
        boolean anchor=anchorReady(actor);
        boolean crystal=amount(player,2,Material.END_CRYSTAL)>0;
        var head=opponent.getEyeLocation().getBlock();
        var roof=distance<=144?overheadCover(opponent):null;
        boolean obsidianRoof=roof!=null&&roof.getType()==Material.OBSIDIAN;
        boolean opponentSheltering=distance<=144&&(roof!=null||opponentInCover(opponent,bout)||head.equals(bout.sealedHead));
        boolean anchorCover=anchor&&opponentSheltering;
        var existingFoot=opponentSheltering?existingFootAnchor(actor,opponent):null;
        boolean criticalHeal=effectiveHealth(player)<=12&&canStartApple(actor);
        var threat=bout.observedThreatTick==tick?bout.observedThreat:blastThreat(player,opponent,bout,tick);
        bout.observedThreatTick=-1;
        UhcTools.interruptCrystalMining(actor,opponent);
        boolean reclaimSafe=(crystal||amount(player,6,Material.GLOWSTONE)>0||bout.positioning.resupplying(tick))
            &&(threat==null||threat.damage()<=.75f)
            &&!canStartApple(actor)&&obsidianMiningWindow(actor,opponent,bout.reclaimBlock!=null);
        if(!reclaimSafe&&bout.reclaimBlock!=null){
            UhcTools.stopMining(actor);
            bout.reclaimBlock=null;
            bout.anchorMiningStand=null;
        }
        if(anchorCover&&threat!=null&&threat.anchor()&&threat.placed()&&threat.damage()>1.5){
            rememberPressure(bout,threat.origin(),tick);
        }
        if(threat!=null&&threat.anchor()&&threat.placed()&&threat.damage()>1.5
            &&pressureCover(actor,bout,threat.origin(),tick,receipt)!=null){
            float damage=BlastDamage.exposureDamage(player,threat.origin(),true,null);
            threat=new BlastThreat(threat.origin(),true,damage,true);
        }
        if(threat!=null&&!threat.placed()&&threat.anchor()&&threat.damage()>=4
            &&pressureCover(actor,bout,threat.origin(),tick,receipt)!=null){
            hold(bout,receipt);
            return receipt;
        }
        if(emergencyDefense(actor,opponent,bout,threat,tick,receipt))return receipt;
        if(receipt.containsKey("siegeDefenseCover")){hold(bout,receipt);return receipt;}
        if(tick<=bout.pearlUntil){hold(bout,receipt);return receipt;}
        bout.pearlUntil=-1;

        if(criticalHeal&&recoverApple(actor,opponent,bout,threat,tick,receipt))return receipt;
        var incoming=incomingPearl(actor,opponent);
        if(incoming!=null){
            preparePearlContact(actor,bout,opponent,incoming,tick,receipt);
            return receipt;
        }
        if(distance<=196&&attackExistingExplosive(actor,opponent,bout,tick,receipt))return receipt;
        // A high opponent exposes their feet to a low crystal. Take that
        // damage window before beginning the slower cover or approach sequence.
        Vector incomingFeet=null;
        if(!opponent.isOnGround()&&distance<=32*32&&enemy.getY()>own.getY()+.8){
            var motion=velocity==null?opponent.getVelocity():velocity;
            var queued=actor.handle.queuedMotion;
            var ownMotion=queued==null?player.getVelocity():new Vector(queued.x,queued.y,queued.z);
            var path=SisterFlight.targetPath(opponent,motion,enemy.getY()-SisterActions.floorDistance(opponent),12);
            var ownPath=SisterFlight.targetPath(player,ownMotion,own.getY()-SisterActions.floorDistance(player),12);
            for(int i=1;i<path.length;i++){
                var previous=path[i-1].clone().subtract(ownPath[i-1]);
                var next=path[i].clone().subtract(ownPath[i]);
                var step=next.clone().subtract(previous);
                if(step.getY()>=0||previous.getY()<0)continue;
                var targetHead=new Vector(0,player.getHeight()-opponent.getEyeHeight(),0);
                double part=Math.clamp(targetHead.clone().subtract(previous).dot(step)/step.lengthSquared(),0,1);
                var point=previous.add(step.multiply(part));
                double dx=Math.max(0,Math.abs(point.getX())-player.getWidth()/2);
                double dz=Math.max(0,Math.abs(point.getZ())-player.getWidth()/2);
                double dy=point.getY()+opponent.getEyeHeight();
                dy-=Math.clamp(dy,0,player.getHeight());
                if(dx*dx+dy*dy+dz*dz<=9){
                    incomingFeet=path[i-1].clone().add(path[i].clone().subtract(path[i-1]).multiply(part));
                    receipt.put("predictedContactTicks",i-1+part);
                    break;
                }
            }
        }
        boolean highTarget=(distance<=64||incomingFeet!=null)&&enemy.getY()-own.getY()>=.8;
        if(incomingFeet==null){
            if(briefBlastRetreat(actor,opponent,bout,threat,tick,receipt))return receipt;
            if(avoidRepeatBlast(actor,opponent,bout,tick,receipt))return receipt;
        }
        if(highTarget&&attackCrystal(actor,opponent,bout,crystal,tick,receipt)){
            receipt.put("lowGroundCrystal",true);
            return receipt;
        }
        boolean highAnchor=highTarget&&anchor&&!hurtImmune(opponent);
        if(highAnchor){
            boolean fired=tryAnchor(actor,opponent,bout,tick,true,receipt);
            if(!fired&&!receipt.containsKey("anchorConsumed")&&!receipt.containsKey("anchorBlastCover")){
                var options=new ArrayList<Block>();
                var feet=own.getBlock();
                for(var side:SIDES)for(int n=2;n<=4;n++){
                    for(int y=0;y<=3;y++){
                        var cell=feet.getRelative(side,n).getRelative(BlockFace.UP,y);
                        if(emptyPlacement(cell))options.add(cell);
                    }
                }
                var plan=shelterAnchorAt(player,opponent,own,options,bout.failedAnchor,tick<bout.retryAnchorAt,100);
                if(plan!=null && plan.cover()!=null && place(actor,1,Material.OBSIDIAN,plan.cover())){
                    receipt.put("anchorBlastCover",coordinates(plan.cover()));
                    fired=attackAnchor(actor,opponent,bout,tick,plan.anchor(),receipt);
                }
            }
            if(fired||receipt.containsKey("anchorConsumed")||receipt.containsKey("anchorBlastCover")){
                receipt.put("lowGroundAnchor",fired);
                return receipt;
            }
        }
        if(incomingFeet!=null){
            if(briefBlastRetreat(actor,opponent,bout,threat,tick,receipt))return receipt;
            if(avoidRepeatBlast(actor,opponent,bout,tick,receipt))return receipt;
        }
        if(!opponent.isOnGround()&&enemy.getY()>own.getY()+.8&&(distance<=144||incomingFeet!=null)
            &&NativeControl.has(opponent,Material.MACE)){
            var delta=own.toVector().subtract(enemy.toVector()).setY(0);
            if(incomingFeet!=null)delta=own.toVector().subtract(incomingFeet).setY(0);
            if(incomingFeet!=null||delta.lengthSquared()<12.25){
                if(bout.diveExit==null||own.distanceSquared(bout.diveExit)<.25
                    ||!UhcTools.crystalEscapePath(player,bout.diveExit)){
                    bout.diveExit=null;
                    if(delta.lengthSquared()<.01)delta=own.getDirection().setY(0);
                    if(delta.lengthSquared()<.01)delta=new Vector(1,0,0);
                    delta.normalize();
                    for(int turn:new int[]{0,45,-45,90,-90}){
                        var goal=own.clone().add(delta.clone().rotateAroundY(Math.toRadians(turn)).multiply(4));
                        if(own.getWorld().getWorldBorder().isInside(goal)&&UhcTools.crystalEscapePath(player,goal)){
                            bout.diveExit=goal;break;
                        }
                    }
                }
                if(bout.diveExit!=null){
                    var heading=bout.diveExit.toVector().subtract(own.toVector()).setY(0);
                    if(heading.lengthSquared()>.04&&stepRoute(bout,new UhcTools.Route(heading.normalize(),"mace-impact-exit"),receipt))
                        return receipt;
                }
            }
        }else bout.diveExit=null;
        double meleeReach=NativeControl.reach(player,opponent);
        boolean directMelee=meleeReach<=3&&NativeControl.sonMeleeLook(player.getEyeLocation(),opponent.getBoundingBox(),3)!=null;
        boolean visible=directMelee||player.hasLineOfSight(opponent);
        if(visible&&meleeReach<=3.45)bout.closeUntil=tick+8;
        boolean closeExchange=visible&&(!opponentSheltering||directMelee)
            &&(meleeReach<=3.45||tick<=bout.closeUntil&&meleeReach<=4.7);
        if((swordOrder&&threat==null)||closeExchange){
            if(distance<=100&&!hurtImmune(opponent)){
                if(closeExchange&&distance<=12.25&&anchor&&closeCoveredAnchor(actor,opponent,bout,tick,receipt))return receipt;
                if(!highTarget&&attackCrystal(actor,opponent,bout,crystal,tick,receipt))return receipt;
                if(!highAnchor&&tryAnchor(actor,opponent,bout,tick,anchor,receipt))return receipt;
                if(receipt.containsKey("crystalSpawned")||receipt.containsKey("anchorConsumed")){
                    hold(bout,receipt);
                    return receipt;
                }
            }
            if(swordOrder&&threat==null&&(!bout.positioning.correcting(tick)||directMelee)){
                if(!anchor&&!crystal&&recoverApple(actor,opponent,bout,threat,tick,receipt))return receipt;
                UhcTools.stopMining(actor);
                bout.swordControl=true;
                receipt.put("swordControl",true);
                return receipt;
            }
            if(closeExchange&&(threat==null||threat.damage()<1.5f)){
                UhcTools.stopMining(actor);
                if(directMelee&&meleeStrike(actor,opponent,receipt))return receipt;
                if(stepRoute(bout,bout.positioning.closeFootwork(player,opponent,meleeReach,tick),receipt))return receipt;
            }
        }
        if((threat==null||threat.damage()<=.75f)&&stepRoute(bout,takeMinedDrop(actor,opponent,bout,tick,receipt),receipt))
            return receipt;
        if(reclaimSafe&&(bout.reclaimBlock!=null||bout.positioning.resupplying(tick))
            &&stepRoute(bout,reclaimBlocks(actor,opponent,bout,tick,receipt),receipt))return receipt;
        if(bout.positioning.reentering()&&!closeExchange&&distance<=64&&!obsidianRoof&&!opponentSheltering
            &&!hurtImmune(opponent)){
            if(!highTarget&&attackCrystal(actor,opponent,bout,crystal,tick,receipt))return receipt;
            if(!highAnchor&&tryAnchor(actor,opponent,bout,tick,anchor,receipt))return receipt;
            if(receipt.containsKey("crystalSpawned")||receipt.containsKey("anchorConsumed")){
                hold(bout,receipt);
                return receipt;
            }
        }
        if((threat==null||threat.damage()<=.75f)
            &&stepRoute(bout,UhcTools.continueRearCut(actor,opponent),receipt))return receipt;
        var wallRoute=bout.positioning.resolveWall(actor,opponent,visible,obsidianRoof,anchor,crystal,
            threat==null?null:threat.origin(),threat!=null&&threat.anchor(),tick,idle,receipt);
        if(wallRoute!=null){
            UhcTools.stopMining(actor);
            stepRoute(bout,wallRoute,receipt);
            return receipt;
        }
        if(bout.positioning.wallExitNeeded(tick)&&(threat==null||threat.damage()<=.75f)
            &&stepRoute(bout,UhcTools.clearRear(actor,opponent),receipt))return receipt;
        if(bout.positioning.wallExitNeeded(tick)&&(threat==null||threat.damage()<=.75f)){
            var exit=bout.positioning.walkWallExit(player,opponent,tick);
            if(exit!=null){
                UhcTools.stopMining(actor);
                stepRoute(bout,exit,receipt);
                return receipt;
            }
            if(!visible&&bout.positioning.wallPearlNeeded(tick)
                &&escapeBlockedWall(actor,opponent,bout,tick,receipt))return receipt;
        }
        if(stepRoute(bout,UhcTools.crystalSelfEscape(actor,opponent,tick),receipt))return receipt;
        var recovery=tick<=bout.pearlContactUntil?null:bout.positioning.recover(actor,opponent,obsidianRoof,anchor,crystal,
            threat==null?null:threat.origin(),threat!=null&&threat.anchor(),tick);
        if(recovery!=null){
            if(!recovery.action().endsWith("-cutting"))UhcTools.stopMining(actor);
            stepRoute(bout,recovery,receipt);
            return receipt;
        }
        if(tick>bout.pearlContactUntil&&!highTarget
            &&stepRoute(bout,UhcTools.continueOpening(actor,opponent),receipt))return receipt;
        if(!criticalHeal&&!obsidianRoof&&opponentSheltering&&headRingClosed(head)&&existingFoot!=null
            &&useExistingFootAnchor(actor,opponent,existingFoot,tick,receipt))return receipt;
        var pressure=anchorCover&&tick<=bout.shelterPressureUntil?bout.shelterPressure:null;
        if(!opponentSheltering){
            bout.shelterStand=null;bout.shelterCheckAt=0;bout.lastShelterAnchor=null;bout.shelterFlank=null;
            bout.shelterFoot=null;bout.sealedHead=null;
        }
        if(roof!=null&&roof.getType()==Material.GLOWSTONE&&distance<=49
            &&(hurtImmune(opponent)||!anchorCover)&&openGlowstoneRoof(actor,opponent,bout,roof,crystal,tick,receipt))return receipt;
        if(obsidianRoof||opponentSheltering&&!anchor&&existingFoot==null){
            if(!obsidianRoof&&finishPendingAnchor(actor,opponent,bout,tick,receipt))return receipt;
            waitOutShelter(actor,opponent,bout,distance,receipt);
            return receipt;
        }
        if(!closeExchange&&distance<=12.25&&anchor&&!opponentSheltering&&!hurtImmune(opponent)
            &&closeCoveredAnchor(actor,opponent,bout,tick,receipt))return receipt;
        if(distance<=64){
            if(opponentSheltering&&(anchor||existingFoot!=null)){
                if(!headRingClosed(head)){
                    if(closeHeadRing(actor,bout,head,tick,receipt))return receipt;
                    if(stepRoute(bout,UhcTools.clearCrystalOpening(actor,opponent,bout.placedBlocks,true),receipt))return receipt;
                }else{
                    bout.sealedHead=head;
                    if(existingFoot!=null&&hurtImmune(opponent)){
                        hold(bout,receipt);
                        return receipt;
                    }
                    if(anchor&&siegeAnchor(actor,opponent,bout,tick,pressure,receipt))return receipt;
                }
                if(roof!=null&&roof.getType()==Material.GLOWSTONE
                    &&openGlowstoneRoof(actor,opponent,bout,roof,crystal,tick,receipt))return receipt;
                if(existingFoot!=null&&stepRoute(bout,UhcTools.crystalPursuit(player,opponent),receipt))return receipt;
            }
            if(!closeExchange&&!highTarget&&attackCrystal(actor,opponent,bout,crystal,tick,receipt))return receipt;
            if(!highAnchor&&!closeExchange&&!anchorCover&&tryAnchor(actor,opponent,bout,tick,anchor,receipt))return receipt;
        }
        if(anchorCover&&distance>64&&tick<=bout.counterUntil
            &&shelterPearl(actor,opponent,bout,tick,pressure,shelterAnchorCells(enemy),receipt))return receipt;
        if(!anchor&&!crystal&&recoverApple(actor,opponent,bout,threat,tick,receipt))return receipt;
        if(!closeExchange&&meleeStrike(actor,opponent,receipt))return receipt;
        // Minor chip damage takes an available eating window, but does not
        // alternate between chasing and opening a retreat at the range edge.
        if(player.getHealth()<player.getMaxHealth()-1&&canStartApple(actor)
            &&(threat==null||threat.damage()<=.75f)
            &&(distance>144||distance>=36&&!player.hasLineOfSight(opponent))
            &&startApple(actor,bout,receipt))return receipt;
        if(distance<=144&&pursuitPearl(actor,opponent,bout,velocity,anchor,crystal,tick,receipt))return receipt;
        if(reclaimSafe&&stepRoute(bout,reclaimBlocks(actor,opponent,bout,tick,receipt),receipt))return receipt;
        if((threat==null||threat.damage()<1.5f)
            &&stepRoute(bout,bout.positioning.approach(actor,opponent,visible,tick),receipt))return receipt;
        UhcTools.Route route=UhcTools.clearCrystalOpening(actor,opponent,bout.placedBlocks,false);
        if(route==null&&visible&&(threat==null||threat.damage()<1.5f)){
            var offset=UhcTools.crystalReposition(player,opponent,false,tick/12);
            if(offset.lengthSquared()>.01)route=new UhcTools.Route(offset,"crystal-angle");
        }
        stepRoute(bout,route,receipt);
        return receipt;
    }

    private static Block overheadCover(Player opponent){
        var feet=opponent.getLocation();
        var roof=opponent.getWorld().rayTraceBlocks(feet.clone().add(0,opponent.getHeight(),0),
            new Vector(0,1,0),1.15,FluidCollisionMode.NEVER,true);
        if(roof==null||roof.getHitBlock()==null||roof.getHitBlock().getType()==Material.BARRIER)return null;
        return roof.getHitBlock();
    }

    private static boolean escapeBlockedWall(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                             Map<String,Object> receipt){
        var player=actor.player();
        if(!player.isOnGround()||tick-bout.lastWallPearlTick<100||!pearlAvailable(actor,bout,tick))return false;
        bout.pearlRetry=tick+14;
        if(effectiveHealth(player)<=BlastDamage.pearlDamage(player)+5)return false;
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var away=own.toVector().subtract(enemy.toVector()).setY(0);
        if(away.lengthSquared()<.01)return false;
        away.normalize();
        Location bestLook=null;
        PearlLanding bestLanding=null;
        double best=own.distance(enemy)+1.6;
        for(int turn:new int[]{0,35,-35,70,-70,95,-95})for(int pitch:new int[]{12,-10}){
            var aim=player.getEyeLocation().setDirection(away.clone().rotateAroundY(Math.toRadians(turn)));
            aim.setPitch(pitch);
            var landing=predictPearl(actor,opponent,aim);
            if(landing==null||own.distanceSquared(landing.impact())<6.25
                ||landing.impact().getBlockY()>enemy.getBlockY()
                ||!UhcTools.crystalEscapeLanding(player,landing.impact())
                ||returnsToPearlOrigin(bout.lastTacticalPearlOrigin,landing,tick-bout.lastTacticalPearlTick))continue;
            double value=landing.impact().distance(enemy)-.13*landing.ticks();
            var eye=opponent.getEyeLocation();
            var to=landing.impact().clone().add(0,1.45,0).toVector().subtract(eye.toVector());
            if(eye.getWorld().rayTraceBlocks(eye,to,to.length(),FluidCollisionMode.NEVER,true)!=null)value+=1;
            if(value>best){best=value;bestLanding=landing;bestLook=aim;}
        }
        return bestLanding!=null&&launchAttackPearl(actor,bout,bestLook,bestLanding,null,"wall-withdrawal",tick,receipt);
    }

    private static boolean favorableHeight(Location own,Location enemy){
        int difference=own.getBlockY()-enemy.getBlockY();
        return difference>=-1&&difference<=0;
    }

    private static boolean opponentInCover(Player opponent,Bout bout){
        var feet=opponent.getLocation();
        if(bout.opponentObsidian.isEmpty())return false;
        int sides=0;
        for(var face:SIDES){
            var side=feet.getBlock().getRelative(face);
            for(int height=0;height<=1;height++){
                var wall=side.getRelative(BlockFace.UP,height);
                if(wall.getType()!=Material.OBSIDIAN||!bout.opponentObsidian.contains(wall))continue;
                if(++sides==2)return true;
                break;
            }
        }
        return false;
    }

    private static void waitOutShelter(NativeControl.Actor actor,Player opponent,Bout bout,double distance,Map<String,Object> receipt){
        UhcTools.stopMining(actor);
        if(distance>=36&&recoverApple(actor,opponent,bout,blastThreat(actor.player(),opponent,bout,Bukkit.getCurrentTick()),
            Bukkit.getCurrentTick(),receipt))return;
        if(distance<49){
            var away=UhcTools.crystalReposition(actor.player(),opponent,true,0);
            if(away.lengthSquared()>.01){
                stepRoute(bout,new UhcTools.Route(away,"shelter-wait-retreat"),receipt);
                return;
            }
        }
        receipt.put("shelterWait",true);
        hold(bout,receipt);
    }

    private static boolean closeCoveredAnchor(NativeControl.Actor actor,Player opponent,Bout bout,int tick,Map<String,Object> receipt){
        if(finishPendingAnchor(actor,opponent,bout,tick,receipt))return true;
        var player=actor.player();
        var plan=shelterAnchorAt(player,opponent,player.getLocation(),shelterAnchorCells(opponent.getLocation()),
            bout.failedAnchor,tick<bout.retryAnchorAt);
        if(plan==null)return false;
        if(plan.cover()!=null){
            if(!place(actor,1,Material.OBSIDIAN,plan.cover()))return false;
            receipt.put("anchorBlastCover",coordinates(plan.cover()));
        }else if(plan.damage().self()>1.5)return false;
        return attackAnchor(actor,opponent,bout,tick,plan.anchor(),receipt);
    }

    private static boolean canBlastRoof(Block roof,Vec3 origin,BlastDamage.Score score,Player player){
        if(roof.getType()!=Material.GLOWSTONE||urgentBlast(score.self(),effectiveHealth(player))
            ||origin.distanceToSqr(center(roof,.5))>20.25)return false;
        var from=new Location(roof.getWorld(),origin.x,origin.y+.03,origin.z);
        var delta=roof.getLocation().add(.5,.5,.5).toVector().subtract(from.toVector());
        var hit=roof.getWorld().rayTraceBlocks(from,delta,delta.length(),FluidCollisionMode.NEVER,true);
        return hit!=null&&roof.equals(hit.getHitBlock());
    }

    private static boolean openGlowstoneRoof(NativeControl.Actor actor,Player opponent,Bout bout,Block roof,boolean crystal,
                                             int tick,Map<String,Object> receipt){
        Player player=actor.player();
        var nearby=bestCrystal(player,opponent,roof);
        boolean opened=nearby!=null&&hitCrystal(actor,nearby,tick,receipt);
        if(!opened&&crystal){
            var base=select(player,opponent,false,null,player.getLocation(),opponent.getLocation(),roof);
            opened=base!=null&&spawnCrystal(actor,opponent,base,tick,receipt,roof);
        }
        if(!opened)return false;
        UhcTools.stopMining(actor);
        receipt.put("roofCrystal",coordinates(roof));receipt.put("roofBroken",roof.getType()!=Material.GLOWSTONE);
        if(roof.getType()!=Material.GLOWSTONE){
            bout.sealedHead=null;bout.shelterFoot=null;bout.shelterStand=null;bout.shelterFlank=null;
        }
        receipt.put("crystalMode",true);
        hold(bout,receipt);return true;
    }

    private static boolean headRingClosed(Block head){
        for(var side:SIDES)if(!head.getRelative(side).getType().isOccluding())return false;
        return true;
    }

    private static Block ringPlacement(Location eye,double reach,Block wall){
        if(!emptyPlacement(wall))return null;
        if(placementClick(eye,reach,wall,null,null,true)!=null)return wall;
        var support=wall.getRelative(BlockFace.DOWN);
        return canPlace(support)&&placementClick(eye,reach,support,null,null)!=null?support:null;
    }

    private static boolean closeHeadRing(NativeControl.Actor actor,Bout bout,Block head,int tick,Map<String,Object> receipt){
        var player=actor.player();
        int reserve=amount(player,2,Material.END_CRYSTAL)>0?8:0;
        int available=materialStock(player,Material.OBSIDIAN)-reserve;
        if(available<=0)return false;
        var eye=player.getEyeLocation();
        var own=player.getLocation();
        double reach=range(player);
        var walls=new ArrayList<Block>();
        for(var side:SIDES)if(!head.getRelative(side).getType().isOccluding())walls.add(head.getRelative(side));
        walls.sort(Comparator.comparingDouble((Block wall)->wall.getLocation().add(.5,.5,.5).distanceSquared(eye)).reversed());
        var placed=new ArrayList<List<Integer>>();
        UhcTools.stopMining(actor);
        boolean sneaking=player.isSneaking();
        try{
            player.setSneaking(true);
            for(var wall:walls){
                if(available<=0||amount(player,1,Material.OBSIDIAN)==0)break;
                var cell=ringPlacement(eye,reach,wall);
                if(cell==null)continue;
                if(click(actor,1,Material.OBSIDIAN,placementClick(eye,reach,cell,null,null,true))!=1
                    ||cell.getType()!=Material.OBSIDIAN)continue;
                placed.add(coordinates(cell));available--;
                if(available>0&&!cell.equals(wall)&&emptyPlacement(wall)&&amount(player,1,Material.OBSIDIAN)>0
                    &&click(actor,1,Material.OBSIDIAN,placementClick(eye,reach,wall,null,null,true))==1
                    &&wall.getType()==Material.OBSIDIAN){placed.add(coordinates(wall));available--;}
            }
        }finally{player.setSneaking(sneaking);}
        if(!placed.isEmpty())receipt.put("shelterHeadBlocks",placed);
        if(headRingClosed(head)){
            bout.sealedHead=head;
            bout.shelterSealedAt=tick;
            receipt.put("shelterHeadSealed",coordinates(head));
            hold(bout,receipt);
            return true;
        }
        Location next=null;
        double best=Double.POSITIVE_INFINITY;
        if(amount(player,1,Material.OBSIDIAN)>0){
            var center=head.getLocation().add(.5,0,.5);
            for(var side:SUPPORTS){
                if(side.getModY()!=0)continue;
                var direction=side.getDirection();
                for(int angle:new int[]{0,45}){
                    var stand=center.clone().add(direction.clone().rotateAroundY(Math.toRadians(angle)).multiply(3.25));
                    stand.setY(own.getY());
                    double distance=stand.distanceSquared(own);
                    if(distance<.16||distance>=best||!UhcTools.crystalEscapePath(player,stand))continue;
                    var projectedEye=stand.clone().add(0,player.getEyeHeight(),0);
                    if(walls.stream().anyMatch(wall->!wall.getType().isOccluding()&&ringPlacement(projectedEye,reach,wall)!=null)){
                        next=stand;best=distance;
                    }
                }
            }
        }
        if(next!=null&&stepRoute(bout,shelterWalk(own,next),receipt))return true;
        if(placed.isEmpty())return false;
        hold(bout,receipt);return true;
    }

    private static boolean siegeAnchor(NativeControl.Actor actor,Player opponent,Bout bout,int tick,Vec3 pressure,
                                       Map<String,Object> receipt){
        var player=actor.player();
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        if(sealAndOpenFoot(actor,opponent,bout,tick,receipt))return true;
        if(hurtImmune(opponent)){
            hold(bout,receipt);
            return true;
        }
        var options=shelterAnchorCells(enemy);
        var plan=shelterAnchorAt(player,opponent,own,options,bout.failedAnchor,tick<bout.retryAnchorAt);
        if(plan!=null){
            UhcTools.stopMining(actor);
            bout.shelterStand=null;
            if(plan.cover()!=null){
                if(receipt.containsKey("siegeDefenseCover")||!place(actor,1,Material.OBSIDIAN,plan.cover()))return false;
                receipt.put("anchorBlastCover",coordinates(plan.cover()));
            }
            if(attackAnchor(actor,opponent,bout,tick,plan.anchor(),receipt)){
                recordShelterBlast(bout,plan.anchor(),own,tick,receipt);
                return true;
            }
        }
        if(finishPendingAnchor(actor,opponent,bout,tick,receipt))return true;
        if(tick<=bout.counterUntil&&shelterPearl(actor,opponent,bout,tick,pressure,options,receipt))return true;

        if(bout.shelterFlank!=null){
            var flank=bout.shelterFlank;
            if(pressure!=null&&own.distanceSquared(flank)>.25&&flank.distanceSquared(enemy)<=49
                &&UhcTools.crystalEscapePath(player,flank))return stepRoute(bout,shelterWalk(own,flank),receipt);
            bout.shelterFlank=null;
        }
        if(pressure!=null&&BlastDamage.exposureDamage(player,pressure,true,null)>=3){
            if(!receipt.containsKey("siegeDefenseCover")&&pressureCover(actor,bout,pressure,tick,receipt)!=null){
                hold(bout,receipt);
                return true;
            }
            var flank=pressureFlank(player,opponent,bout,pressure);
            if(flank==null){
                var threat=new BlastThreat(pressure,true,BlastDamage.exposureDamage(player,pressure,true,null),true);
                var retreat=blastRun(player,opponent,threat,false);
                if(retreat!=null)flank=new UhcTools.Route(retreat.heading(),"shelter-anchor-flank");
            }
            UhcTools.stopMining(actor);
            if(stepRoute(bout,flank,receipt))return true;
            hold(bout,receipt);
            return true;
        }

        if(bout.shelterStand!=null){
            if(own.distanceSquared(bout.shelterStand)>.12&&bout.shelterStand.distanceSquared(enemy)<=36
                &&UhcTools.crystalEscapePath(player,bout.shelterStand))
                return stepRoute(bout,shelterWalk(own,bout.shelterStand),receipt);
            if(tick<=bout.shelterFollowUntil&&bout.lastShelterAnchor!=null
                &&own.distanceSquared(bout.shelterStand)<=.12
                &&bout.lastShelterAnchor.getLocation().add(.5,.5,.5).distanceSquared(enemy)<=6.25){
                hold(bout,receipt);
                return true;
            }
            bout.shelterStand=null;
        }
        if(player.isOnGround()&&own.distanceSquared(enemy)<=30.25&&tick>=bout.shelterCheckAt){
            bout.shelterCheckAt=tick+5;
            var away=own.toVector().subtract(enemy.toVector()).setY(0);
            if(away.lengthSquared()<.01)away=new Vector(0,0,1);
            away.normalize();
            for(int turn:new int[]{0,35,-35,65,-65}){
                var stand=enemy.clone().add(away.clone().rotateAroundY(Math.toRadians(turn)).multiply(3.65));
                stand.setY(own.getY());
                if(own.distanceSquared(stand)<.45||own.distanceSquared(stand)>9
                    ||!UhcTools.crystalEscapePath(player,stand)
                    ||pressure!=null&&BlastDamage.exposureDamage(player,pressure,true,null,stand)>=3
                    ||shelterAnchorAt(player,opponent,stand,options,bout.failedAnchor,tick<bout.retryAnchorAt)==null)continue;
                bout.shelterStand=stand;
                UhcTools.stopMining(actor);
                return stepRoute(bout,shelterWalk(own,stand),receipt);
            }
        }
        return stepRoute(bout,UhcTools.clearCrystalOpening(actor,opponent,bout.placedBlocks,true),receipt);
    }

    private static boolean besideFeet(Block block,Block feet){
        return block.getY()==feet.getY()
            &&Math.abs(block.getX()-feet.getX())+Math.abs(block.getZ()-feet.getZ())<=1;
    }

    private static Block existingFootAnchor(NativeControl.Actor actor,Player opponent){
        var player=actor.player();
        var feet=opponent.getLocation().getBlock();
        var cells=new ArrayList<Block>();
        cells.add(feet);
        for(var side:SIDES)cells.add(feet.getRelative(side));
        for(var cell:cells){
            if(!(cell.getBlockData() instanceof RespawnAnchor data)
                ||RespawnAnchorBlock.canSetSpawn(actor.handle.level(),position(cell))
                ||data.getCharges()==0&&amount(player,6,Material.GLOWSTONE)==0)continue;
            return cell;
        }
        return null;
    }

    private static boolean useExistingFootAnchor(NativeControl.Actor actor,Player opponent,Block cell,int tick,
                                                  Map<String,Object> receipt){
        if(hurtImmune(opponent))return false;
        var player=actor.player();
        if(aimBlock(player,cell,false)==null)return false;
        var damage=BlastDamage.estimate(player,opponent,center(cell,.5),true,null);
        if(!anchorDamageAllowed(damage,player,opponent,true))return false;
        UhcTools.stopMining(actor);
        if(!finishAnchor(actor,opponent,cell,damage,receipt,true))return false;
        receipt.put("existingFootAnchor",coordinates(cell));
        recordShelterBlast(bout(actor),cell,player.getLocation(),tick,receipt);
        return true;
    }

    private static boolean sealAndOpenFoot(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                           Map<String,Object> receipt){
        var player=actor.player();
        var eye=player.getEyeLocation();
        var feet=opponent.getLocation().getBlock();
        var block=bout.shelterFoot;
        if(block!=null&&!besideFeet(block,feet)){
            UhcTools.stopMining(actor);
            block=null;
            bout.shelterFoot=null;
        }
        if(block==null){
            double bestDistance=Double.POSITIVE_INFINITY;
            for(var side:SIDES){
                var candidate=feet.getRelative(side);
                if(!bout.placedBlocks.contains(candidate)||!arenaDebris(candidate)
                    ||candidate.getType()==Material.RESPAWN_ANCHOR||aimBlock(player,candidate,false)==null)continue;
                var point=center(candidate,.5);
                double distance=eye.toVector().distanceSquared(new Vector(point.x,point.y,point.z));
                if(distance<bestDistance){bestDistance=distance;block=candidate;}
            }
            if(block==null)return false;
        }
        if(block.getType()==Material.RESPAWN_ANCHOR)return false;
        if(!block.getType().isAir()){
            var route=UhcTools.mineShelterFoot(actor,block,bout.placedBlocks);
            if(route==null){
                if(!player.isOnGround()&&block.equals(bout.shelterFoot)&&tick<=bout.shelterSealedAt+8){
                    hold(bout,receipt);
                    return true;
                }
                bout.shelterFoot=null;
                return false;
            }
            bout.shelterFoot=block;
            if(!route.action().equals("shelter-foot-cut"))return stepRoute(bout,route,receipt);
            receipt.put("shelterFootOpened",coordinates(block));
        }
        if(bout.shelterFoot==null||!emptyPlacement(block))return false;
        if(hurtImmune(opponent)){
            hold(bout,receipt);
            return true;
        }
        var own=player.getLocation();
        var origin=center(block,.5);
        var away=own.toVector().subtract(new Vector(origin.x,own.getY(),origin.z));
        if(away.lengthSquared()>=.01&&own.distanceSquared(new Location(own.getWorld(),origin.x,origin.y,origin.z))<6.25){
            var stand=own.clone().add(away.normalize().multiply(.85));
            if(UhcTools.crystalEscapePath(player,stand)&&placementClick(stand.clone().add(0,player.getEyeHeight(),0),
                range(player),block,null,null)!=null)return stepRoute(bout,shelterWalk(own,stand),receipt);
            return false;
        }
        var damage=BlastDamage.estimate(player,opponent,origin,true,null);
        if(!anchorDamageAllowed(damage,player,opponent,true))return false;
        if(!damage.enoughTargetDamage(opponent)){
            if(!block.equals(bout.lastShelterAnchor)||tick>bout.shelterFollowUntil)return false;
            hold(bout,receipt);
            return true;
        }
        if(!place(actor,5,Material.RESPAWN_ANCHOR,block))return false;
        receipt.put("anchorConsumed",1);
        receipt.put("anchorPlacement",Map.of("anchor",coordinates(block)));
        damage=BlastDamage.estimate(player,opponent,origin,true,null);
        if(!finishAnchor(actor,opponent,block,damage,receipt,true)){hold(bout,receipt);return true;}
        recordShelterBlast(bout,block,player.getLocation(),tick,receipt);
        return true;
    }

    private static void recordShelterBlast(Bout bout,Block block,Location stand,int tick,Map<String,Object> receipt){
        receipt.put("shelterAnchor",true);
        receipt.put("anchorPriority",true);
        bout.lastShelterAnchor=block;
        bout.shelterStand=stand;
        bout.shelterFollowUntil=tick+10;
        hold(bout,receipt);
    }

    private static boolean shelterPearl(NativeControl.Actor actor,Player opponent,Bout bout,int tick,Vec3 pressure,
                                        List<Block> options,Map<String,Object> receipt){
        var player=actor.player();
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        if(!pearlAvailable(actor,bout,tick)||!player.isOnGround()||own.distanceSquared(enemy)<16)return false;
        bout.pearlRetry=tick+8;
        float cost=BlastDamage.pearlDamage(player);
        double health=effectiveHealth(player);
        if(cost>=health-1)return false;
        var eye=player.getEyeLocation();
        var approach=own.toVector().subtract(enemy.toVector()).setY(0).normalize();
        boolean liveAnchor=pressure!=null
            &&new Location(own.getWorld(),pressure.x,pressure.y,pressure.z).getBlock().getType()==Material.RESPAWN_ANCHOR;
        ShelterPearl best=null;
        for(int turn:new int[]{55,-55,80,-80,110,-110,25,-25}){
            var goal=enemy.clone().add(approach.clone().rotateAroundY(Math.toRadians(turn)).multiply(3.45));
            goal.setY(player.getLocation().getBlockY()+.02);
            if(!combatCell(goal)||goal.distanceSquared(own)<3)continue;
            var look=eye.clone().setDirection(goal.toVector().subtract(eye.toVector()));
            var landing=predictPearl(actor,opponent,look);
            if(landing==null||!favorableHeight(landing.position(),enemy)||own.distanceSquared(landing.position())<3
                ||!UhcTools.crystalEscapeLanding(player,landing.position())
                ||!UhcTools.crystalEscapeLanding(player,landing.impact())
                ||!attackPearlSavesTime(player,bout,landing,tick))continue;
            float incoming=pressure==null?0:Math.max(
                BlastDamage.exposureDamage(player,pressure,true,null,landing.position()),
                BlastDamage.exposureDamage(player,pressure,true,null,landing.impact()));
            if(liveAnchor&&incoming>=3)continue;
            if(!liveAnchor)incoming*=.2f;
            if(cost+incoming>=health-1)continue;
            var attack=shelterAnchorAt(player,opponent,landing.position(),options,bout.failedAnchor,tick<bout.retryAnchorAt);
            if(attack==null||attack.damage().self()+cost+incoming>=health)continue;
            double score=attack.damage().value()-incoming-cost-.2*landing.ticks();
            if(score>.75&&(best==null||score>best.score()))best=new ShelterPearl(look,landing,attack,score);
        }
        if(best==null||!launchAttackPearl(actor,bout,best.look(),best.landing(),best.attack().anchor(),"shelter-anchor",tick,receipt))
            return false;
        bout.shelterStand=null;
        bout.shelterFlank=null;
        return true;
    }

    private static UhcTools.Route shelterWalk(Location own,Location stand){
        var heading=stand.toVector().subtract(own.toVector()).setY(0);
        return new UhcTools.Route(heading.lengthSquared()>1?heading.normalize():heading,"shelter-anchor-angle");
    }

    private static List<Block> shelterAnchorCells(Location enemy){
        var feet=enemy.getBlock();
        var options=new ArrayList<Block>();
        for(var side:SIDES){
            var cell=feet.getRelative(side);
            if(emptyPlacement(cell))options.add(cell);
        }
        return options;
    }

    private static ShelterAnchor shelterAnchorAt(Player player,Player opponent,Location stand,List<Block> options,
                                                 Block failed,boolean skipFailed){
        return shelterAnchorAt(player,opponent,stand,options,failed,skipFailed,6.25);
    }
    private static ShelterAnchor shelterAnchorAt(Player player,Player opponent,Location stand,List<Block> options,
                                                 Block failed,boolean skipFailed,double maxTargetDistanceSquared){
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var eye=stand.clone().add(0,player.getEyeHeight(),0);
        var body=player.getBoundingBox().clone().shift(stand.toVector().subtract(own.toVector()));
        double reach=range(player);
        ShelterAnchor best=null;
        for(var anchor:options){
            if(skipFailed&&anchor.equals(failed)||body.overlaps(BoundingBox.of(anchor)))continue;
            var origin=center(anchor,.5);
            var blast=new Location(own.getWorld(),origin.x,origin.y,origin.z);
            if(stand.distanceSquared(blast)<6.25||enemy.distanceSquared(blast)>maxTargetDistanceSquared
                ||eye.distanceSquared(blast)>(reach+.85)*(reach+.85)
                ||placementClick(eye,reach,anchor,null,null)==null
                ||!visibleAnchor(eye,reach,anchor,null))continue;
            var direct=BlastDamage.estimate(player,opponent,origin,true,null,stand,enemy);
            if(!direct.enoughTargetDamage(opponent))continue;
            Block cover=null;
            var damage=direct;
            if(direct.self()>1&&amount(player,1,Material.OBSIDIAN)>0){
                var delta=blast.toVector().subtract(stand.toVector()).setY(0);
                for(double fraction:new double[]{.35,.53,.68}){
                    var cell=stand.clone().add(delta.clone().multiply(fraction)).getBlock();
                    if(cell.equals(anchor)||!canPlace(cell)||body.overlaps(BoundingBox.of(cell))
                        ||placementClick(eye,reach,cell,null,null)==null
                        ||placementClick(eye,reach,anchor,cell,null)==null
                        ||!visibleAnchor(eye,reach,anchor,cell))continue;
                    var shielded=BlastDamage.estimate(player,opponent,origin,true,cell,stand,enemy);
                    if(safeAttack(shielded,player,opponent)&&shielded.value()>damage.value()+.25){
                        damage=shielded;
                        cover=cell;
                    }
                }
            }
            if(safeAttack(damage,player,opponent)&&(best==null
                ||damage.value()-(cover==null?0:.25)>best.damage().value()-(best.cover()==null?0:.25)))
                best=new ShelterAnchor(anchor,cover,damage);
        }
        return best;
    }

    private static boolean visibleAnchor(Location eye,double reach,Block anchor,Block cover){
        if(visibleAnchorPoint(eye,reach,anchor.getLocation().add(.5,.5,.5),cover))return true;
        for(var offset:TOP_AIMS){
            if(visibleAnchorPoint(eye,reach,anchor.getLocation().add(offset[0],.999,offset[1]),cover))return true;
        }
        return false;
    }

    private static boolean visibleAnchorPoint(Location eye,double reach,Location point,Block cover){
        var direction=point.toVector().subtract(eye.toVector());
        double distance=direction.length();
        return distance<=reach&&distance>.001
            &&(cover==null||!blocksRay(eye,cover,new Vec3(point.getX(),point.getY(),point.getZ())))
            &&eye.getWorld().rayTraceBlocks(eye,direction,distance,FluidCollisionMode.NEVER,true)==null;
    }

    private static boolean tryAnchor(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                     boolean anchor,Map<String,Object> receipt){
        if(finishPendingAnchor(actor,opponent,bout,tick,receipt))return true;
        var player=actor.player();
        var selected=anchor?select(player,opponent,true,tick<bout.retryAnchorAt?bout.failedAnchor:null,
            player.getLocation(),opponent.getLocation(),null,false,receipt):null;
        return selected!=null&&attackAnchor(actor,opponent,bout,tick,selected,receipt);
    }

    private static boolean attackExistingExplosive(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                                    Map<String,Object> receipt){
        var crystal=actor.lastDispatchTick==tick?null:bestCrystal(actor.player(),opponent);
        var anchor=bestPlacedAnchor(actor,opponent,bout,tick);
        if(crystal!=null&&(anchor==null||crystal.score().value()>=anchor.damage().value())
            &&attackExistingCrystal(actor,opponent,bout,crystal,tick,receipt))return true;
        if(anchor!=null){
            UhcTools.stopMining(actor);
            if(finishAnchor(actor,opponent,anchor.block(),anchor.damage(),receipt)){
                receipt.put("reusedAnchor",coordinates(anchor.block()));
                receipt.put("anchorPriority",true);
                holdAfterBlast(actor,opponent,bout,receipt);
                return true;
            }
            bout.failedAnchor=anchor.block();bout.retryAnchorAt=tick+8;
            if(receipt.containsKey("glowstoneConsumed")){hold(bout,receipt);return true;}
        }
        return crystal!=null&&attackExistingCrystal(actor,opponent,bout,crystal,tick,receipt);
    }

    private static boolean attackExistingCrystal(NativeControl.Actor actor,Player opponent,Bout bout,CrystalHit hit,int tick,
                                                 Map<String,Object> receipt){
        UhcTools.stopMining(actor);
        if(!hitCrystal(actor,hit,tick,receipt))return false;
        receipt.put("reusedCrystal",coordinates(hit.crystal().getLocation().getBlock()));
        receipt.put("crystalMode",true);
        holdAfterBlast(actor,opponent,bout,receipt);
        return true;
    }

    private static PlacedAnchor bestPlacedAnchor(NativeControl.Actor actor,Player opponent,Bout bout,int tick){
        var player=actor.player();
        var own=player.getLocation();
        var ore=amount(player,6,Material.GLOWSTONE)>0;
        var world=own.getWorld();
        var level=actor.handle.level();
        var cursor=new BlockPos.MutableBlockPos();
        PlacedAnchor best=null;
        for(int dx=-4;dx<=4;dx++)for(int dz=-4;dz<=4;dz++)for(int dy=-2;dy<=2;dy++){
            if(dx*dx+dz*dz+dy*dy>21)continue;
            cursor.set(own.getBlockX()+dx,own.getBlockY()+dy,own.getBlockZ()+dz);
            var block=level.getBlockState(cursor);
            if(!(block.getBlock() instanceof RespawnAnchorBlock)||block.getValue(RespawnAnchorBlock.CHARGE)==0&&!ore
                ||RespawnAnchorBlock.canSetSpawn(level,cursor))continue;
            var cell=world.getBlockAt(cursor.getX(),cursor.getY(),cursor.getZ());
            if(!combatCell(cell.getLocation())||tick<bout.retryAnchorAt&&cell.equals(bout.failedAnchor)
                ||aimBlock(player,cell,false)==null)continue;
            var score=BlastDamage.estimate(player,opponent,center(cell,.5),true,null);
            if(safeAttack(score,player,opponent)&&(best==null||score.value()>best.damage().value()))
                best=new PlacedAnchor(cell,score);
        }
        return best;
    }
    private static boolean finishPendingAnchor(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                               Map<String,Object> receipt){
        var player=actor.player();
        if(bout.pendingAnchor!=null){
            var pending=bout.pendingAnchor;
            bout.pendingAnchor=null;
            if(tick<=bout.pendingUntil&&pending.getType()==Material.RESPAWN_ANCHOR){
                var score=BlastDamage.estimate(player,opponent,center(pending,.5),true,null);
                if(finishAnchor(actor,opponent,pending,score,receipt)){
                    receipt.put("anchorPriority",true);holdAfterBlast(actor,opponent,bout,receipt);return true;
                }
            }
        }
        return false;
    }

    private static boolean attackAnchor(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                        Block block,Map<String,Object> receipt){
        Player player=actor.player();
        UhcTools.stopMining(actor);
        var initial=BlastDamage.estimate(player,opponent,center(block,.5),true,null);
        if(initial.self()>1&&!receipt.containsKey("anchorBlastCover")){
            var plan=shelterAnchorAt(player,opponent,player.getLocation(),List.of(block),null,false);
            if(plan!=null&&plan.cover()!=null&&place(actor,1,Material.OBSIDIAN,plan.cover()))
                receipt.put("anchorBlastCover",coordinates(plan.cover()));
        }
        if(!place(actor,5,Material.RESPAWN_ANCHOR,block)){
            bout.failedAnchor=block;bout.retryAnchorAt=tick+12;
            receipt.put("anchorPlacementFailed",true);
            return false;
        }
        receipt.put("anchorConsumed",1);
        receipt.put("anchorPlacement",Map.of("anchor",coordinates(block)));
        var score=BlastDamage.estimate(player,opponent,center(block,.5),true,null);
        if(!safeAttack(score,player,opponent))return false;
        if(!finishAnchor(actor,opponent,block,score,receipt)){
            bout.pendingAnchor=block;bout.pendingUntil=tick+4;
            return false;
        }
        receipt.put("anchorPriority",true);
        holdAfterBlast(actor,opponent,bout,receipt);
        return true;
    }

    private static CrystalHit bestCrystal(Player player,Player opponent){
        return bestCrystal(player,opponent,null);
    }

    private static CrystalHit bestCrystal(Player player,Player opponent,Block roof){
        CrystalHit best=null;
        for(Entity e:player.getNearbyEntities(3.5,3.5,3.5))if(e instanceof EnderCrystal crystal){
            var hit=scoreCrystal(player,opponent,crystal,roof);
            if(hit!=null&&(best==null||hit.score().value()>best.score().value()))best=hit;
        }
        return best;
    }
    private static boolean spawnCrystal(NativeControl.Actor actor,Player opponent,Block base,int tick,Map<String,Object> receipt){
        return spawnCrystal(actor,opponent,base,tick,receipt,null);
    }

    private static boolean spawnCrystal(NativeControl.Actor actor,Player opponent,Block base,int tick,Map<String,Object> receipt,Block roof){
        var player=actor.player();
        if(base.getType().isAir()){
            if(click(actor,1,Material.OBSIDIAN,base.getRelative(BlockFace.DOWN),true)!=1)return false;
            receipt.put("basePlaced",true);receipt.put("obsidianConsumed",1);
        }
        var score=BlastDamage.estimate(player,opponent,center(base,1),false,null);
        if(roof==null?!safeAttack(score,player,opponent):!canBlastRoof(roof,center(base,1),score,player))return false;
        if(click(actor,2,Material.END_CRYSTAL,base,false)==1){
            var at=base.getLocation().add(.5,1,.5);
            receipt.put("crystalSpawned",true);receipt.put("crystalConsumed",1);
            for(var entity:player.getWorld().getNearbyEntities(at,.25,.25,.25,e->e instanceof EnderCrystal)){
                entity.addScoreboardTag(TAG);
                if(!actor.name.equals("WaveDogFather"))entity.addScoreboardTag(TAG+"-"+actor.name);
                hitCrystal(actor,scoreCrystal(player,opponent,(EnderCrystal)entity,roof),tick,receipt);
            }
            return true;
        }
        return false;
    }

    private static double effectiveHealth(Player player){
        return player.getHealth()+player.getAbsorptionAmount();
    }
    private static boolean reachSword(Player player,Player opponent){
        return player.getInventory().getHeldItemSlot()==0&&amount(player,0,Material.NETHERITE_SWORD)>0
            &&player.getCooledAttackStrength(.5f)>=.9
            &&opponent.getNoDamageTicks()<=opponent.getMaximumNoDamageTicks()/2
            &&NativeControl.sonMeleeLook(player.getEyeLocation(),opponent.getBoundingBox(),3)!=null;
    }
    private static boolean meleeStrike(NativeControl.Actor actor,Player opponent,Map<String,Object> receipt){
        var player=actor.player();
        if(NativeControl.reach(player,opponent)>3||!reachSword(player,opponent))return false;
        UhcTools.stopMining(actor);
        receipt.put("fatherMelee",true);
        if(player.getCooledAttackStrength(.5f)>.9){
            if(player.isOnGround()&&player.getFoodLevel()>6&&opponent.getY()<=player.getY()+.6)
                receipt.put("fatherKnockback",true);
            else if(!player.isOnGround()&&player.getFallDistance()>0&&player.getY()<=opponent.getY()+1)
                receipt.put("fatherFallingStrike",true);
        }
        return true;
    }
    static void meleeLanded(NativeControl.Actor actor,int tick){
        var bout=bout(actor);
        bout.positioning.madeContact(tick);
        bout.closeUntil=tick+8;
    }
    private static void restoreAppleSlot(Player player,Bout bout,Map<String,Object> receipt){
        if(bout.appleReturnSlot<0)return;
        var inventory=player.getInventory();
        if(inventory.getHeldItemSlot()==4)inventory.setHeldItemSlot(bout.appleReturnSlot);
        if(amount(player,4,Material.GOLDEN_APPLE)<bout.appleCount)receipt.put("appleFinished",true);
        bout.appleReturnSlot=-1;
    }
    static boolean wantsApple(double health,double maxHealth,double absorption,boolean regenerating){
        return absorption<.5||health<maxHealth-1&&!regenerating;
    }
    static boolean eatingApple(Player player){
        return player.hasActiveItem()&&player.getActiveItem().getType()==Material.GOLDEN_APPLE
            &&player.getInventory().getItemInMainHand().getType()==Material.GOLDEN_APPLE;
    }
    private static boolean recoverApple(NativeControl.Actor actor,Player opponent,Bout bout,BlastThreat threat,
                                        int tick,Map<String,Object> receipt){
        if(!canStartApple(actor))return false;
        var player=actor.player();
        var at=player.getLocation();
        var enemy=opponent.getLocation();
        var toward=enemy.toVector().subtract(at.toVector()).setY(0);
        double distance=toward.length();
        var retreat=UhcTools.crystalReposition(player,opponent,true,0);
        if(threat!=null&&threat.damage()>.75f){
            if(pressureCover(actor,bout,threat.origin(),threat.anchor(),tick,receipt)!=null){
                hold(bout,receipt);
                return true;
            }
            var escape=blastRun(player,opponent,threat,false);
            if(escape!=null)retreat=escape.heading();
        }else if(distance>12||distance>4.6&&!player.hasLineOfSight(opponent)){
            return startApple(actor,bout,receipt);
        }else if(distance>1&&distance<=9){
            // Check a plausible foot-level blast on the enemy side of the cover.
            var blastCell=enemy.clone().subtract(toward.normalize().multiply(Math.min(1.4,distance*.3))).getBlock();
            var origin=center(blastCell,.5);
            float exposure=Math.max(BlastDamage.exposureDamage(player,origin,true,null),
                BlastDamage.exposureDamage(player,center(blastCell,1),false,null));
            if(distance>3.4&&exposure<=.75f&&!player.hasLineOfSight(opponent))return startApple(actor,bout,receipt);
            if(pressureCover(actor,bout,origin,true,tick,receipt)!=null){
                hold(bout,receipt);
                return true;
            }
        }
        if(retreat.lengthSquared()>.01)return stepRoute(bout,new UhcTools.Route(retreat,"blast-escape-to-eat"),receipt);
        var opening=UhcTools.clearCrystalOpening(actor,opponent,bout.placedBlocks,true);
        if(opening!=null)return stepRoute(bout,opening,receipt);
        // Continue looking for an exit, but keep a combat response if boxed in.
        return false;
    }
    private static boolean canStartApple(NativeControl.Actor actor){
        var player=actor.player();
        return amount(player,4,Material.GOLDEN_APPLE)>0&&!player.isInLava()&&!player.hasActiveItem()&&!actor.handle.handActionLocked()
            &&wantsApple(player.getHealth(),player.getMaxHealth(),player.getAbsorptionAmount(),
                player.hasPotionEffect(org.bukkit.potion.PotionEffectType.REGENERATION));
    }
    private static boolean startApple(NativeControl.Actor actor,Bout bout,Map<String,Object> receipt){
        if(!canStartApple(actor))return false;
        var player=actor.player();
        int apples=amount(player,4,Material.GOLDEN_APPLE);
        UhcTools.stopMining(actor);
        var inventory=player.getInventory();
        int previous=inventory.getHeldItemSlot();
        inventory.setHeldItemSlot(4);
        actor.handle.gameMode.useItem(actor.handle,actor.handle.level(),actor.handle.getMainHandItem(),InteractionHand.MAIN_HAND);
        if(!eatingApple(player)){
            actor.handle.stopUsingItem();
            inventory.setHeldItemSlot(previous);
            return false;
        }
        bout.appleReturnSlot=previous;
        bout.appleCount=apples;
        receipt.put("appleStarted",true);
        hold(bout,receipt);
        return true;
    }
    private static void restock(Player player,Material material,int destination){
        var inventory=player.getInventory();
        var supply=inventory.getItem(destination);
        if(supply!=null&&!supply.getType().isAir())return;
        int slot=inventory.first(material);
        if(slot<0||slot>35)return;
        inventory.setItem(destination,inventory.getItem(slot));
        inventory.setItem(slot,null);
    }
    private static int materialStock(Player player,Material material){
        int total=0;
        for(var stack:player.getInventory().getStorageContents())
            if(stack!=null&&stack.getType()==material)total+=stack.getAmount();
        return total;
    }

    private static UhcTools.Route reclaimBlocks(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                                Map<String,Object> receipt){
        var player=actor.player();
        if(!player.isOnGround()){
            bout.reclaimBlock=null;
            return null;
        }
        var eye=player.getEyeLocation();
        var support=player.getBoundingBox().clone().shift(0,-.12,0);
        boolean resupplying=bout.positioning.resupplying(tick);
        int obsidian=materialStock(player,Material.OBSIDIAN);
        int anchors=materialStock(player,Material.RESPAWN_ANCHOR);
        boolean needObsidian=(resupplying||amount(player,2,Material.END_CRYSTAL)>0)&&obsidian<(resupplying?128:32);
        boolean needAnchors=(resupplying||amount(player,6,Material.GLOWSTONE)>0)&&anchors<(resupplying?64:16);
        if(!needObsidian&&!needAnchors){bout.reclaimBlock=null;return null;}
        bout.placedBlocks.removeIf(block->!arenaDebris(block));
        var candidates=new ArrayList<Block>();
        if(bout.reclaimBlock!=null)candidates.add(bout.reclaimBlock);
        bout.placedBlocks.stream().filter(block->!block.equals(bout.reclaimBlock)
                &&(needObsidian&&block.getType()==Material.OBSIDIAN||needAnchors&&block.getType()==Material.RESPAWN_ANCHOR)
                &&block.getLocation().add(.5,.5,.5).distanceSquared(eye)<=25)
            .sorted(Comparator.comparingDouble(block->block.getLocation().add(.5,.5,.5).distanceSquared(eye)
                +(block.getType()==Material.RESPAWN_ANCHOR&&anchors<4?-6:0)))
            .forEach(candidates::add);
        for(var block:candidates){
            var material=block.getType();
            if(!bout.placedBlocks.contains(block)||support.overlaps(BoundingBox.of(block))
                ||material!=Material.OBSIDIAN&&material!=Material.RESPAWN_ANCHOR
                ||block.equals(bout.pendingAnchor)&&tick<=bout.pendingUntil
                ||block.getLocation().distanceSquared(opponent.getLocation())<64
                ||!block.getWorld().getNearbyEntities(block.getLocation().add(.5,1.5,.5),1,1.5,1,
                    entity->entity instanceof EnderCrystal).isEmpty())continue;
            if(block.getBlockData() instanceof RespawnAnchor anchor&&anchor.getCharges()>0
                &&BlastDamage.exposureDamage(player,center(block,.5),true,null)>.75f){
                var stand=block.equals(bout.reclaimBlock)?bout.anchorMiningStand:null;
                if(stand==null||!UhcTools.crystalEscapePath(player,stand))
                    stand=coveredAnchorMiningStand(player,opponent,block);
                if(stand!=null&&player.getLocation().distanceSquared(stand)>.16){
                    bout.reclaimBlock=block;
                    bout.anchorMiningStand=stand;
                    var heading=stand.toVector().subtract(player.getLocation().toVector());
                    if(heading.lengthSquared()>1)heading.normalize();
                    return new UhcTools.Route(heading,"crystal-block-cover");
                }
            }
            var action=UhcTools.reclaimCrystalBlock(actor,block);
            if(action.isEmpty())continue;
            bout.anchorMiningStand=null;
            if(action.endsWith("-cutting"))bout.reclaimBlock=block;
            else{
                bout.reclaimBlock=null;
                if(action.endsWith("-cut")){
                    bout.placedBlocks.remove(block);
                    bout.opponentObsidian.remove(block);
                    receipt.put(material==Material.OBSIDIAN?"obsidianMined":"anchorMined",coordinates(block));
                }
            }
            return new UhcTools.Route(new Vector(),action);
        }
        bout.reclaimBlock=null;
        bout.anchorMiningStand=null;
        return null;
    }

    private static Location coveredAnchorMiningStand(Player player,Player opponent,Block anchor){
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var away=own.toVector().subtract(anchor.getLocation().add(.5,.5,.5).toVector()).setY(0);
        if(away.lengthSquared()<.01)return null;
        away.normalize();
        for(double step:new double[]{.65,1.25})for(int turn:new int[]{70,-70,105,-105,30,-30}){
            var stand=own.clone().add(away.clone().rotateAroundY(Math.toRadians(turn)).multiply(step));
            if(stand.distanceSquared(enemy)<Math.min(100,own.distanceSquared(enemy))
                ||!stand.clone().subtract(0,.2,0).getBlock().getType().isSolid()
                ||!UhcTools.crystalEscapePath(player,stand)
                ||aimBlock(stand.clone().add(0,player.getEyeHeight(),0),range(player),anchor,false,null)==null)continue;
            if(BlastDamage.exposureDamage(player,center(anchor,.5),true,null,stand)<=.75f)return stand;
        }
        return null;
    }

    private static UhcTools.Route takeMinedDrop(NativeControl.Actor actor,Player opponent,Bout bout,int tick,
                                                Map<String,Object> receipt){
        if(bout.minedDrops.isEmpty())return null;
        var player=actor.player();
        bout.minedDrops.entrySet().removeIf(entry->tick>entry.getValue()||!entry.getKey().isValid()||entry.getKey().isDead());
        if(!player.isOnGround()||nearbyEnemyPearl(actor,opponent))return null;
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var inventory=player.getInventory().getStorageContents();
        Location best=null;
        double bestCost=25;
        for(var item:bout.minedDrops.keySet()){
            var stack=item.getItemStack();
            if(Arrays.stream(inventory).noneMatch(slot->slot==null||slot.getType().isAir()
                ||slot.isSimilar(stack)&&slot.getAmount()<slot.getMaxStackSize()))continue;
            var next=item.getLocation();
            if(next.getWorld()!=own.getWorld()||Math.abs(next.getY()-own.getY())>1)continue;
            next.setY(own.getY());
            double distance=own.distanceSquared(next);
            double score=distance+(stack.getType()==Material.GLOWSTONE||stack.getType()==Material.GLOWSTONE_DUST?1.5:0);
            if(score>=bestCost||next.distanceSquared(enemy)<Math.min(25,own.distanceSquared(enemy))
                ||!UhcTools.crystalEscapePath(player,next))continue;
            if(distance>.36||item.getPickupDelay()<=10){best=next;bestCost=score;}
        }
        if(best==null)return null;
        receipt.put("minedDropTarget",List.of(best.getX(),best.getY(),best.getZ()));
        var heading=best.toVector().subtract(own.toVector());
        if(heading.lengthSquared()>1)heading.normalize();
        return new UhcTools.Route(heading,"crystal-block-collect");
    }
    private static void waitReceipt(Bout bout,Map<String,Object> receipt){
        var route=bout.waitRoute;
        receipt.put("blastWait",route.action());
        if(route.action().startsWith("crystal-melee-"))receipt.put("closeMeleeRoute",true);
        receipt.put("anchorHeading",List.of(route.heading().getX(),route.heading().getZ()));
    }
    private static void holdAfterBlast(NativeControl.Actor actor,Player opponent,Bout bout,Map<String,Object> receipt){
        hold(bout,receipt);
        if(bout.lastStride==null||bout.decidedTick-bout.lastStrideTick>4
            ||!receipt.containsKey("crystalStruck")&&!receipt.containsKey("anchorDetonated"))return;
        var player=actor.player();
        if(!player.isOnGround()||player.getWorld()!=opponent.getWorld())return;
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var heading=bout.lastStride.heading().clone().setY(0);
        var next=own.clone().add(heading.clone().multiply(.68));
        if(next.distanceSquared(enemy)<Math.min(16,own.distanceSquared(enemy))
            ||next.getBlockY()>enemy.getBlockY()
            ||!next.clone().subtract(0,.2,0).getBlock().getType().isSolid()
            ||!UhcTools.crystalEscapePath(player,next))return;
        bout.blastStride=List.of(heading.getX(),heading.getZ());
        receipt.put("blastStride",true);
        receipt.put("anchorHeading",bout.blastStride);
    }
    private static void hold(Bout bout,Map<String,Object> receipt){bout.hold=true;receipt.put("holdPosition",true);}
}
