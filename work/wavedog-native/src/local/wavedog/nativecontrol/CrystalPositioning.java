package local.wavedog.nativecontrol;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.world.phys.Vec3;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/** Repositions after an obstructed exchange without interrupting a working attack. */
final class CrystalPositioning {
    private static final int STALL_TICKS=28;
    private static final int ROUTE_TICKS=32;
    private static final int RECHECK_TICKS=12;
    private static final int[] FLANK_TURNS={65,-65,95,-95,125,-125};
    private static final int[] RETREAT_TURNS={0,35,-35,65,-65};
    private static final int[] APPROACH_TURNS={0,24,-24,48,-48,72,-72};
    private record Approach(Location at,String action,double value){}
    private enum Phase { ENGAGE, FLANK, DISENGAGE, REENTER }
    private Location progressOrigin,enemyOrigin,destination,abandoned;
    private int lastProgress,retryAt,routeUntil;
    private boolean clearingRear;
    private Phase phase=Phase.ENGAGE;
    private Approach approach;
    private int approachUntil;
    private final ArrayDeque<Location> wallRoute=new ArrayDeque<>();
    private int blockedSince=-1, withdrawalRetry, resupplyUntil=-1;
    private int reapproachUntil=-1;
    private boolean withdrawing;
    private Location withdrawalProgress,failedWaypoint;
    private int withdrawalMovedAt;
    private Location recentOwn,recentEnemy;
    private double recentHealth,recentEnemyHealth;
    private int lastMeaningfulTick;
    private final LoopMonitor loops=new LoopMonitor();
    private final StationaryMonitor stationary=new StationaryMonitor();
    private Location correctionOrigin;
    private int correctingUntil=-1;
    private String previousRoute="idle";

    static final class StationaryMonitor {
        private double x,y,z;
        private int since,lastTick=-1000;

        boolean sample(double nextX,double nextY,double nextZ,String action,int tick){
            double dx=nextX-x,dy=nextY-y,dz=nextZ-z;
            if(tick-lastTick!=1||dx*dx+dy*dy+dz*dz>.045||action.endsWith("-cutting")
                ||action.equals("crystal-block-collect")){
                x=nextX;y=nextY;z=nextZ;
                since=tick;
            }
            lastTick=tick;
            return tick-since>=28;
        }

        void reset(){lastTick=-1000;}
    }

    static final class LoopMonitor {
        private record Cell(long x,long z){}
        private record Entry(Cell cell,int tick){}
        private final ArrayDeque<Entry> visits=new ArrayDeque<>();
        private final Map<Cell,Integer> counts=new HashMap<>();
        private Cell cell;
        private String action="idle";
        private int lastSample=-1000, lastTransition=-1000, cutsInterrupted, emptyPlans;

        String sample(double x,double z,String next,int tick){
            if(tick-lastSample<3)return null;
            lastSample=tick;
            while(!visits.isEmpty()&&tick-visits.getFirst().tick()>80){
                var old=visits.removeFirst().cell();
                counts.computeIfPresent(old,(key,n)->n==1?null:n-1);
            }
            if(tick-lastTransition>60)cutsInterrupted=0;
            if(action.equals("blast-rear-cutting")&&!next.startsWith("blast-rear-")){
                cutsInterrupted++;
                lastTransition=tick;
            }
            action=next;
            if(cutsInterrupted>=3)return "rear-cut-restarted";
            var at=new Cell(Math.round(x*1.5),Math.round(z*1.5));
            if(at.equals(cell))return null;
            cell=at;
            visits.addLast(new Entry(at,tick));
            int times=counts.merge(at,1,Integer::sum);
            if(times>=4&&tick-visits.getFirst().tick()>=24)return "returned-to-same-position";
            return null;
        }

        boolean searchFailed(){return ++emptyPlans>=3;}
        void foundRoute(){emptyPlans=0;}
        void reset(){
            visits.clear();counts.clear();cell=null;action="idle";emptyPlans=0;cutsInterrupted=0;
        }
    }

    int observeProgress(Player player,Player opponent,int tick,Map<String,Object> receipt){
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        double health=player.getHealth()+player.getAbsorptionAmount();
        double enemyHealth=opponent.getHealth()+opponent.getAbsorptionAmount();
        if(recentOwn==null||own.distanceSquared(recentOwn)>1.44||enemy.distanceSquared(recentEnemy)>1.44
            ||Math.abs(health-recentHealth)>.75||Math.abs(enemyHealth-recentEnemyHealth)>.75){
            recentOwn=own;recentEnemy=enemy;recentHealth=health;recentEnemyHealth=enemyHealth;
            lastMeaningfulTick=tick;
        }
        var repeat=loops.sample(own.getX(),own.getZ(),previousRoute,tick);
        boolean standing=stationary.sample(own.getX(),own.getY(),own.getZ(),previousRoute,tick);
        previousRoute="idle";
        if(repeat==null&&standing)repeat="stationary-no-progress";
        if(repeat!=null&&tick>correctingUntil)correctLoop(own,tick,repeat,receipt);
        if(tick<=correctingUntil&&correctionOrigin.distanceSquared(own)>25)finishCorrection();
        return tick-lastMeaningfulTick;
    }

    void routeSelected(String action,int tick){
        previousRoute=action;
        if(action.endsWith("-cut")){
            finishCorrection();
            wallRoute.clear();
            withdrawalRetry=tick+1;
        }
    }

    private void correctLoop(Location own,int tick,String reason,Map<String,Object> receipt){
        correctionOrigin=own;
        correctingUntil=tick+70;
        failedWaypoint=wallRoute.peekFirst();
        wallRoute.clear();
        finishRoute();
        blockedSince=tick-12;
        withdrawalRetry=tick;
        loops.reset();
        receipt.put("loopCorrection",Map.of("reason",reason,"origin",java.util.List.of(own.getX(),own.getY(),own.getZ())));
    }

    private void finishCorrection(){
        correctingUntil=-1;correctionOrigin=null;
        loops.reset();
        stationary.reset();
    }

    boolean correcting(int tick){return tick<=correctingUntil;}

    void terrainChanged(int tick){lastMeaningfulTick=tick;}

    void madeContact(int tick){
        finishCorrection();
        wallRoute.clear();blockedSince=-1;resupplyUntil=-1;reapproachUntil=-1;failedWaypoint=null;
        if(phase==Phase.DISENGAGE)return;
        lastProgress=tick;
        progressOrigin=null;
        finishRoute();
    }

    void prepareContact(int tick){
        finishCorrection();
        wallRoute.clear();blockedSince=-1;resupplyUntil=-1;reapproachUntil=-1;failedWaypoint=null;
        finishRoute();
        progressOrigin=null;
        retryAt=tick+RECHECK_TICKS;
    }

    UhcTools.Route resolveWall(NativeControl.Actor actor,Player target,boolean visible,boolean fortified,
                               boolean anchor,boolean crystal,Vec3 blast,boolean anchorBlast,int tick,int idle,
                               Map<String,Object> receipt){
        var player=actor.player();
        var own=player.getLocation();
        var enemy=target.getLocation();
        boolean correcting=tick<=correctingUntil;
        if((!correcting&&visible&&wallRoute.isEmpty()&&(idle<STALL_TICKS||own.distanceSquared(enemy)<25))
            ||player.isInWater()||player.isInLava()){
            blockedSince=-1;
            wallRoute.clear();
            return null;
        }
        if(!player.isOnGround())return null;
        if(!wallRoute.isEmpty()){
            if(own.distanceSquared(withdrawalProgress)>.13){
                withdrawalProgress=own;
                withdrawalMovedAt=tick;
            }
            while(!wallRoute.isEmpty()&&own.distanceSquared(wallRoute.getFirst())<=.16)wallRoute.removeFirst();
            if(wallRoute.isEmpty()){
                if(withdrawing)resupplyUntil=tick+85;
                reapproachUntil=tick+110;
                blockedSince=-1;
                failedWaypoint=null;
                return null;
            }
            var next=wallRoute.getFirst();
            if(tick-withdrawalMovedAt<=14&&safeTravel(player,target,next,blast,anchorBlast,false))
                return wallStep(own,next);
            failedWaypoint=next;
            wallRoute.clear();
        }
        if(blockedSince<0)blockedSince=tick;
        if(tick-blockedSince<12||tick<withdrawalRetry)return null;
        withdrawalRetry=tick+10;
        withdrawing=own.distanceSquared(enemy)<64&&tick>reapproachUntil;
        float exposure=blast==null?0:BlastDamage.exposureDamage(player,blast,anchorBlast,null);
        var plan=UhcTools.crystalWallPath(player,target,withdrawing,correcting?correctionOrigin:null,at->
            (failedWaypoint==null||at.distanceSquared(failedWaypoint)>.15)
                &&(blast==null||BlastDamage.exposureDamage(player,blast,anchorBlast,null,at)<=exposure+.25f),
            at->fortified||!anchor&&!crystal||at.distanceSquared(enemy)>64?0:
                Math.min(4,CrystalActions.safeBlastValue(player,target,at,enemy,anchor,crystal))*.4);
        var route=plan.path();
        receipt.put("wallDecision",Map.of("intent",withdrawing?"withdraw":"reenter","idleTicks",idle,
            "candidates",plan.evaluated(),"comparable",plan.comparable(),"score",plan.score(),
            "destinationGap",plan.gap(),"steps",route.size()));
        if(!route.isEmpty()&&safeTravel(player,target,route.getFirst(),blast,anchorBlast,false)){
            loops.foundRoute();
            finishRoute();
            wallRoute.addAll(route);
            withdrawalProgress=own;
            withdrawalMovedAt=tick;
            return wallStep(own,wallRoute.getFirst());
        }
        if(loops.searchFailed()&&!correcting)correctLoop(own,tick,"same-search-no-route",receipt);
        failedWaypoint=null;
        return null;
    }

    boolean resupplying(int tick){return tick<=resupplyUntil;}
    boolean reentering(){return !withdrawing&&!wallRoute.isEmpty();}

    boolean wallExitNeeded(int tick){return blockedSince>=0&&tick-blockedSince>=12&&wallRoute.isEmpty();}
    boolean wallPearlNeeded(int tick){return wallExitNeeded(tick)&&tick-blockedSince>=36;}

    UhcTools.Route walkWallExit(Player player,Player opponent,int tick){
        if(!player.isOnGround()||player.isInWater()||player.isInLava())return null;
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        var away=horizontal(enemy,own);
        if(away.lengthSquared()<.01)return null;
        away.normalize();
        double gap=own.distance(enemy);
        Location best=null;
        double bestValue=0;
        for(int turn:new int[]{0,35,-35,65,-65,88,-88})for(double length:new double[]{2.5,1.35}){
            var end=own.clone().add(away.clone().rotateAroundY(Math.toRadians(turn)).multiply(length));
            double gain=end.distance(enemy)-gap;
            if(gain<.12||!safeTravel(player,opponent,end,null,false,true))continue;
            double value=gain+.3*length;
            if(tick<=correctingUntil)value+=Math.min(2,end.distance(correctionOrigin))*.3;
            if(value>bestValue){best=end;bestValue=value;}
        }
        if(best==null)return null;
        finishRoute();
        withdrawing=true;
        wallRoute.addLast(best);
        withdrawalProgress=own;
        withdrawalMovedAt=tick;
        loops.foundRoute();
        return wallStep(own,best);
    }

    private UhcTools.Route wallStep(Location own,Location next){
        var heading=horizontal(own,next);
        if(heading.lengthSquared()>1)heading.normalize();
        return new UhcTools.Route(heading,withdrawing?"crystal-wall-withdrawal":"crystal-wall-reentry");
    }

    UhcTools.Route approach(NativeControl.Actor actor,Player opponent,boolean visible,int tick){
        var player=actor.player();
        var start=player.getLocation();
        var target=opponent.getLocation();
        if(!player.isOnGround()||start.distanceSquared(target)<16){approach=null;return null;}
        if(approach!=null&&tick<=approachUntil&&start.distanceSquared(approach.at())>.21
            &&clearApproach(player,target,approach.at()))return followApproach(start);
        approach=null;
        var candidates=new ArrayList<Approach>();
        var toward=horizontal(start,target).normalize();
        var detour=UhcTools.aroundWall(actor,opponent,tick);
        if(detour!=null){
            var next=start.clone().add(detour.clone().multiply(1.2));
            if(clearApproach(player,target,next))candidates.add(new Approach(next,"crystal-detour",visible?.40:1.1));
        }
        if(visible){
            for(int turn:APPROACH_TURNS){
                var heading=toward.clone().rotateAroundY(Math.toRadians(turn));
                var next=start.clone().add(heading.multiply(1.55));
                if(!clearApproach(player,target,next))continue;
                double gain=start.distance(target)-next.distance(target);
                if(gain>=.18)candidates.add(new Approach(next,"pursuit-blast",gain));
            }
        }
        if(candidates.isEmpty())return null;
        double best=candidates.stream().mapToDouble(Approach::value).max().orElseThrow();
        candidates.removeIf(candidate->candidate.value()<best-.30);
        var random=ThreadLocalRandom.current();
        approach=candidates.get(random.nextInt(candidates.size()));
        approachUntil=tick+random.nextInt(14,23);
        return followApproach(start);
    }

    private UhcTools.Route followApproach(Location start){
        var heading=horizontal(start,approach.at());
        if(heading.lengthSquared()>1)heading.normalize();
        return new UhcTools.Route(heading,approach.action());
    }

    private static boolean clearApproach(Player player,Location target,Location end){
        return end.distanceSquared(target)>12.25&&end.getBlockY()<=target.getBlockY()
            &&CrystalActions.combatCell(end)&&end.clone().subtract(0,.2,0).getBlock().getType().isSolid()
            &&UhcTools.crystalEscapePath(player,end);
    }

    UhcTools.Route closeFootwork(Player player,Player opponent,double reach,int tick){
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        if(player.isInWater()||player.isInLava()||own.getY()>enemy.getY()+.8)return null;
        var toward=horizontal(own,enemy);
        if(player.isOnGround()&&toward.lengthSquared()>.02){
            toward.normalize();
            double radial=opponent.getVelocity().subtract(player.getVelocity()).setY(0).dot(toward);
            double projected=reach+Math.clamp(radial*2,-.4,.4);
            boolean advancing=projected>3.02||reach>3&&radial>=-.05;
            if(advancing||projected<2.35){
                var movement=advancing?toward:toward.multiply(-1);
                double speed=advancing?(reach>3.65?1:.55):.45;
                for(int turn:new int[]{0,30,-30}){
                    var heading=movement.clone().rotateAroundY(Math.toRadians(turn));
                    var end=own.clone().add(heading.clone().multiply(.85));
                    if(end.getBlockY()<=enemy.getBlockY()&&UhcTools.crystalEscapePath(player,end))
                        return new UhcTools.Route(heading.multiply(speed),
                            advancing?"crystal-melee-approach":"crystal-melee-backstep");
                }
            }
        }
        return correcting(tick)?null:new UhcTools.Route(new Vector(),"crystal-melee-charge");
    }

    UhcTools.Route escapeBlast(NativeControl.Actor actor,Player opponent,Vec3 blast,boolean anchorBlast,int tick){
        var player=actor.player();
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        if(!player.isOnGround())return null;
        if(phase==Phase.DISENGAGE&&destination!=null&&tick<=routeUntil&&own.distanceSquared(destination)>.28
            &&safeTravel(player,opponent,destination,blast,anchorBlast,true))return steer(own);
        if(tick<retryAt)return null;
        retryAt=tick+RECHECK_TICKS;
        var end=retreat(player,opponent,own,enemy,blast,anchorBlast);
        if(end==null)return null;
        float before=BlastDamage.exposureDamage(player,blast,anchorBlast,null,own);
        float after=BlastDamage.exposureDamage(player,blast,anchorBlast,null,end);
        if(after>=before-.35f)return null;
        abandoned=own;
        destination=end;
        phase=Phase.DISENGAGE;
        routeUntil=tick+ROUTE_TICKS;
        return steer(own);
    }

    UhcTools.Route recover(NativeControl.Actor actor,Player opponent,boolean fortified,
                          boolean anchor,boolean crystal,Vec3 blast,boolean anchorBlast,int tick){
        var player=actor.player();
        var own=player.getLocation();
        var enemy=opponent.getLocation();
        if(player.isInWater()||player.isInLava()){
            finishRoute();progressOrigin=null;
            return null;
        }
        if(!player.isOnGround())return null;
        if(phase==Phase.DISENGAGE){
            if(destination!=null&&tick<=routeUntil&&own.distanceSquared(destination)>.28
                &&safeTravel(player,opponent,destination,blast,anchorBlast,true))
                return steer(own);
            phase=Phase.REENTER;
            destination=null;
            retryAt=tick;
        }
        if(phase==Phase.FLANK||phase==Phase.REENTER){
            if(destination!=null&&tick<=routeUntil&&own.distanceSquared(destination)>.28
                &&safeTravel(player,opponent,destination,blast,anchorBlast,false))
                return steer(own);
            if(phase==Phase.FLANK||destination!=null&&own.distanceSquared(destination)<=.28){
                finishRoute();
                progressOrigin=own;enemyOrigin=enemy;lastProgress=tick;
                return null;
            }
            destination=null;
            if(!fortified&&tick>=retryAt&&(anchor||crystal)){
                retryAt=tick+RECHECK_TICKS;
                if(own.distanceSquared(abandoned)>=4&&own.getBlockY()<=enemy.getBlockY()
                    &&CrystalActions.safeBlastValue(player,opponent,own,enemy,anchor,crystal)>=2){
                    madeContact(tick);
                    return null;
                }
                destination=flank(player,opponent,own,enemy,anchor,crystal,blast,anchorBlast,0,abandoned);
                if(destination!=null){
                    routeUntil=tick+ROUTE_TICKS;
                    return steer(own);
                }
            }
            finishRoute();
            progressOrigin=own;enemyOrigin=enemy;lastProgress=tick;
            return null;
        }
        double separation=own.distanceSquared(enemy);
        boolean exposedHigh=own.getBlockY()>enemy.getBlockY();
        if(separation>100||!anchor&&!crystal&&player.hasLineOfSight(opponent)&&!exposedHigh){
            progressOrigin=null;
            return null;
        }
        // Small lateral loops do not reset the timer. The opponent must leave
        // the exchange area, or a real attack must land, to count as progress.
        if(progressOrigin==null||enemyOrigin.distanceSquared(enemy)>16){
            progressOrigin=own;enemyOrigin=enemy;lastProgress=tick;
            return null;
        }
        if(!exposedHigh&&tick-lastProgress<STALL_TICKS)return null;
        if(tick<retryAt)return clearingRear?UhcTools.clearRear(actor,opponent):null;
        retryAt=tick+RECHECK_TICKS;
        if(!fortified&&(anchor||crystal)){
            float current=CrystalActions.safeBlastValue(player,opponent,own,enemy,anchor,crystal);
            if(current>=2&&!exposedHigh)return null;
            destination=flank(player,opponent,own,enemy,anchor,crystal,blast,anchorBlast,exposedHigh?0:current,null);
            if(destination!=null){
                phase=Phase.FLANK;routeUntil=tick+ROUTE_TICKS;
                return steer(own);
            }
        }
        destination=retreat(player,opponent,own,enemy,blast,anchorBlast);
        if(destination==null){
            var opening=UhcTools.clearRear(actor,opponent);
            clearingRear=opening!=null;
            return opening;
        }
        clearingRear=false;
        abandoned=own;
        phase=Phase.DISENGAGE;routeUntil=tick+ROUTE_TICKS;
        return steer(own);
    }

    private void finishRoute(){
        phase=Phase.ENGAGE;
        destination=null;
        abandoned=null;
        clearingRear=false;
        approach=null;
    }

    private UhcTools.Route steer(Location own){
        var heading=destination.toVector().subtract(own.toVector()).setY(0);
        if(heading.lengthSquared()>1)heading.normalize();
        return new UhcTools.Route(heading,switch(phase){
            case DISENGAGE -> "crystal-disengage";
            case REENTER -> "crystal-reengage";
            default -> "crystal-flank";
        });
    }

    private static Location flank(Player player,Player target,Location own,Location enemy,boolean anchor,boolean crystal,
                                  Vec3 blast,boolean anchorBlast,float current,Location abandoned){
        var sideways=horizontal(own,enemy);
        if(sideways.lengthSquared()<.01)return null;
        sideways.normalize();
        float best=Math.max(.65f,current+.6f);
        Location winner=null;
        int[] turns=abandoned==null?FLANK_TURNS:new int[]{40,-40,70,-70,100,-100};
        for(int turn:turns){
            var end=own.clone().add(sideways.clone().rotateAroundY(Math.toRadians(turn)).multiply(abandoned==null?2.65:3.65));
            end=supportedCell(end,enemy);
            if(end==null||abandoned!=null&&end.distanceSquared(abandoned)<6.25)continue;
            double gap=end.distanceSquared(enemy);
            if(gap<12.25||gap>49||!clearAngle(player,target,end)
                ||!safeTravel(player,target,end,blast,anchorBlast,false))continue;
            float value=CrystalActions.safeBlastValue(player,target,end,enemy,anchor,crystal);
            if(value<=0)continue;
            value+=end.getBlockY()==enemy.getBlockY()-1?.25f:0;
            if(value>best){best=value;winner=end;}
        }
        return winner;
    }

    private static Location retreat(Player player,Player target,Location own,Location enemy,Vec3 blast,boolean anchorBlast){
        var away=horizontal(enemy,own);
        if(away.lengthSquared()<.01)return null;
        away.normalize();
        double distance=own.distance(enemy);
        double length=Math.clamp(7.1-distance,2.3,4.25);
        var candidates=new ArrayList<Approach>();
        for(int turn:RETREAT_TURNS){
            var end=own.clone().add(away.clone().rotateAroundY(Math.toRadians(turn)).multiply(length));
            end=supportedCell(end,enemy);
            if(end==null)continue;
            if(end.distance(enemy)<distance+1.1||!safeTravel(player,target,end,blast,anchorBlast,true))continue;
            double room=CrystalActions.arenaColumn(end)?Math.min(Math.min(end.getX()-992,1037-end.getX()),
                Math.min(end.getZ()-992,1037-end.getZ())):4;
            double score=end.distance(enemy)+.6*Math.min(6,room)-(clearAngle(player,target,end)?1.0:0)-Math.abs(turn)*.01;
            candidates.add(new Approach(end,"crystal-disengage",score));
        }
        if(candidates.isEmpty())return null;
        double best=candidates.stream().mapToDouble(Approach::value).max().orElseThrow();
        candidates.removeIf(candidate->candidate.value()<best-.25);
        return candidates.get(ThreadLocalRandom.current().nextInt(candidates.size())).at();
    }

    private static Location supportedCell(Location end,Location opponent){
        if(end.getBlockY()<=opponent.getBlockY()&&end.getBlockY()>=opponent.getBlockY()-1
            &&end.clone().subtract(0,.2,0).getBlock().getType().isSolid())return end;
        var lower=end.clone().subtract(0,1,0);
        return lower.getBlockY()>=opponent.getBlockY()-1&&lower.getBlockY()<=opponent.getBlockY()
            &&lower.clone().subtract(0,.2,0).getBlock().getType().isSolid()?lower:null;
    }

    private static boolean safeTravel(Player player,Player opponent,Location end,Vec3 blast,boolean anchorBlast,boolean retreat){
        var start=player.getLocation();
        var enemy=opponent.getLocation();
        if(!CrystalActions.combatCell(end)||end.getBlockY()>enemy.getBlockY()
            ||!UhcTools.crystalEscapePath(player,end))return false;
        var delta=end.toVector().subtract(start.toVector()).setY(0);
        double safeReach=Math.min(start.distance(enemy),3.45);
        var enemyMotion=opponent.getVelocity().setY(0);
        if(enemyMotion.lengthSquared()>.30)enemyMotion.normalize().multiply(.55);
        float exposure=blast==null?0:BlastDamage.exposureDamage(player,blast,anchorBlast,null,start);
        for(double progress:new double[]{.35,.7,1}){
            var at=start.clone().add(delta.clone().multiply(progress));
            if(!at.clone().subtract(0,.2,0).getBlock().getType().isSolid()&&end.getBlockY()<start.getBlockY())
                at.setY(end.getY());
            if(!at.clone().subtract(0,.2,0).getBlock().getType().isSolid()||at.distance(enemy)<safeReach)return false;
            if(!retreat&&at.toVector().distance(enemy.toVector().add(enemyMotion.clone().multiply(4*progress)))<safeReach)
                return false;
            if(blast!=null){
                float damage=BlastDamage.exposureDamage(player,blast,anchorBlast,null,at);
                if(damage>exposure+.4f||!retreat&&damage>2.5f)return false;
            }
        }
        return !retreat||end.distanceSquared(enemy)>start.distanceSquared(enemy);
    }

    private static boolean clearAngle(Player player,Player opponent,Location from){
        var eye=from.clone().add(0,player.getEyeHeight(),0);
        var direction=opponent.getLocation().add(0,opponent.getHeight()*.68,0).toVector().subtract(eye.toVector());
        return direction.lengthSquared()>.01
            &&from.getWorld().rayTraceBlocks(eye,direction,direction.length(),FluidCollisionMode.NEVER,true)==null;
    }

    private static Vector horizontal(Location from,Location to){
        return to.toVector().subtract(from.toVector()).setY(0);
    }
}
