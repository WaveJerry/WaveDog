'use strict'
// Sister's live server observations and conditional actions are handled by SisterActions.
function createSisterBrain(){
  return {
    createState(opponent,name){return {opponent,name}},
    reset(){},
    decide(){
      return {command:{kind:'native-sister-mace'},policy:'native-pearl-glide-mace-v2'}
    },
    receipt(){},applied(){},rangedApplied(){}
  }
}
module.exports={createSisterBrain}
