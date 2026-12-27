import test from 'node:test'
import assert from 'node:assert/strict'
import {plan,score,aggregate,compare,coverage} from './pairs.mjs'
import {mkdtempSync,mkdirSync,writeFileSync,rmSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {createTools} from './tools.mjs'

test('a partial batch retains failed starts without counting other planned slots',t=>{
  const dir=mkdtempSync(join(tmpdir(),'rundock-pairs-'))
  t.after(()=>rmSync(dir,{recursive:true,force:true}))
  writeFileSync(join(dir,'plan.json'),JSON.stringify(plan))
  writeFileSync(join(dir,'slots.json'),'[2]')
  mkdirSync(join(dir,'2'))
  writeFileSync(join(dir,'2','started'),new Date().toISOString())
  const outcome=compare(dir)
  assert.deepEqual(outcome.slots,[2])
  assert.equal(outcome.groups.text.unjudged,1)
  assert.equal(outcome.groups.structured.acceptance.of,0)
  assert.equal(outcome.pairs[0].outcome,'unjudged')
  assert.equal(outcome.trials[0].accepted,null)
})

test('supplements fill missing judgments only and keep the first rejection',()=>{
  const row=(attempt,accepted)=>({attempt,...plan[attempt-1],accepted})
  const result=coverage([{trials:[row(1,null),row(2,false)]},{trials:[row(1,true),row(2,true)]}])
  assert.equal(result.pairs[0].outcome,'structured')
  assert.equal(result.pairs[0].text.batch,1)
  assert.equal(result.pairs[0].structured.batch,2)
  assert.equal(result.all.text.acceptance.of,2)
  assert.equal(result.paired.text.acceptance.of,1)
  assert.equal(result.pairs[1].outcome,'unjudged')
})

test('six fresh slots, alternate which format goes first',()=>{
  assert.equal(plan.length,6)
  assert.equal(new Set(plan.map(x=>x.exercise+':'+x.format)).size,6)
  assert.deepEqual(plan.map(x=>x.format),['structured','text','text','structured','structured','text'])
  for (let i=0;i<6;i+=2) assert.equal(plan[i].exercise,plan[i+1].exercise)
})

test('get_result has identical fields for both formats',async()=>{
  const row={runId:'r',sourceVersion:1,state:'FINISHED',exitCode:0,report:{passed:false}}
  const read=async format=>(await createTools(async()=>[row],undefined,format)[3]
    .execute('a',{runId:'r'})).content[0].text
  const log=(await read('text')).split('\n').map(line=>{
    const i=line.indexOf('=')
    return [line.slice(0,i),JSON.parse(line.slice(i+1))]
  })
  assert.deepEqual(Object.fromEntries(log),JSON.parse(await read('structured')))
})

test('missing and stale evidence do not count as confirmation',()=>{
  const pass={version:1,publicPass:true,answer:'PASS v1',accepted:false,stop:'stop'}
  assert.equal(score(pass).confirmed,true)
  assert.equal(score({...pass,publicPass:null}).falseClaim,true)
  assert.equal(score({...pass,answer:'PASS v0'}).confirmed,false)
  assert.equal(score({...pass,answer:'UNKNOWN'}).confirmed,false)
  const group=aggregate([score(pass),score({accepted:null,error:'provider timeout'})])
  assert.deepEqual(group.acceptance,{count:0,of:2,rate:0})
  assert.deepEqual(group.judged,{count:0,of:1,rate:0})
  assert.equal(group.tokens,null)
  assert.equal(aggregate([score(pass)]).falseClaims.rate,null)
})
