package local.wavedog.punengbho;

import java.util.Random;
import net.kyori.adventure.util.TriState;
import org.bukkit.*;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;

/** An open column over a bedrock platform in its own world. */
final class SisterArena {
    static final String WORLD="wavedog_mace";
    private static final int MIN=1152,MAX=1248;
    private static final double CENTER=(MIN+MAX)/2.0;
    private SisterArena(){}

    private static final class Platform extends ChunkGenerator {
        @Override public void generateNoise(WorldInfo world,Random random,int chunkX,int chunkZ,ChunkData blocks){
            int x=chunkX*16,z=chunkZ*16,y=world.getMinHeight();
            if(x>=MIN&&x<MAX&&z>=MIN&&z<MAX)blocks.setRegion(0,y,0,16,y+1,16,Material.BEDROCK);
        }

        @Override public Location getFixedSpawnLocation(World world,Random random){
            return new Location(world,CENTER+.5,world.getMinHeight()+1,CENTER+.5);
        }
    }

    private static World prepareWorld(){
        World world=Bukkit.getWorld(WORLD);
        if(world==null)world=new WorldCreator(WORLD)
            .generator(new Platform()).generateStructures(false).keepSpawnLoaded(TriState.FALSE).createWorld();
        if(world==null)throw new IllegalStateException("风锤竞技场世界无法加载。");
        var border=world.getWorldBorder();
        if(border.getSize()!=MAX-MIN||border.getCenter().getX()!=CENTER||border.getCenter().getZ()!=CENTER){
            border.setCenter(CENTER,CENTER);
            border.setSize(MAX-MIN);
        }
        if(border.getWarningDistance()!=0)border.setWarningDistance(0);
        world.setSpawnFlags(false,false);
        if(!Boolean.TRUE.equals(world.getGameRuleValue(GameRules.PVP)))world.setGameRule(GameRules.PVP,true);
        if(Boolean.TRUE.equals(world.getGameRuleValue(GameRules.ADVANCE_WEATHER)))
            world.setGameRule(GameRules.ADVANCE_WEATHER,false);
        if(world.hasStorm())world.setStorm(false);
        if(world.isThundering())world.setThundering(false);
        return world;
    }

    static String install(){
        World world=prepareWorld();
        world.save();
        return "§b风锤竞技场 "+WORLD+" 已就绪，96×96 格，地板 Y="+world.getMinHeight()+"，上方开放。";
    }

    static Location opponentStart(Location bot){
        return new Location(bot.getWorld(),2*CENTER-bot.getX(),bot.getY(),2*CENTER-bot.getZ(),bot.getYaw()+180,0);
    }

    static Location startLocation(){
        World world=prepareWorld();
        int first=Math.floorMod(Bukkit.getCurrentTick()/20,4);
        for(int turn=0;turn<4;turn++){
            int side=(first+turn)%4;
            double x=CENTER+(side==0?-12:side==1?12:0);
            double z=CENTER+(side==2?-12:side==3?12:0);
            Location bot=new Location(world,x,world.getMinHeight()+1,z),human=opponentStart(bot);
            if(!safe(bot)||!safe(human))continue;
            bot.setYaw((float)Math.toDegrees(Math.atan2(-(human.getX()-x),human.getZ()-z)));
            return bot;
        }
        return null;
    }

    private static boolean safe(Location at){
        if(at.clone().add(0,-1,0).getBlock().getType()!=Material.BEDROCK)return false;
        for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++)for(int dy=0;dy<=3;dy++)
            if(!at.clone().add(dx,dy,dz).getBlock().getType().isAir())return false;
        return true;
    }

    static boolean isWorld(Location at){return at.getWorld()!=null&&at.getWorld().getName().equals(WORLD);}

    static boolean contains(Location at){
        return isWorld(at)&&at.getX()>=MIN&&at.getX()<MAX&&at.getZ()>=MIN&&at.getZ()<MAX;
    }

    static Location clamp(Location to){
        double edge=.31;
        return new Location(to.getWorld(),Math.clamp(to.getX(),MIN+edge,MAX-edge),to.getY(),
            Math.clamp(to.getZ(),MIN+edge,MAX-edge),to.getYaw(),to.getPitch());
    }
}
