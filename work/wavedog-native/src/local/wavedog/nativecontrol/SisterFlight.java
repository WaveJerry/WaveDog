package local.wavedog.nativecontrol;

import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/** Short-horizon flight prediction in server ticks, using the player's collision box. */
final class SisterFlight {
    private static final int HORIZON=12;
    private static final double LAND_SPEED=.36, EDGE_MARGIN=.75, EPSILON=1e-5;
    private static final int[] TURNS={0,35,-35,70,-70,115,-115,175};
    private static final double[] LAND_PITCH={.23,.55}, AVOID_PITCH={.12,.48};
    private final NativePlayer pilot;
    private final AABB start;
    private final Vec3 velocity;
    private final int rocketTicks;

    record Impact(String kind,int tick,double speed,Vec3 feet) {
        boolean dangerous(){return !"clear".equals(kind)&&(!"ground".equals(kind)||speed>LAND_SPEED);}
    }

    record Course(Vector heading,Impact impact,String reason) {}

    SisterFlight(NativePlayer pilot,Vector motion,int tick,int lastRocket){
        this.pilot=pilot;
        var box=pilot.getBoundingBox();
        start=new AABB(box.minX,box.minY,box.minZ,box.maxX,box.minY+.6,box.maxZ);
        velocity=new Vec3(motion.getX(),motion.getY(),motion.getZ());
        rocketTicks=tick-lastRocket<34?rocketTicks(pilot):0;
    }

    private static int rocketTicks(net.minecraft.server.level.ServerPlayer player){
        int remaining=0;
        for(var rocket:player.level().getEntitiesOfClass(FireworkRocketEntity.class,player.getBoundingBox().inflate(4),
                entity->entity.attachedToEntity==player)){
            remaining=Math.max(remaining,rocket.lifetime-rocket.life+1);
        }
        return remaining;
    }

    // The carried firework and Elytra update velocity before it is integrated.
    private static Vec3 glideStep(Vec3 motion,Vec3 look,boolean rocket){
        if(rocket)motion=motion.scale(.5).add(look.scale(.85));
        double planar=motion.horizontalDistance();
        var heading=look.horizontalDistance()>EPSILON?new Vec3(look.x,0,look.z).normalize():Vec3.ZERO;
        double lift=1-look.y*look.y;
        motion=motion.add(0,.08*(-1+.75*lift),0);
        if(motion.y<0&&heading!=Vec3.ZERO){
            double up=-motion.y*.1*lift;
            motion=motion.add(heading.x*up,up,heading.z*up);
        }
        if(look.y>0&&heading!=Vec3.ZERO){
            double pull=planar*look.y*.04;
            motion=motion.add(-heading.x*pull,3.2*pull,-heading.z*pull);
        }
        if(heading!=Vec3.ZERO){
            motion=motion.add((heading.x*planar-motion.x)*.1,0,(heading.z*planar-motion.z)*.1);
        }
        return motion.multiply(.99,.98,.99);
    }

    static Vector[] targetPath(Player player,Vector motion,double groundY,int horizon){
        var path=new Vector[horizon+1];
        var handle=((CraftPlayer)player).getHandle();
        var pos=handle.position();
        var velocity=new Vec3(motion.getX(),motion.getY(),motion.getZ());
        boolean grounded=player.isOnGround(),gliding=player.isGliding();
        int thrust=gliding?rocketTicks(handle):0;
        var look=handle.getLookAngle();
        for(int tick=0;tick<=horizon;tick++){
            path[tick]=new Vector(pos.x,pos.y,pos.z);
            if(gliding)velocity=glideStep(velocity,look,tick<thrust);
            pos=pos.add(velocity);
            if(pos.y<=groundY){
                pos=new Vec3(pos.x,groundY,pos.z);
                grounded=true;gliding=false;
                velocity=velocity.multiply(1,0,1);
            }
            if(!gliding&&!grounded)velocity=velocity.add(0,-.08,0).multiply(.91,.98,.91);
        }
        return path;
    }

    Impact glide(Vector heading,boolean newRocket){
        var direction=new Vec3(heading.getX(),heading.getY(),heading.getZ()).normalize();
        return project(start,direction,newRocket?HORIZON:rocketTicks,HORIZON);
    }

    boolean safeFoodFlight(Vector heading,Vector[] enemy,boolean enemyGliding){
        var direction=new Vec3(heading.getX(),heading.getY(),heading.getZ()).normalize();
        int ticks=enemy.length-1;
        return project(start,direction,rocketTicks,ticks,enemy,enemyGliding).tick()>ticks;
    }

    Impact falling(int limit){
        var chest=new AABB(start.minX,start.minY,start.minZ,start.maxX,start.minY+1.8,start.maxZ);
        return project(chest,null,0,limit);
    }

    private Impact project(AABB box,Vec3 direction,int boost,int limit){
        return project(box,direction,boost,limit,null,false);
    }

    private Impact project(AABB box,Vec3 direction,int boost,int limit,Vector[] enemy,boolean enemyGliding){
        var border=pilot.level().getWorldBorder();
        var motion=velocity;
        for(int tick=1;tick<=limit;tick++){
            if(direction!=null)motion=glideStep(motion,direction,tick<=boost);
            var next=box.move(motion);
            if(next.minX<border.getMinX()+EDGE_MARGIN&&motion.x<0||next.maxX>border.getMaxX()-EDGE_MARGIN&&motion.x>0
                ||next.minZ<border.getMinZ()+EDGE_MARGIN&&motion.z<0||next.maxZ>border.getMaxZ()-EDGE_MARGIN&&motion.z>0){
                return new Impact("border",tick,motion.horizontalDistance(),feet(next));
            }
            var clearance=direction==null?box:box.inflate(.18,0,.18);
            var moved=Entity.collideBoundingBox(pilot,motion,clearance,pilot.level(),List.of());
            box=box.move(moved);
            if(Math.abs(moved.x-motion.x)>EPSILON||Math.abs(moved.z-motion.z)>EPSILON)
                return new Impact("block",tick,motion.horizontalDistance(),feet(box));
            if(Math.abs(moved.y-motion.y)>EPSILON)
                return new Impact(motion.y<0?"ground":"block",tick,Math.abs(motion.y),feet(box));
            if(enemy!=null){
                var position=feet(box);
                var opponent=enemy[tick];
                double horizontal=Math.hypot(position.x-opponent.getX(),position.z-opponent.getZ());
                double height=position.y-opponent.getY();
                double margin=enemyGliding?7+.18*tick:6+.1*tick;
                if(horizontal<margin&&(height<11||enemyGliding))
                    return new Impact("opponent",tick,motion.horizontalDistance(),position);
            }
            if(direction==null)motion=motion.add(0,-.08,0).multiply(.91,.98,.91);
        }
        return new Impact("clear",limit+1,0,feet(box));
    }

    private static Vec3 feet(AABB box){
        return new Vec3((box.minX+box.maxX)/2,box.minY,(box.minZ+box.maxZ)/2);
    }

    Course steer(Vector desired,Impact danger){
        if(!danger.dangerous())return new Course(desired,danger,null);
        var heading=desired.clone().setY(0);
        if(heading.lengthSquared()<.001)heading=new Vector(velocity.x,0,velocity.z);
        if(heading.lengthSquared()<.001)heading=new Vector(1,0,0);
        heading.normalize();
        boolean landing="ground".equals(danger.kind());
        var reason=landing?"flight-flare":"flight-avoid-"+danger.kind();
        Vector best=desired;
        Impact bestImpact=danger;
        double bestScore=score(danger,0,0);
        for(int turn:TURNS){
            for(double pitch:landing?LAND_PITCH:AVOID_PITCH){
                var trial=heading.clone().rotateAroundY(Math.toRadians(turn)).setY(pitch);
                var impact=glide(trial,false);
                if(!impact.dangerous())return new Course(trial,impact,reason);
                double score=score(impact,turn,pitch);
                if(score>bestScore){bestScore=score;best=trial;bestImpact=impact;}
            }
        }
        return new Course(best,bestImpact,reason);
    }

    private static double score(Impact impact,int turn,double pitch){
        double cost=Math.abs(turn)*.045+pitch;
        return impact.dangerous()?impact.tick()*8-impact.speed()*2-cost:200-cost;
    }
}
