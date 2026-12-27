import test from 'node:test'
import assert from 'node:assert/strict'
import {distribution, summarize, verifyRound, waitReady} from './bench-stats.mjs'
import {groupRows} from './bench-report.mjs'

test('report excludes primes, retains failed attempts and refuses incomplete or doubled batches',()=>{
  const rows=[]
  for (const mode of ['reuse','cold','warm']) {
    for (const load of ['low','burst','steady']) {
      const n=load==='steady'?6:3
      for(let index=0;index<n;index++) rows.push({kind:'task',mode,load,index,error:'timeout'})
      rows.push({kind:'group',mode,load,n})
    }
  }
  const groups=groupRows([...rows,{kind:'task',load:'prime'}])
  assert.equal(groups.length,9)
  assert.equal(groups[0].stats.timeouts,3)
  assert.throws(()=>groupRows(rows.slice(1)))
  assert.throws(()=>groupRows(rows.slice(0,-1)))
  assert.throws(()=>groupRows([...rows,rows.at(-1)]))
  assert.throws(()=>groupRows([rows[1],...rows.slice(1)]))
})

test('a finished run may still be waiting for the workspace to return to READY',async()=>{
  const states=['RUNNING','READY']
  await waitReady(async()=>({state:states.shift()}))
  assert.equal(states.length,0)
  await assert.rejects(waitReady(async()=>({state:'RELEASED'})))
})

test('nearest rank, zero, missing data and right tail',()=>{
  assert.deepEqual(distribution([9,0,2,6]),{n:4,p50:2,p95:9})
  assert.deepEqual(distribution([]),{n:0,p50:null,p95:null})
  assert.equal(distribution(Array.from({length:20},(_,i)=>i)).p95,18)
  assert.throws(()=>distribution([undefined]))
})

test('failure counts, hit denominator and completed first round survive a later timeout',()=>{
  const stats=summarize([{hit:true,firstMs:17,error:'timeout'},{hit:false,firstMs:30,totalMs:55,secondMs:25},{error:'HTTP 429'}])
  assert.equal(stats.attempts,3)
  assert.equal(stats.completed,1)
  assert.equal(stats.timeouts,1)
  assert.equal(stats.rejected,1)
  assert.equal(stats.hits,1)
  assert.equal(stats.allocations,2)
  assert.equal(stats.firstMs.n,2)
  assert.equal(stats.totalMs.n,1)
  assert.equal(stats.hitFirstMs.p50,17)
  assert.equal(stats.missFirstMs.p50,30)
})

test('stale, incomplete or incorrect execution evidence is not a successful round',()=>{
  const project={tests:2,failed:2,queueUs:10,execUs:100,initUs:4,prepareUs:8,pytestUs:70}
  const r={runId:'a',sourceVersion:0,state:'FINISHED',exitCode:0,report:{passed:false,project}}
  assert.doesNotThrow(()=>verifyRound(r,'a',0))
  for (const change of [{runId:'b'},{sourceVersion:1},{state:'UNKNOWN'},{report:null},{report:{passed:true,project}}])
    assert.throws(()=>verifyRound({...r,...change},'a',0))
})
