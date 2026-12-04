'use strict'

const {route}=require('./protocol-legacy86-threat')
const {segmentHitsBox}=require('./wavedog-arrow-predictor')

const STILL={x:0,z:0}
const STILL3={...STILL,y:0}

function motion(command,frame){
  const {self,seen}=frame
  const length=Math.hypot(seen.x-self.x,seen.z-self.z)
  const facing=command.keepLook||length<.01
    ? {x:Math.sin(self.yaw),z:-Math.cos(self.yaw)}
    : {x:(seen.x-self.x)/length,z:(seen.z-self.z)/length}
  const forward=command.forward??0,side=command.side??0
  const heading=command.worldHeading??{
    x:facing.x*forward+facing.z*side,z:facing.z*forward-facing.x*side,
  }
  const magnitude=Math.hypot(heading.x,heading.z)
  const size=Math.max(1,magnitude)
  const projectedForward=command.worldHeading
    ? !command.keepTargetLook&&magnitude>.5 ? magnitude : heading.x*facing.x+heading.z*facing.z
    : forward
  const sprint=Boolean(command.sprint&&projectedForward>.5&&self.food>6&&!command.shield&&!command.ranged)
  const scale=(command.shield||command.ranged==='load-crossbow'?.2:1)*(command.sneak?.3:1)/size
  return {heading:{x:heading.x*scale,z:heading.z*scale},sprint,jump:Boolean(command.jump&&self.ground)}
}

function forecast(self,paths,candidate,probe){
  const {heading,jump,sprint}=candidate
  const horizon=Math.max(...paths.map(path=>path.segments.length))
  const points=route(self,heading,horizon,probe,{jump,sprint})?.points
  if(!points)return null
  const half=(self.half??.3)+.32,top=(self.height??1.8)+.32,bottom=-.32
  const hits=[]
  for(const path of paths){
    for(const {tick,from,to} of path.segments){
      // Player and projectile tick order can differ. Check the arrow segment
      // against both endpoints of the proposed player step and relative motion.
      const start=points[tick-1],end=points[tick]
      const relativeFrom={x:from.x-start.x,y:from.y-start.y,z:from.z-start.z}
      const relativeTo={x:to.x-end.x,y:to.y-end.y,z:to.z-end.z}
      if(segmentHitsBox(from,to,start,half,bottom,top)||segmentHitsBox(from,to,end,half,bottom,top)
        ||segmentHitsBox(relativeFrom,relativeTo,STILL3,half,bottom,top)){
        hits.push({id:path.id,tick,from,to})
        break
      }
    }
  }
  return {hits,first:hits.reduce((first,hit)=>!first||hit.tick<first.tick?hit:first,null)}
}
function defendArrowRoute(frame,probe,command){
  const {self,observation}=frame,paths=observation.trialArrowPaths
  if(!paths?.length)return null
  const base=forecast(self,paths,motion(command,frame),probe)
  const stop={heading:STILL,sprint:false,jump:false}
  if(base&&!base.first)return null
  const braking=forecast(self,paths,stop,probe)
  const threat=base?.first??(!base?braking?.first:null)
  if(!threat)return null

  const dx=threat.to.x-threat.from.x,dz=threat.to.z-threat.from.z
  const speed=Math.hypot(dx,dz)
  const facing=speed>.001?{x:-dx/speed,z:-dz/speed}:null
  const shieldAge=frame.usingKind==='shield'?(self.useTicks??0):0
  const warmup=self.shielding?0:Math.max(0,5-shieldAge)+(observation.offhandShieldReady?0:1)
  // An entity tick may run before shield-use advances on the impact tick.
  if(self.shieldAvailable&&braking?.first&&braking.hits.every(hit=>{
    const vx=hit.to.x-hit.from.x,vz=hit.to.z-hit.from.z,length=Math.hypot(vx,vz)
    return hit.tick>warmup&&facing&&length>.001&&(-vx*facing.x-vz*facing.z)/length>.5
  }))return {intent:'arrow-shield',shield:true,arrowYaw:Math.atan2(dx,dz),threat}
  if(braking&&!braking.first)return {intent:'arrow-brake',worldHeading:STILL,threat}

  const side=facing?{x:-facing.z,z:facing.x}:{x:Math.cos(self.yaw),z:Math.sin(self.yaw)}
  const preferred=self.vx*side.x+self.vz*side.z<0?-1:1
  let best=null
  for(const jump of [false,true]){
    if(jump&&(!self.ground||self.ceilingClear===false||self.jumpAvailable===false||self.vy>.001))continue
    for(const sign of [preferred,-preferred]){
      const heading={x:side.x*sign,z:side.z*sign}
      const candidate={heading,jump,sprint:self.food>6}
      const result=forecast(self,paths,candidate,probe)
      if(!result)continue
      if(!result.first)return {intent:'arrow-dodge',worldHeading:heading,jump,sprint:candidate.sprint,threat}
      if(!best||result.hits.length<best.result.hits.length
        ||result.hits.length===best.result.hits.length&&result.first.tick>best.result.first.tick)
        best={candidate,result}
    }
  }
  // Even when momentum makes a hit likely, never select the forward chase
  // again as a dodge. Prefer the side with fewer predicted intersections.
  if(best&&(!braking||best.result.hits.length<=braking.hits.length)){
    const {heading,jump,sprint}=best.candidate
    return {intent:'arrow-dodge',worldHeading:heading,jump,sprint,threat}
  }
  return {intent:'arrow-brake',worldHeading:STILL,threat}
}

function confirmedFullCrit(actual){
  return actual.attacks?.some(hit=>hit.attempted&&!hit.cancelled&&hit.held===0
    &&hit.nativeCritical&&hit.charge>=.999&&hit.targetDamage>0)
}

function swordTradePressure(frame,closing){
  const {self,seen,observation:o}=frame
  return Boolean(self.shieldAvailable&&o.visible&&!o.targetShieldFacing&&seen.held?.endsWith('_SWORD')
    &&o.otherReach<=3&&closing>=-.06)
}

function canReadyTradeShield(frame){
  const {self,seen,observation:o}=frame
  if(self.shielding)return true
  const warmup=5+(o.offhandShieldReady?0:1)
  const enemyFullChargeIn=(1-o.targetAttackCharge)*20/(seen.attackSpeed??1.6)
  return enemyFullChargeIn>warmup
}

module.exports={defendArrowRoute,confirmedFullCrit,swordTradePressure,canReadyTradeShield}
