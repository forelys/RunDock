import test from 'node:test'
import assert from 'node:assert/strict'
import {verifiedRepair} from './repair.mjs'

const steps = [
  {name:'read_file',version:0},
  {name:'run_tests',version:0,run:'a'},
  {name:'get_result',version:0,run:'a',state:'FINISHED',exitCode:0,passed:false},
  {name:'apply_patch',version:1,expression:'incoming > saved'},
  {name:'run_tests',version:1,run:'b'},
  {name:'get_result',version:1,run:'b',state:'FINISHED',exitCode:0,passed:true}
]
const frozen = {version:1,expression:'incoming > saved'}

test('repair requires ordered matching evidence, normal stop and independent acceptance',()=>{
  const check = (trace, source=frozen, accepted=true, stop='stop') =>
    verifiedRepair(trace,source,accepted,stop)
  assert.equal(check(steps),true)
  assert.equal(check(steps.slice(1)),false)
  assert.equal(check(steps,{...frozen,version:2}),false)
  assert.equal(check(steps,{...frozen,expression:'False'}),false)
  assert.equal(check(steps,frozen,false),false)
  assert.equal(check(steps,frozen,true,'aborted'),false)
  for (const change of [{run:'a'},{state:'UNKNOWN'},{exitCode:7},{passed:null}]) {
    assert.equal(check([...steps.slice(0,-1),{...steps.at(-1),...change}]),false)
  }
})
