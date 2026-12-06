package local.wavedog.nativecontrol;

import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.CombatRules;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.WindChargeItem;
import net.minecraft.world.phys.Vec3;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** Sister's controller uses normal item use and attacks against live Paper entities. */
final class SisterActions {
    private static final int MACE=0,AXE=1,PEARL=2,WIND=3,ROCKET=4,WATER=5,APPLE=6,UTILITY=7,WINGS=8;
    private static final int PROJECTION_MS=400;
    private static final double MIN_SMASH=1.5;
    private static final double SMASH_TRADE_RATIO=2.5,MIN_TRADE_SMASH=6,MIN_HEALTH_AFTER_TRADE=6;
    private static final Material CHEST=Material.NETHERITE_CHESTPLATE;
    private static final Map<NativePlayer,Bout> BOUTS=new WeakHashMap<>();
    private SisterActions(){}

    private static final class Bout {
        int lastTick=Integer.MIN_VALUE,pearledAt,windAt,rocketAt=-1000,shieldAt=-1000;
        int uploadRetry,uploadUntil,launchedAt=-1000,lastHit=-1000,speedAt=-1000,retreatUntil,smashExitUntil;
        int escapeFlightUntil=-1,flightResumeAt=-1000,lastSmash=-1000;
        boolean committed,evaded,climbingForSmash;
        double thrownY;
        ThrownEnderpearl pearl;
        Block water;
        Vector escapeHeading;
    }

    private record Threat(boolean incoming,double millis,double damage,boolean stronger){}
    private record WindIntercept(Vector direction,int ticks){}
    private record Dive(Vector miss,int ticks,int entersReach){
        boolean intercept(){return entersReach!=Integer.MAX_VALUE;}
    }

    static Map<String,Object> observation(NativeControl.Actor a){
        Player p=a.player();
        return Map.of("windCharges",amount(p,WIND,Material.WIND_CHARGE),
            "pearls",amount(p,PEARL,Material.ENDER_PEARL),"rockets",amount(p,ROCKET,Material.FIREWORK_ROCKET),
            "windCooldown",p.getCooldown(Material.WIND_CHARGE),"lastWindTick",a.lastWindTick,
            "maceReady",p.getInventory().getItemInMainHand().getType()==Material.MACE,
            "fallDistance",p.getFallDistance(),"gliding",p.isGliding(),
            "chest",p.getInventory().getChestplate()==null?"AIR":p.getInventory().getChestplate().getType().name());
    }

    static void end(NativeControl.Actor a){
        var b=BOUTS.remove(a.handle);
        if(b==null)return;
        if(b.pearl!=null&&b.pearl.isAlive())b.pearl.discard();
        restoreChest(a.player());
    }

    private static int amount(Player p,int slot,Material type){
        var item=p.getInventory().getItem(slot);
        return item!=null&&item.getType()==type?item.getAmount():0;
    }

    private static void moveSupply(Player p,int slot,Material type){
        if(amount(p,slot,type)>0)return;
        var inventory=p.getInventory();
        for(int source=9;source<36;source++){
            if(amount(p,source,type)==0)continue;
            var previous=inventory.getItem(slot);
            inventory.setItem(slot,inventory.getItem(source));
            inventory.setItem(source,previous);
            return;
        }
    }

    private static boolean select(NativeControl.Actor a,int slot,Material type){
        Player p=a.player();
        if(amount(p,slot,type)==0)return false;
        if(p.getInventory().getHeldItemSlot()!=slot){
            p.getInventory().setHeldItemSlot(slot);
            a.handle.resetAttackStrengthTicker();
        }
        return true;
    }

    private static boolean use(NativeControl.Actor a,int slot,Material type){
        Player p=a.player();
        if(p.hasCooldown(type)||!select(a,slot,type))return false;
        int before=amount(p,slot,type);
        a.handle.gameMode.useItem(a.handle,a.handle.level(),a.handle.getMainHandItem(),InteractionHand.MAIN_HAND);
        return amount(p,slot,type)<before;
    }

    private static boolean swapChest(Player p,Material desired){
        var inv=p.getInventory();
        var current=inv.getChestplate();
        if(current!=null&&current.getType()==desired)return true;
        if(amount(p,WINGS,desired)==0)return false;
        inv.setChestplate(inv.getItem(WINGS));inv.setItem(WINGS,current);
        return true;
    }

    private static void restoreChest(Player p){
        boolean wasGliding=p.isGliding();
        if(wasGliding)p.setGliding(false);
        swapChest(p,CHEST);
        if(wasGliding&&((CraftPlayer)p).getHandle() instanceof NativePlayer player)player.refreshFlightPose();
    }

    private static void look(Player p,Vector dir){
        if(dir.lengthSquared()<1e-9)return;
        var at=p.getEyeLocation().setDirection(dir);
        p.setRotation(at.getYaw(),at.getPitch());
    }

    private static void move(NativeControl.Actor a,Vector direction,boolean sprint){
        var p=a.player();
        if(direction.lengthSquared()>1)direction.normalize();
        double yaw=Math.toRadians(p.getYaw()),sin=Math.sin(yaw),cos=Math.cos(yaw);
        double forward=-sin*direction.getX()+cos*direction.getZ();
        double side=cos*direction.getX()+sin*direction.getZ();
        p.setSprinting(sprint&&p.isOnGround()&&forward>.5&&p.getFoodLevel()>6&&!p.hasActiveItem());
        a.handle.zza=(float)forward*.8f;
        a.handle.xxa=(float)side*.8f;
    }

    private static Vector horizontal(Location from,Location to){
        return to.toVector().subtract(from.toVector()).setY(0);
    }

    private static Dive predictDive(Player pilot,Player target,Vector velocity,Vector[] path,double floor){
        var pos=pilot.getLocation().toVector();
        var motion=velocity.clone();
        double floorY=pos.getY()-floor,bestReach=Double.POSITIVE_INFINITY;
        var direction=path[0].clone().subtract(pos).setY(0);
        int closest=1,entersReach=Integer.MAX_VALUE;
        double targetWidth=target.getBoundingBox().getWidthX()/2;
        double targetHeight=target.getBoundingBox().getHeight();
        for(int tick=1;tick<path.length;tick++){
            pos.add(motion);
            if(pos.getY()<floorY)break;
            var offset=path[tick].clone().subtract(pos);
            double vertical=(pilot.isGliding()?1.62:pilot.getEyeHeight(false))-offset.getY();
            double eyeReach=Math.sqrt(Math.pow(Math.max(0,Math.abs(offset.getX())-targetWidth),2)
                +Math.pow(Math.max(0,Math.max(-vertical,vertical-targetHeight)),2)
                +Math.pow(Math.max(0,Math.abs(offset.getZ())-targetWidth),2));
            if(motion.getY()<=0){
                if(eyeReach<=2.85&&entersReach==Integer.MAX_VALUE)entersReach=tick;
                if(eyeReach<bestReach){
                    bestReach=eyeReach;
                    direction=offset.setY(0);
                    closest=tick;
                }
            }
            motion.setX(motion.getX()*.91).setZ(motion.getZ()*.91).setY((motion.getY()-.08)*.98);
        }
        return new Dive(direction,closest,entersReach);
    }

    static double floorDistance(Player p){
        var ray=p.getWorld().rayTraceBlocks(p.getLocation().add(0,.02,0),new Vector(0,-1,0),32,
            FluidCollisionMode.NEVER,true);
        return ray==null?32:Math.max(0,p.getY()-ray.getHitPosition().getY());
    }

    private static boolean openColumn(Player p){
        return p.getWorld().rayTraceBlocks(p.getEyeLocation(),new Vector(0,1,0),15,
            FluidCollisionMode.NEVER,true)==null;
    }

    private static boolean clearPath(Location from,Vector direction,double distance){
        return from.getWorld().rayTraceBlocks(from,direction,distance,FluidCollisionMode.NEVER,true)==null;
    }

    private static Location sideSmash(Player p,Player target){
        var base=target.getLocation();
        var up=new Vector(0,1,0);
        var toward=horizontal(base,p.getLocation());
        if(toward.lengthSquared()<.01)toward=new Vector(1,0,0);
        toward.normalize();
        Location best=null;
        double shortest=Double.POSITIVE_INFINITY;
        for(int angle=0;angle<8;angle++){
            var side=toward.clone().rotateAroundY(angle*Math.PI/4);
            for(double distance:new double[]{1.35,2.05,2.65}){
                var feet=base.clone().add(side.clone().multiply(distance)).add(0,.9,0);
                double travel=feet.distanceSquared(p.getLocation());
                if(travel>=shortest||!p.getWorld().getWorldBorder().isInside(feet))continue;
                var eye=feet.clone().add(0,1.62,0);
                if(NativeControl.sonMeleeLook(eye,target.getBoundingBox(),3)==null)continue;
                // Leave room for a standing hitbox and a genuine free fall beside the roof.
                if(!clearPath(feet.clone().add(-.31,0,-.31),up,7)
                    ||!clearPath(feet.clone().add(-.31,0,.31),up,7)
                    ||!clearPath(feet.clone().add(.31,0,-.31),up,7)
                    ||!clearPath(feet.clone().add(.31,0,.31),up,7))continue;
                best=feet;
                shortest=travel;
            }
        }
        return best;
    }

    private static boolean primaryWeapon(NativeControl.Actor a,Material weapon){
        Player p=a.player();
        boolean changing=amount(p,MACE,weapon)==0;
        moveSupply(p,MACE,weapon);
        if(changing&&amount(p,MACE,weapon)>0&&p.getInventory().getHeldItemSlot()==MACE)
            a.handle.resetAttackStrengthTicker();
        return select(a,MACE,weapon);
    }

    private static String coveredSword(NativeControl owner,NativeControl.Actor a,Player target,Bout b,
                                       int tick,Location aim,Vector toward,boolean shielded,Map<String,Object> out){
        Player p=a.player();
        if(aim!=null)p.setRotation(aim.getYaw(),aim.getPitch());
        if(shielded&&aim!=null&&select(a,AXE,Material.NETHERITE_AXE)){
            if(p.getCooledAttackStrength(.5f)>=.08f&&tick-b.shieldAt>4){
                out.put("axe",strike(owner,a,target,tick,"sister-axe-stun"));b.shieldAt=tick;
                if(target.hasCooldown(Material.SHIELD))primaryWeapon(a,Material.DIAMOND_SWORD);
            }
            move(a,toward,false);
            return "covered-axe";
        }
        if(!primaryWeapon(a,Material.DIAMOND_SWORD))return null;
        double reach=NativeControl.reach(p,target);
        if(aim!=null&&p.getCooledAttackStrength(.5f)>=.9f){
            if(p.getFoodLevel()>6)p.setSprinting(true);
            var hit=strike(owner,a,target,tick,"sister-covered-sword");
            out.put("attack",hit);out.put("attacked",Boolean.TRUE.equals(hit.get("attempted")));
            if(Boolean.TRUE.equals(hit.get("attempted"))){
                b.lastHit=tick;b.retreatUntil=tick+3;
                var away=evade(p,target,owner.velocity(target));
                look(p,away);move(a,away,true);
                return "covered-sword-hit";
            }
        }
        Vector advance=toward;
        if(aim==null&&toward.lengthSquared()>.01){
            var origin=p.getLocation().add(0,.65,0);
            var direct=toward.clone().normalize();
            advance=new Vector();
            for(double angle:new double[]{0,.8,-.8,1.45,-1.45}){
                var direction=direct.clone().rotateAroundY(angle);
                if(clearPath(origin,direction,1.35)){advance=direction;break;}
            }
            look(p,advance);
        }
        if(aim!=null&&toward.lengthSquared()>.01){
            var lane=toward.clone().normalize();
            double closing=owner.velocity(p).subtract(owner.velocity(target)).dot(lane);
            advance=lane.multiply(reach-Math.max(0,closing)<2.65?-.65:.45);
        }
        move(a,advance,reach>3.4);
        return "ground-sword-approach";
    }

    private static double damage(Player attacker,Player target,double fall,boolean potential){
        var source=((CraftPlayer)attacker).getHandle();
        var victim=((CraftPlayer)target).getHandle();
        ItemStack weapon=attacker.getInventory().getItemInMainHand();
        boolean held=weapon.getType()==Material.MACE;
        if(!held&&potential){
            var inventory=attacker.getInventory();
            int slot=inventory.first(Material.MACE);
            if(slot>=0)weapon=inventory.getItem(slot);
        }
        if(weapon==null||weapon.getType()!=Material.MACE)return 0;
        var hit=source.damageSources().mace(source);
        double charge=potential?1:attacker.getCooledAttackStrength(.5f);
        double base=6*(.2+.8*charge*charge);
        double bonus=fall<=MIN_SMASH?0:4*Math.min(fall,3)+2*Math.clamp(fall-3,0,5)+Math.max(0,fall-8)
            +.5*weapon.getEnchantmentLevel(Enchantment.DENSITY)*fall;
        float raw=(float)(base+bonus);
        if(!potential&&target.getNoDamageTicks()>target.getMaximumNoDamageTicks()/2)
            raw=Math.max(0,raw-victim.lastHurt);
        int breach=weapon.getEnchantmentLevel(Enchantment.BREACH);
        return damageAfterDefense(victim,hit,raw,held?0:breach);
    }

    private static double damageAfterDefense(net.minecraft.server.level.ServerPlayer victim,DamageSource hit,float raw,int unheldBreach){
        float reduced=CombatRules.getDamageAfterAbsorb(victim,raw,hit,victim.getArmorValue(),
            (float)victim.getAttributeValue(Attributes.ARMOR_TOUGHNESS));
        if(unheldBreach>0)reduced=raw-(raw-reduced)*Math.max(0,1-.15f*unheldBreach);
        var resistance=victim.getEffect(MobEffects.RESISTANCE);
        if(resistance!=null)reduced*=Math.max(0,1-.2f*(resistance.getAmplifier()+1));
        return CombatRules.getDamageAfterMagicAbsorb(reduced,EnchantmentHelper.getDamageProtection(victim.level(),victim,hit));
    }

    private static double counterDamage(Player attacker,Player target){
        boolean falling=!attacker.isOnGround()&&!attacker.isGliding()&&attacker.getFallDistance()>0;
        double fall=falling?attacker.getFallDistance():0;
        if(attacker.getInventory().getItemInMainHand().getType()==Material.MACE&&fall>MIN_SMASH)
            return damage(attacker,target,fall,true);
        var source=((CraftPlayer)attacker).getHandle();
        var victim=((CraftPlayer)target).getHandle();
        var hit=source.damageSources().playerAttack(source);
        float base=(float)source.getAttributeValue(Attributes.ATTACK_DAMAGE);
        float enchanted=EnchantmentHelper.modifyDamage(source.level(),source.getMainHandItem(),victim,hit,base);
        return damageAfterDefense(victim,hit,enchanted+(falling?.5f*base:0),0);
    }

    /** 1 ms projected samples between real server snapshots. Acts only on accepted entities. */
    private static Threat threat(Player p,Player enemy,Vector motion,Vector enemyMotion,Vector offset,double ownDamage){
        double height=enemy.getY()-p.getY();
        if(enemy.isOnGround()||height<-.55||offset.lengthSquared()>48*48||!enemy.getInventory().contains(Material.MACE))
            return new Threat(false,-1,0,false);
        double enemyApex=Math.max(0,enemyMotion.getY());
        double fall=enemy.getFallDistance()+Math.max(0,height-1.5)+enemyApex*enemyApex/.16;
        double damage=damage(enemy,p,fall,true);
        boolean stronger=damage>ownDamage+1;
        var relative=enemyMotion.clone().subtract(motion);
        double relativeY=enemyMotion.getY()-(p.isOnGround()?0:motion.getY());
        double relativeGravity=p.isOnGround()?.02:p.isGliding()?.025:0;
        double pressureRadiusSquared=enemy.isGliding()?13*13:8*8;
        double firstContact=-1;
        for(int ms=0;ms<=PROJECTION_MS;ms++){
            double t=ms/50.0;
            double dx=offset.getX()+relative.getX()*t,dz=offset.getZ()+relative.getZ()*t;
            double y=height+relativeY*t-relativeGravity*t*t;
            if(y<-.5)break;
            double distance=dx*dx+dz*dz;
            if(y<5&&distance<13){
                return new Threat(true,ms,damage,stronger);
            }
            if(stronger&&firstContact<0&&y<13&&distance<pressureRadiusSquared)
                firstContact=ms;
        }
        return new Threat(false,firstContact,damage,stronger);
    }

    private static Vector evade(Player player,Player target,Vector targetMotion){
        var predicted=target.getLocation().add(targetMotion.clone().setY(0).multiply(4));
        var away=horizontal(predicted,player.getLocation());
        if(away.lengthSquared()<.04)away=new Vector(1,0,0);
        away.normalize();
        var left=new Vector(away.getZ(),0,-away.getX());
        var at=player.getLocation();
        var border=player.getWorld().getWorldBorder();
        for(var direction:new Vector[]{away,away.clone().add(left).normalize(),away.clone().subtract(left).normalize(),left,left.clone().multiply(-1)}){
            if(border.isInside(at.clone().add(direction.clone().multiply(2.5)))
                &&player.getWorld().rayTraceBlocks(at.clone().add(0,.7,0),direction,3,
                    FluidCollisionMode.NEVER,true)==null)return direction;
        }
        return new Vector();
    }

    private static Vector dodgeDive(Player p,Player enemy,Vector enemyMotion,Threat threat){
        var at=p.getLocation();
        double ticks=Math.clamp(threat.millis()/50,2,10);
        var impact=enemy.getLocation().add(enemyMotion.clone().setY(0).multiply(ticks));
        var course=enemyMotion.clone().setY(0);
        if(course.lengthSquared()<.04)return evade(p,enemy,enemyMotion);
        var side=new Vector(-course.getZ(),0,course.getX()).normalize();
        var radial=evade(p,enemy,enemyMotion);
        Vector best=radial;
        double score=-1;
        for(var heading:new Vector[]{side,side.clone().multiply(-1),radial}){
            if(heading.lengthSquared()<.01
                ||!p.getWorld().getWorldBorder().isInside(at.clone().add(heading.clone().multiply(3)))
                ||p.getWorld().rayTraceBlocks(at.clone().add(0,.7,0),heading,3,FluidCollisionMode.NEVER,true)!=null)continue;
            var projected=at.clone().add(heading.clone().multiply(3));
            var miss=horizontal(impact,projected);
            double lateral=Math.abs(miss.dot(side)),value=lateral*lateral+miss.lengthSquared()*.15;
            if(value>score){score=value;best=heading;}
        }
        return best;
    }

    private static boolean windLift(NativeControl.Actor a,Vector heading,int tick){
        Player p=a.player();
        if(!p.isOnGround()
            ||p.getWorld().rayTraceBlocks(p.getEyeLocation(),new Vector(0,1,0),5,FluidCollisionMode.NEVER,true)!=null)return false;
        moveSupply(p,WIND,Material.WIND_CHARGE);
        if(amount(p,WIND,Material.WIND_CHARGE)==0||p.hasCooldown(Material.WIND_CHARGE))return false;
        if(p.hasActiveItem())a.handle.stopUsingItem();
        var point=p.getLocation().add(heading.clone().multiply(-.45));
        look(p,point.subtract(p.getEyeLocation()).toVector());
        if(!use(a,WIND,Material.WIND_CHARGE))return false;
        a.lastWindTick=tick;
        a.handle.jumpFromGround();
        look(p,heading);move(a,heading.clone(),true);
        return true;
    }

    private static boolean takeOff(NativeControl.Actor a,Bout b,Vector away,int tick){
        if(away.lengthSquared()<.01||tick<=b.escapeFlightUntil||!windLift(a,away,tick))return false;
        b.escapeFlightUntil=tick+14;b.escapeHeading=away.clone();b.committed=false;
        if(b.pearl!=null){b.pearl.discard();b.pearl=null;}
        return true;
    }

    private static boolean poweredClimb(NativeControl.Actor a,Bout b,SisterFlight flight,Vector direction,int tick,boolean useRocket){
        Player p=a.player();
        if(tick<b.flightResumeAt)return false;
        var course=flight.steer(direction,flight.glide(direction,false));
        if(course.impact().dangerous()&&course.impact().tick()<=2)return false;
        look(p,course.heading());
        if(!p.isGliding()){
            if(!swapChest(p,Material.ELYTRA))return false;
            if(!a.handle.tryToStartFallFlying()){restoreChest(p);return false;}
        }
        if(useRocket&&course.reason()==null&&!flight.glide(course.heading(),true).dangerous())boost(a,b,tick);
        return true;
    }

    private static String pursueHeight(NativeControl.Actor a,Bout b,Player target,Vector offset,
                                        Vector enemyMotion,double height,int tick,Map<String,Object> out,SisterFlight flight){
        Player p=a.player();
        // Allow a descending opponent to come into a usable window; climb over opponents who stay high.
        double projectedHeight=height-Math.min(0,enemyMotion.getY())*10;
        if(target.isOnGround()||height>=10||height>=4&&enemyMotion.getY()<-.6)b.climbingForSmash=false;
        else if(projectedHeight<-8&&!target.isOnGround())b.climbingForSmash=true;
        if(!b.climbingForSmash)return null;
        moveSupply(p,ROCKET,Material.FIREWORK_ROCKET);
        if(amount(p,ROCKET,Material.FIREWORK_ROCKET)==0){b.climbingForSmash=false;return null;}

        var border=p.getWorld().getWorldBorder();
        var at=p.getLocation();
        double distance=offset.length();
        var heading=offset.clone().add(enemyMotion.clone().setY(0).multiply(5));
        if(distance<5.5)heading.multiply(-1);
        if(heading.lengthSquared()<.01)heading=horizontal(at,border.getCenter());
        if(heading.lengthSquared()<.01)heading=new Vector(1,0,0);
        heading.normalize().multiply(distance>14?1:.45);
        if(!border.isInside(at.clone().add(heading.clone().multiply(12)))){
            heading=horizontal(at,border.getCenter());
            if(heading.lengthSquared()>.01)heading.normalize();
        }
        if(p.isOnGround()){
            if(!windLift(a,heading,tick))return null;
            out.put("windUsed",true);
            return "pursuit-wind-takeoff";
        }
        var climb=heading.setY(distance>14?1.8:2.4).normalize();
        if(!poweredClimb(a,b,flight,climb,tick,true))return null;
        b.committed=false;
        return "pursuit-altitude";
    }

    private static boolean boost(NativeControl.Actor a,Bout b,int tick){
        if(tick-b.rocketAt<32)return false;
        moveSupply(a.player(),ROCKET,Material.FIREWORK_ROCKET);
        if(!use(a,ROCKET,Material.FIREWORK_ROCKET))return false;
        b.rocketAt=tick;return true;
    }

    private static boolean climb(NativeControl.Actor a,Bout b,Threat threat,Vector away,Vector motion,
                                 double floor,int tick,SisterFlight flight){
        Player p=a.player();
        if(!threat.stronger()||threat.incoming()&&threat.millis()<175||floor<3||away.lengthSquared()<.1
            ||p.getWorld().rayTraceBlocks(p.getEyeLocation(),new Vector(0,1,0),6,FluidCollisionMode.NEVER,true)!=null)
            return false;
        moveSupply(p,ROCKET,Material.FIREWORK_ROCKET);
        if(amount(p,ROCKET,Material.FIREWORK_ROCKET)==0&&motion.getY()<.25)return false;
        var climb=away.clone().setY(.72).normalize();
        return poweredClimb(a,b,flight,climb,tick,motion.getY()<.3);
    }

    private static boolean throwPearl(NativeControl.Actor a,Bout b,int tick){
        Player p=a.player();
        moveSupply(p,PEARL,Material.ENDER_PEARL);moveSupply(p,WIND,Material.WIND_CHARGE);
        if(b.pearl!=null||tick<b.uploadRetry||p.hasCooldown(Material.ENDER_PEARL)||p.hasCooldown(Material.WIND_CHARGE)
            ||amount(p,PEARL,Material.ENDER_PEARL)==0||amount(p,WIND,Material.WIND_CHARGE)==0
            ||p.getHealth()+p.getAbsorptionAmount()<=BlastDamage.pearlDamage(p)+2||!openColumn(p))return false;
        var previous=java.util.Set.copyOf(a.handle.getEnderPearls());
        p.setRotation(p.getYaw(),-90);
        if(!use(a,PEARL,Material.ENDER_PEARL))return false;
        b.pearl=a.handle.getEnderPearls().stream().filter(pearl->!previous.contains(pearl)).findFirst().orElse(null);
        b.thrownY=p.getY();b.pearledAt=tick;b.windAt=-1;b.uploadUntil=tick+8;b.uploadRetry=tick+31;
        b.committed=false;b.evaded=false;
        return true;
    }

    private static WindIntercept windAim(NativeControl.Actor a,ThrownEnderpearl pearl){
        var origin=a.handle.getEyePosition();
        var motion=a.handle.getKnownMovement();
        if(a.player().isOnGround())motion=motion.multiply(1,0,1);
        Vec3 position=pearl.position().add(0,pearl.getBbHeight()/2,0);
        Vec3 velocity=pearl.getDeltaMovement();
        double best=.4,speed=WindChargeItem.PROJECTILE_SHOOT_POWER;
        WindIntercept result=null;
        for(int tick=1;tick<=15;tick++){
            velocity=velocity.add(0,-.03,0).scale(.99);
            Vec3 next=position.add(velocity);
            for(int sample=1;sample<=5;sample++){
                double fraction=sample/5.0,time=tick-1+fraction;
                Vec3 aim=position.lerp(next,fraction).subtract(origin).subtract(motion.scale(time));
                if(time<2||aim.y<3)continue;
                double error=Math.abs(aim.length()-speed*time);
                if(error<best){
                    var direction=new Vector(aim.x,aim.y,aim.z);
                    var toContact=aim.add(motion.scale(time));
                    if(!clearPath(a.player().getEyeLocation(),new Vector(toContact.x,toContact.y,toContact.z),toContact.length()))
                        continue;
                    best=error;result=new WindIntercept(direction,tick);
                }
            }
            position=next;
        }
        return result;
    }

    private static String upload(NativeControl.Actor a,Bout b,int tick,Map<String,Object> receipt){
        Player p=a.player();
        if(!b.pearl.isAlive()){
            boolean reachedHeight=p.getY()>b.thrownY+3&&a.handle.position().distanceToSqr(b.pearl.position())<=9;
            b.pearl=null;
            if(reachedHeight){
                b.launchedAt=tick;b.committed=false;
                receipt.put("uploadGain",p.getY()-b.thrownY);
                return "upload-airborne";
            }
            return "upload-ended-low";
        }
        if(tick>=b.uploadUntil)return "upload-released";
        if(b.windAt<0&&tick-b.pearledAt>=2){
            var intercept=windAim(a,b.pearl);
            if(intercept!=null){
                look(p,intercept.direction());
                if(use(a,WIND,Material.WIND_CHARGE)){
                    b.windAt=tick;a.lastWindTick=tick;b.uploadUntil=tick+intercept.ticks()+4;
                    receipt.put("windUsed",true);
                    return "upload-wind";
                }
            }
        }
        return b.windAt<0?"upload-track-pearl":"upload-await-contact";
    }

    private static boolean landInWater(NativeControl.Actor a,Bout b,Vector velocity){
        Player p=a.player();
        if(velocity.getY()>-.3||p.getFallDistance()<3||amount(p,WATER,Material.WATER_BUCKET)==0)return false;
        var landing=new SisterFlight(a.handle,velocity,0,-1000).falling(3);
        if(!"ground".equals(landing.kind())||landing.tick()>3)return false;
        var feet=landing.feet();
        var direction=new Vector(feet.x,feet.y-.08,feet.z).subtract(p.getEyeLocation().toVector());
        var hit=p.getWorld().rayTraceBlocks(p.getEyeLocation(),direction,4.5,FluidCollisionMode.NEVER,true);
        if(hit==null||hit.getHitBlockFace()!=org.bukkit.block.BlockFace.UP)return false;
        look(p,direction);
        if(!use(a,WATER,Material.WATER_BUCKET))return false;
        b.water=hit.getHitBlock().getRelative(hit.getHitBlockFace());
        return true;
    }

    private static boolean collectWater(NativeControl.Actor a,Bout b){
        Player p=a.player();
        if(b.water==null||!p.isInWater()||b.water.getType()!=Material.WATER)return false;
        var direction=b.water.getLocation().add(.5,.25,.5).toVector().subtract(p.getEyeLocation().toVector());
        look(p,direction);
        if(!use(a,WATER,Material.BUCKET))return false;
        b.water=null;return true;
    }

    private static boolean appleNeeded(Player p){
        double health=p.getHealth(),effective=health+p.getAbsorptionAmount();
        return health<=14&&effective<=16
            &&(effective<=8||!p.hasPotionEffect(org.bukkit.potion.PotionEffectType.REGENERATION));
    }

    private static boolean eatingRecoveryFood(Player p){
        if(!p.hasActiveItem())return false;
        var item=p.getActiveItem().getType();
        return item==Material.GOLDEN_APPLE||item==Material.ENCHANTED_GOLDEN_APPLE||item==Material.COOKED_BEEF;
    }

    private static String appleRecovery(NativeControl.Actor a,Bout b,Player target,Vector offset,Vector motion,
                                        Vector enemyMotion,Threat threat,SisterFlight flight,double floor,
                                        double reach,boolean outmatched,int tick){
        Player p=a.player();
        boolean eating=eatingRecoveryFood(p),gliding=p.isGliding();
        boolean apple=appleNeeded(p)&&(NativeControl.has(p,Material.GOLDEN_APPLE)||NativeControl.has(p,Material.ENCHANTED_GOLDEN_APPLE));
        boolean beef=!apple&&p.getFoodLevel()<=13&&NativeControl.has(p,Material.COOKED_BEEF);
        if(!eating&&((!apple&&!beef)||b.pearl!=null&&tick<b.uploadUntil
            ||p.hasActiveItem()&&a.handle.usingExclusiveItem()))return null;

        boolean threatened=threat.incoming()||outmatched;
        var away=threatened?dodgeDive(p,target,enemyMotion,threat):evade(p,target,enemyMotion);
        double gap=offset.length();
        double closing=gap<.01?0:motion.clone().subtract(enemyMotion).setY(0).dot(offset)/gap;
        double projectedGap=gap-Math.max(0,closing)*8;
        if(gliding){
            var heading=away.lengthSquared()>.01?away.clone().setY(.16):p.getEyeLocation().getDirection();
            var course=flight.steer(heading,flight.glide(heading,false));
            if(eating){
                if(course.reason()!=null)return avoidFlightCollision(a,b,course,floor,tick);
                var straight=p.getEyeLocation().getDirection();
                var straightImpact=flight.glide(straight,false);
                if(!threatened&&straightImpact.tick()>8)return "food-eating-flight";
                look(p,course.heading());
                return "food-eating-flight-steer";
            }
            var flightLine=p.getEyeLocation().getDirection();
            if(!threatened&&motion.clone().setY(0).length()>=.75){
                var path=SisterFlight.targetPath(target,enemyMotion,target.getY()-floorDistance(target),32);
                if(flight.safeFoodFlight(flightLine,path,target.isGliding())&&startRecoveryFood(a,apple)){
                    b.committed=false;
                    return "food-start-flight";
                }
            }
            if(course.reason()!=null)return avoidFlightCollision(a,b,course,floor,tick);
            var recoveryHeading=course.heading().clone().setY(floor<12?.40:.20);
            if(poweredClimb(a,b,flight,recoveryHeading,tick,true))return "food-separate-flight";
            look(p,course.heading());
            return "food-steer-flight";
        }

        if(!eating){
            if(a.handle.usingExclusiveItem())return null;
            if(p.hasActiveItem())a.handle.stopUsingItem();
            if(threatened||projectedGap<9||reach<7||!p.isOnGround()){
                if(p.isOnGround()&&takeOff(a,b,away,tick))return "food-separate-takeoff";
                if(flight!=null&&floor>2&&away.lengthSquared()>.01
                    &&poweredClimb(a,b,flight,away.clone().setY(.46),tick,true))return "food-separate-climb";
                look(p,away);move(a,away,true);
                if(flight!=null&&landInWater(a,b,motion))return "food-escape-water";
                return "food-retreat";
            }
            if(!startRecoveryFood(a,apple))return null;
        }
        if(away.lengthSquared()>.01){look(p,away);move(a,away,false);}
        return eating?"food-eating":"food-start-ground";
    }

    private static boolean startRecoveryFood(NativeControl.Actor a,boolean apple){
        Player p=a.player();
        if(!apple){
            moveSupply(p,UTILITY,Material.COOKED_BEEF);
            if(!select(a,UTILITY,Material.COOKED_BEEF))return false;
            a.handle.gameMode.useItem(a.handle,a.handle.level(),a.handle.getMainHandItem(),InteractionHand.MAIN_HAND);
            return eatingRecoveryFood(p);
        }
        Material preferred=p.getHealth()+p.getAbsorptionAmount()<=6?Material.ENCHANTED_GOLDEN_APPLE:Material.GOLDEN_APPLE;
        Material fallback=preferred==Material.GOLDEN_APPLE?Material.ENCHANTED_GOLDEN_APPLE:Material.GOLDEN_APPLE;
        moveSupply(p,APPLE,preferred);
        if(amount(p,APPLE,preferred)==0)moveSupply(p,APPLE,fallback);
        if(!select(a,APPLE,preferred)&&!select(a,APPLE,fallback))return false;
        a.handle.gameMode.useItem(a.handle,a.handle.level(),a.handle.getMainHandItem(),InteractionHand.MAIN_HAND);
        return eatingRecoveryFood(p);
    }

    private static Map<String,Object> strike(NativeControl owner,NativeControl.Actor a,Player target,int tick,String kind){
        var c=new JsonObject();c.addProperty("kind",kind);
        return owner.strike(a,target,c,tick);
    }

    private static String maceHit(NativeControl owner,NativeControl.Actor a,Player target,Bout b,int tick,
                                  Location aim,Vector motion,Threat threat,Map<String,Object> out){
        Player p=a.player();
        if(p.isGliding()||aim==null)return null;
        if(!p.isOnGround()&&(motion.getY()>=0||p.getFallDistance()<=MIN_SMASH))return null;
        if(!primaryWeapon(a,Material.MACE))return null;
        boolean smash=!p.isOnGround()&&motion.getY()<0&&p.getFallDistance()>MIN_SMASH;
        boolean ground=p.isOnGround()&&p.getCooledAttackStrength(.5f)>=.85f&&tick>=b.retreatUntil;
        if(!smash&&!ground)return null;
        double estimate=damage(p,target,p.getFallDistance(),false);
        double health=target.getHealth()+target.getAbsorptionAmount();
        double theirReach=NativeControl.reach(target,p);
        boolean hasTotem=target.getInventory().getItemInOffHand().getType()==Material.TOTEM_OF_UNDYING;
        boolean finishing=smash&&estimate>=health&&!hasTotem;
        if(smash&&estimate<Math.min(3,health))return null;
        boolean trade=false;
        if(smash&&theirReach<=3&&!finishing){
            double reply=counterDamage(target,p);
            if(threat!=null)reply=Math.max(reply,threat.damage());
            trade=estimate>=Math.max(MIN_TRADE_SMASH,reply*SMASH_TRADE_RATIO)
                &&p.getHealth()+p.getAbsorptionAmount()-reply>=MIN_HEALTH_AFTER_TRADE;
            out.put("counterDamageEstimate",reply);
            out.put("smashTrade",trade);
        }
        if(threat!=null&&theirReach<=3.0&&!finishing&&!trade){
            // A grounded first swing is worthwhile at the edge with sprint knockback.
            if(!ground||NativeControl.reach(p,target)<2.5||p.getCooledAttackStrength(.5f)<.91f)return null;
        }
        if(smash&&!finishing&&!trade&&theirReach<=3&&target.getFallDistance()>MIN_SMASH&&!target.isGliding()
            &&damage(target,p,target.getFallDistance(),false)>=estimate)return null;
        if(smash&&!finishing&&!trade&&theirReach<=3&&!target.hasActiveItem()&&target.getCooledAttackStrength(.5f)>=.85f){
            var eye=target.getEyeLocation();
            if(p.getBoundingBox().rayTrace(eye.toVector(),eye.getDirection(),3)!=null&&target.hasLineOfSight(p)){
                b.evaded=true;b.committed=false;
                var away=evade(p,target,owner.velocity(target));look(p,away);move(a,away,false);
                if(landInWater(a,b,motion))return "smash-counter-water";
                return "smash-counter-evade";
            }
        }
        p.setRotation(aim.getYaw(),aim.getPitch());
        if(ground&&p.getFoodLevel()>6&&p.getCooledAttackStrength(.5f)>.9f)p.setSprinting(true);
        var result=strike(owner,a,target,tick,smash?"sister-smash":"sister-ground-mace");
        out.put("attack",result);out.put("attacked",Boolean.TRUE.equals(result.get("attempted")));
        out.put("opponentReachAtSwing",theirReach);
        boolean popped=hasTotem&&target.getInventory().getItemInOffHand().getType()!=Material.TOTEM_OF_UNDYING;
        if(!popped&&((Number)result.getOrDefault("targetDamage",0)).doubleValue()<=0)return null;
        b.lastHit=tick;b.committed=false;
        if(smash){
            b.lastSmash=tick;
            if(theirReach>3||target.isDead())return "smash-connected";
            b.smashExitUntil=tick+4;
        }else b.retreatUntil=tick+4;
        var away=evade(p,target,owner.velocity(target));look(p,away);move(a,away,true);
        return smash?"smash-connected":"ground-hit-retreat";
    }

    private static String melee(NativeControl owner,NativeControl.Actor a,Player target,Bout b,int tick,
                                Location aim,Vector motion,boolean shielded,Threat threat,Map<String,Object> out){
        if(aim==null)return null;
        Player p=a.player();
        p.setRotation(aim.getYaw(),aim.getPitch());
        if(!shielded||!select(a,AXE,Material.NETHERITE_AXE))return maceHit(owner,a,target,b,tick,aim,motion,threat,out);
        if(p.getCooledAttackStrength(.5f)>=.08f&&tick-b.shieldAt>4){
            out.put("axe",strike(owner,a,target,tick,"sister-axe-stun"));b.shieldAt=tick;
            if(target.hasCooldown(Material.SHIELD)){
                select(a,MACE,Material.MACE);return "shield-axe-to-mace";
            }
        }
        return "shield-axe-ready";
    }

    private static String avoidFlightCollision(NativeControl.Actor a,Bout b,SisterFlight.Course course,double floor,int tick){
        var impact=course.impact();
        double minClearance=Math.max(4,1+Math.max(0,-a.player().getVelocity().getY())*4);
        if(impact.tick()==1&&impact.dangerous()&&!"ground".equals(impact.kind())&&floor>minClearance){
            restoreChest(a.player());
            b.committed=false;
            b.flightResumeAt=tick+3;
            look(a.player(),course.heading());
            move(a,course.heading().clone().setY(0),false);
            return "flight-brake-chest";
        }
        look(a.player(),course.heading());
        return course.reason();
    }

    private static String fight(NativeControl owner,NativeControl.Actor a,Player target,Bout b,int tick,Map<String,Object> out){
        Player p=a.player();
        var motion=owner.velocity(p);
        var enemyMotion=owner.velocity(target);
        double floor=floorDistance(p),reach=NativeControl.reach(p,target),height=p.getY()-target.getY();
        boolean challenger=a.name.equals("WaveDogSister2")&&a.match!=null;
        boolean highPressure=challenger&&a.match.startsWith("practice-mace-2-");
        boolean flank=challenger&&a.match.startsWith("practice-mace-3-");
        if(highPressure||flank)out.put("challenger",highPressure?"high-smash":"flank-intercept");
        var offset=horizontal(p.getLocation(),target.getLocation());
        double horizontal=offset.length();
        double fall=p.isGliding()?0:p.getFallDistance();
        double potential=damage(p,target,fall+Math.max(0,height-1.5),true);
        double now=damage(p,target,fall,false);
        var threat=threat(p,target,motion,enemyMotion,offset,potential);
        boolean outmatched=threat.stronger()&&threat.millis()>=0;
        boolean dangerousDive=(threat.incoming()||outmatched)&&threat.damage()>=Math.min(6,
            p.getHealth()+p.getAbsorptionAmount());
        out.put("smashNowEstimate",now);out.put("smashPotential",potential);
        out.put("incomingSmash",threat.incoming());out.put("incomingMs",threat.millis());
        out.put("incomingDamageEstimate",threat.damage());out.put("enemySmashAdvantage",outmatched);out.put("predictionStepMs",1);

        if(p.isOnGround())restoreChest(p);
        else if(!p.isGliding())swapChest(p,CHEST);
        a.handle.setJumping(false);p.setSneaking(false);
        if(p.isOnGround()||floor<.05){b.committed=false;b.launchedAt=-1000;}
        var melee=reach<=3?NativeControl.sonMeleeLook(p.getEyeLocation(),target.getBoundingBox(),3):null;
        var flight=p.isOnGround()?null:new SisterFlight(a.handle,motion,tick,b.rocketAt);
        if(p.isGliding()){
            var heading=p.getEyeLocation().getDirection();
            var danger=flight.glide(heading,false);
            if(danger.tick()<=5&&danger.dangerous()&&!"ground".equals(danger.kind())){
                return avoidFlightCollision(a,b,flight.steer(heading,danger),floor,tick);
            }
        }else if(flight!=null&&motion.getY()<-.45&&p.getFallDistance()>=3){
            var landing=flight.falling(1);
            if("ground".equals(landing.kind())&&landInWater(a,b,motion))return "imminent-water-clutch";
        }
        String recovery=appleRecovery(a,b,target,offset,motion,enemyMotion,threat,flight,floor,reach,outmatched,tick);
        if(recovery!=null)return recovery;
        boolean shielded=target.isBlocking()&&!target.hasCooldown(Material.SHIELD);
        if(highPressure&&p.isGliding()&&!dangerousDive&&height>2&&height<15&&horizontal>4
            &&horizontal<22&&tick-b.rocketAt>=25&&offset.lengthSquared()>.01
            &&poweredClimb(a,b,flight,offset.clone().normalize().setY(.6).normalize(),tick,true)){
            return "challenger-high-climb";
        }
        if(tick<=b.escapeFlightUntil&&!p.isOnGround()&&(dangerousDive||height<4)){
            var heading=dangerousDive?dodgeDive(p,target,enemyMotion,threat):b.escapeHeading;
            if(heading.lengthSquared()>.01&&poweredClimb(a,b,flight,heading.clone().setY(.75).normalize(),tick,true))
                return "evade-takeoff-climb";
        }
        if(threat.incoming()||outmatched){
            var away=dodgeDive(p,target,enemyMotion,threat);
            b.evaded=true;
            if(dangerousDive&&(!threat.incoming()||threat.millis()>=125)&&takeOff(a,b,away,tick)){
                out.put("windUsed",true);
                return "evade-wind-takeoff";
            }
            if(a.handle.usingExclusiveItem()){
                move(a,away,false);return "finish-item-use-evade";
            }
            if(p.hasActiveItem())a.handle.stopUsingItem();
            if(!shielded){
                String first=maceHit(owner,a,target,b,tick,melee,motion,threat,out);
                if(first!=null)return first;
            }
            if(flight!=null&&climb(a,b,threat,away,motion,floor,tick,flight))return "avoid-climb";
            if(p.isGliding()){
                var flightAway=away.clone().setY(.28);
                var course=flight.steer(flightAway,flight.glide(flightAway,false));
                if(!course.impact().dangerous()||!"ground".equals(course.impact().kind())){
                    if(course.reason()!=null)return avoidFlightCollision(a,b,course,floor,tick);
                    look(p,course.heading());return "avoid-smash-in-flight";
                }
            }
            // Preserve sideways air control before a threatened landing.
            restoreChest(p);look(p,away);move(a,away,true);
            if(landInWater(a,b,motion))return "evade-water";
            if(b.pearl!=null){
                out.put("uploadPhase",upload(a,b,tick,out));
                move(a,away,true);
            }
            return "avoid-incoming-smash";
        }
        if(a.handle.usingExclusiveItem()){
            if(horizontal>9){look(p,offset);move(a,offset,false);}
            return "finish-item-use";
        }
        if(p.hasActiveItem())a.handle.stopUsingItem();
        if(b.pearl!=null){
            if(landInWater(a,b,motion))return "upload-water-clutch";
            String action=upload(a,b,tick,out);
            out.put("uploadPhase",action);
            if("upload-airborne".equals(action))primaryWeapon(a,Material.MACE);
            if("upload-wind".equals(action)){
                var heading=reach<=3.5?evade(p,target,enemyMotion):offset;
                move(a,heading,false);
                return action;
            }
        }
        if(!p.isOnGround()&&motion.getY()>.1&&tick<b.smashExitUntil){
            var away=evade(p,target,enemyMotion);look(p,away);move(a,away,false);
            return "smash-exit";
        }
        if(collectWater(a,b))return "recover-water";
        if(b.water==null||b.water.getType()!=Material.WATER)moveSupply(p,WATER,Material.WATER_BUCKET);
        boolean covered=horizontal<=25&&!clearPath(target.getEyeLocation(),new Vector(0,1,0),9);
        Location side=covered?sideSmash(p,target):null;
        if(covered){
            out.put("smashRoute",side==null?"covered":"side");
            if(p.isOnGround()){
                if(side!=null){
                    boolean canLaunch=(reach>3||tick<b.retreatUntil||melee==null)&&openColumn(p);
                    if(canLaunch&&throwPearl(a,b,tick)){
                        out.put("pearlThrown",true);
                        return "side-smash-upload";
                    }
                    var approachSide=horizontal(p.getLocation(),side);
                    if(!openColumn(p)&&approachSide.lengthSquared()>1&&melee==null
                        &&clearPath(p.getEyeLocation(),approachSide,Math.min(3,approachSide.length()))
                        &&clearPath(p.getLocation().add(0,.5,0),approachSide,Math.min(3,approachSide.length()))){
                        look(p,approachSide);move(a,approachSide,true);
                        return "side-smash-launch-space";
                    }
                }
                if(tick>=b.retreatUntil){
                    String sword=coveredSword(owner,a,target,b,tick,melee,offset,shielded,out);
                    if(sword!=null)return sword;
                }
            }else if(side==null&&melee==null){
                // Set down beside the shelter when it blocks every smash angle.
                var away=horizontal(target.getLocation(),p.getLocation());
                if(away.lengthSquared()<.01)away=evade(p,target,enemyMotion);
                if(landInWater(a,b,motion))return "covered-water-clutch";
                if(p.isGliding()){
                    var heading=away.clone().normalize().setY(-.15);
                    var course=flight.steer(heading,flight.glide(heading,false));
                    if(course.reason()!=null)return avoidFlightCollision(a,b,course,floor,tick);
                    look(p,course.heading());
                }else{
                    look(p,away);move(a,away,floor<2);
                }
                return "covered-land";
            }
        }
        if(!covered&&p.isOnGround()&&amount(p,MACE,Material.DIAMOND_SWORD)>0
            &&(reach>3||tick<b.retreatUntil||melee==null)&&throwPearl(a,b,tick)){
            out.put("pearlThrown",true);
            return "reopen-smash-upload";
        }
        if(p.isOnGround()&&tick<b.retreatUntil){
            var away=evade(p,target,enemyMotion);look(p,away);move(a,away,true);
            return "ground-hit-retreat";
        }
        if(!covered&&p.isOnGround()&&(melee!=null||horizontal<=5&&Math.abs(height)<=1.25)){
            String sword=coveredSword(owner,a,target,b,tick,melee,offset,shielded,out);
            if(sword!=null)return sword;
        }
        if(floor>3||p.isOnGround()||motion.getY()>-.3){
            String pursuit=pursueHeight(a,b,target,offset,enemyMotion,height,tick,out,flight);
            if(pursuit!=null)return pursuit;
        }
        if(p.isOnGround()&&horizontal>19&&!p.hasPotionEffect(org.bukkit.potion.PotionEffectType.SPEED)
            &&tick-b.speedAt>=40){
            moveSupply(p,UTILITY,Material.SPLASH_POTION);
            if(amount(p,UTILITY,Material.SPLASH_POTION)>0){
                look(p,offset);p.setRotation(p.getYaw(),90);
                if(use(a,UTILITY,Material.SPLASH_POTION))b.speedAt=tick;
                look(p,offset);move(a,offset,true);
                return "approach-speed";
            }
        }
        // Project the target separately from the pilot's inertia; melee still uses the live hitbox.
        int lead=(int)Math.clamp(Math.round(horizontal/Math.max(.8,motion.clone().setY(0).length())),1,flank?12:8);
        var path=flight==null?null:SisterFlight.targetPath(target,enemyMotion,target.getY()-floorDistance(target),16);
        var intercept=path==null?target.getLocation().toVector():path[lead].clone();
        if(side!=null&&flight!=null)intercept=side.toVector();
        if(flank&&p.isGliding()&&horizontal>7&&height>4&&offset.lengthSquared()>.01){
            var lateral=offset.clone().normalize().rotateAroundY(Math.PI/2);
            intercept.add(lateral.multiply(Math.clamp(horizontal*.2,0,2.4)));
        }
        var glideLook=intercept.add(new Vector(0,.85,0)).subtract(p.getEyeLocation().toVector());
        // Preserve height during transit, then steepen in the closing corridor.
        double descent=horizontal<=8&&height>3.5?Math.max(2.2,horizontal*.95):horizontal*.38;
        var flightLook=glideLook.clone().setY(Math.max(glideLook.getY(),-descent));
        var axis=flightLook.clone().setY(0);
        if(flight!=null&&axis.lengthSquared()>.001){
            axis.normalize();
            var lateral=motion.clone().setY(0).subtract(axis.clone().multiply(motion.dot(axis)));
            flightLook.subtract(lateral.multiply(Math.min(4,lead)));
        }
        var dive=flight==null?null:predictDive(p,target,motion,path,floor);
        if(p.isGliding()){
            primaryWeapon(a,Material.MACE);
            var approach=path[dive.ticks()].clone().subtract(p.getLocation().toVector()).setY(0);
            double remaining=dive.miss().dot(approach.clone().normalize());
            var falling=flight.falling(4);
            boolean roomToStrike="clear".equals(falling.kind())
                ||"ground".equals(falling.kind())&&dive.entersReach()<falling.tick();
            var standingEye=p.getLocation().add(0,1.62,0);
            var contact=motion.getY()<0&&p.getFallDistance()>MIN_SMASH
                ?NativeControl.sonMeleeLook(standingEye,target.getBoundingBox(),3):null;
            if(contact!=null&&(!falling.dangerous()||falling.tick()>1)){
                restoreChest(p);b.committed=true;
                out.put("flightContact",true);
                String attack=melee(owner,a,target,b,tick,
                    NativeControl.sonMeleeLook(p.getEyeLocation(),target.getBoundingBox(),3),motion,shielded,null,out);
                if(attack!=null)return attack;
                if(landInWater(a,b,motion))return "miss-water-clutch";
                look(p,glideLook);move(a,dive.miss(),false);
                return "contact-dive";
            }
            // A shallow glide resets vanilla fall distance. Release the wings
            // just before contact if a short free fall is needed to arm the mace.
            int switchWindow=p.getFallDistance()<=MIN_SMASH&&motion.getY()>-.5?3:1;
            if(roomToStrike&&dive.entersReach()<=switchWindow){
                restoreChest(p);b.committed=true;select(a,MACE,Material.MACE);
                look(p,glideLook);move(a,dive.miss(),false);return "glide-to-chest-dive";
            }
            if(remaining<-.9&&height>3&&horizontal<8){
                flightLook.setY(Math.min(flightLook.getY(),-Math.max(1.4,horizontal*.6)));
            }
            var impact=flight.glide(flightLook,false);
            boolean roomToFlare="ground".equals(impact.kind())&&dive.intercept()
                &&impact.tick()>=dive.entersReach()+5&&floor>=5;
            var course=roomToFlare?new SisterFlight.Course(flightLook,impact,null):flight.steer(flightLook,impact);
            if(course.reason()!=null){
                if(course.impact().dangerous()&&"ground".equals(course.impact().kind())&&course.impact().tick()<=2
                    &&landInWater(a,b,motion))return "miss-water-clutch";
                return avoidFlightCollision(a,b,course,floor,tick);
            }
            look(p,course.heading());
            double neededSpeed=horizontal/Math.max(3,height-4);
            if(horizontal>9&&height>8&&remaining>5&&motion.clone().setY(0).length()<Math.min(.8,neededSpeed)
                &&tick-b.rocketAt>=32&&motion.dot(flightLook.clone().normalize())>-.2
                &&target.hasLineOfSight(p)
                &&!flight.glide(flightLook,true).dangerous()&&boost(a,b,tick)){
                return "glide-firework";
            }
            return "glide-intercept";
        }

        if(flight!=null&&!b.committed&&height>6&&horizontal>4.5&&motion.getY()<.2&&floor>6
            &&poweredClimb(a,b,flight,flightLook,tick,false)){
            return "glide-start";
        }
        if(flight!=null&&motion.getY()<-.48&&floor<=11&&floor>2.5
            &&(b.committed||p.getFallDistance()>=4)&&!dive.intercept()){
            var landing=flight.falling(8);
            if("ground".equals(landing.kind())&&landing.tick()>=3){
                var forward=motion.clone().setY(0);
                if(forward.lengthSquared()<.04)forward=offset.clone();
                if(forward.lengthSquared()>.001){
                    var flare=forward.normalize().setY(.5);
                    var course=flight.steer(flare,flight.glide(flare,false));
                    if((!course.impact().dangerous()||course.impact().tick()>landing.tick()+1)
                        &&poweredClimb(a,b,flight,course.heading(),tick,false)){
                        b.committed=false;
                        return "dive-flare";
                    }
                }
            }
        }
        if(melee!=null){
            String action=melee(owner,a,target,b,tick,melee,motion,shielded,null,out);
            if(action!=null)return action;
        }
        if(landInWater(a,b,motion))return "miss-water-clutch";
        // Wind Burst supplies the actual upward velocity. Keep it when the
        // target is close, and let the regular glide or pearl path handle separation.
        boolean rebound=flight!=null&&tick-b.lastSmash<=32;
        if(rebound&&motion.getY()>.12&&horizontal<=9&&!flight.falling(3).dangerous()){
            select(a,MACE,Material.MACE);look(p,glideLook);move(a,dive.miss(),false);
            return "smash-rebound-intercept";
        }
        if(b.evaded&&horizontal>4.5&&throwPearl(a,b,tick)){
            out.put("pearlThrown",true);return "evade-upload";
        }
        if(p.isOnGround()&&horizontal>3.3&&horizontal<=(highPressure?28:19)&&tick-b.lastHit>=4
            ||!p.isOnGround()&&height>0&&floor>5&&motion.getY()<.10
                &&b.launchedAt+7<tick&&horizontal>3.5&&(potential<3||rebound&&horizontal>=10&&!dive.intercept())){
            if(throwPearl(a,b,tick)){out.put("pearlThrown",true);return "upload-pearl";}
        }
        if(melee==null)look(p,glideLook);
        if(b.committed&&dive!=null)move(a,dive.miss(),false);
        else if(p.isOnGround()&&reach<3.4&&horizontal>0){
            var toward=offset.clone().normalize();
            double closing=motion.clone().subtract(enemyMotion).dot(toward);
            if(reach-Math.max(0,closing)<2.6){
                var away=evade(p,target,enemyMotion);look(p,away);move(a,away,true);
                return "ground-space";
            }
            move(a,toward.multiply(.55),false);
        }else move(a,offset,horizontal>3.8);
        if(!p.isOnGround())select(a,MACE,Material.MACE);
        return p.isOnGround()?"approach":"dive-intercept";
    }

    static Map<String,Object> execute(NativeControl owner,NativeControl.Actor a,Player target,JsonObject command,int tick){
        var b=BOUTS.computeIfAbsent(a.handle,ignored->new Bout());
        if(b.lastTick==tick)return Map.of("action","already-issued","attacked",false);
        b.lastTick=tick;
        Player p=a.player();
        var actual=new LinkedHashMap<String,Object>();
        actual.put("windUsed",false);actual.put("attacked",false);
        CrystalActions.equipTotem(p);
        move(a,new Vector(),false);
        actual.put("action",fight(owner,a,target,b,tick,actual));
        actual.put("held",p.getInventory().getHeldItemSlot());actual.put("gliding",p.isGliding());
        actual.put("fallDistance",p.getFallDistance());actual.put("windCooldown",p.getCooldown(Material.WIND_CHARGE));
        actual.put("physicsTick",a.handle.lastPhysicsTick);
        actual.put("offhandTotem",p.getInventory().getItemInOffHand().getType()==Material.TOTEM_OF_UNDYING);
        return actual;
    }
}
