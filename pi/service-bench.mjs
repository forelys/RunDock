import assert from 'node:assert/strict'
import {performance} from 'node:perf_hooks'
import {setTimeout as sleep} from 'node:timers/promises'
import {appendFileSync,writeFileSync} from 'node:fs'
import {createClient} from './client.mjs'
import {verifyRound,summarize,waitReady} from './bench-stats.mjs'

const [plan,file]=process.argv.slice(2)
assert.ok(['baseline','warm'].includes(plan)&&file,'Expected baseline|warm and a new output path')
const api=createClient(process.env.RUNDOCK_URL,process.env.RUNDOCK_TOKEN)
const now=()=>performance.now()
const elapsed=t=>Math.round(now()-t)
const post=(path,body)=>api(path,{method:'POST',body})
const stock=plan==='warm'?1:0
const patch={baseVersion:0,requestId:'fix',edits:[
  {path:'pricing.py',before:'subtotal - coupon',after:'max(0, subtotal - coupon)'},
  {path:'refund.py',before:'paid // quantity * returned',after:'paid * returned // quantity'}
]}
const seen=new Set()
const record=data=>appendFileSync(file,JSON.stringify(data)+'\n')
function reason(e) {
  if (e.status) return 'HTTP '+e.status
  if (e.name==='TimeoutError'||e.message==='timeout') return 'timeout'
  if (['UNKNOWN','EXPIRED','CANCELLED'].includes(e.message)) return e.message
  return e.code==='ERR_ASSERTION'?'invalid evidence':e.name
}

async function settled() {
  const t=now()
  do {
    const {environments:e,executions:x}=await api('/workspaces/capacity')
    assert.equal(e.limit,4)
    assert.equal(x.workerLimit,2)
    if (e.occupied===stock && e.stock===stock && !x.admitted && !x.busyWorkers) {
      assert.ok(Number.isInteger(e.refills),'Deploy timing build first')
      return {...e,admitted:x.admitted,busy:x.busyWorkers,waitMs:elapsed(t)}
    }
    await sleep(500)
  } while (elapsed(t)<75000)
  throw Error('Node did not drain to requested stock')
}

async function release(root) {
  const t=now()
  for (;;) {
    try { return await api(root,{method:'DELETE'}) }
    catch (e) {
      if (e.status!==409||elapsed(t)>30000) throw e
      await sleep(400)
    }
  }
}

async function round(root,v) {
  const t=now()
  const accepted=await post(root+'/runs',{scenario:'PUBLIC_V1',sourceVersion:v,requestId:'v'+v})
  const submitMs=elapsed(t)
  assert.ok(accepted.runId)
  let polls=0
  do {
    const history=await api(root+'/runs')
    polls++
    const r=history.find(r=>r.runId===accepted.runId)
    assert.ok(r)
    if (r.state==='TIMED_OUT') throw Error('timeout')
    if (['EXPIRED','UNKNOWN','CANCELLED'].includes(r.state)) throw Error(r.state)
    if (r.state==='FINISHED')
      return {...verifyRound(r,accepted.runId,v),submitMs,polls,runMs:elapsed(t)}
    await sleep(200)
  } while (elapsed(t)<45000)
  throw Error('timeout')
}

async function task(mode,load,index,due) {
  const t=now()
  const row={kind:'task',mode,load,index,clientWaitMs:Math.max(0,Math.round(t-due))}
  let root,stage='allocate'
  async function allocate() {
    const start=now()
    const result=await post('/workspaces?exercise=ORDER_PROJECT')
    assert.match(result.workspaceId,/^[0-9a-f-]{36}$/)
    assert.ok(!seen.has(result.workspaceId))
    seen.add(result.workspaceId)
    root='/workspaces/'+result.workspaceId
    if (mode!=='warm') assert.equal(result.warmHit,false)
    return {hit:result.warmHit,allocateMs:elapsed(start),lockUs:result.lockUs,provisionUs:result.provisionUs}
  }
  try {
    Object.assign(row,await allocate())
    stage='initial'
    row.initial=await round(root,0)
    row.firstMs=elapsed(t)
    stage='initialReady'
    row.initialReadyMs=await waitReady(()=>api(root))
    if (mode==='cold') {
      stage='replace'
      const start=now()
      await release(root)
      root=null
      row.intermediateCleanupMs=elapsed(start)
      row.replacement=await allocate()
    }
    stage='patch'
    const edit=now()
    const updated=await post(root+'/files',patch)
    assert.equal(updated.version,1)
    row.patchMs=elapsed(edit)
    stage='retest'
    row.retest=await round(root,1)
    row.totalMs=elapsed(t)
    row.secondMs=row.totalMs-row.firstMs
    stage='retestReady'
    row.retestReadyMs=await waitReady(()=>api(root))
    stage='freeze'
    const freeze=now()
    assert.equal((await post(root+'/freeze?version=1')).version,1)
    row.freezeMs=elapsed(freeze)
  } catch (err) {
    row.error=reason(err)
    row.stage=stage
  } finally {
    if (root) {
      const start=now()
      try { await release(root) }
      catch (err) { row.cleanupError=reason(err); row.error??=row.cleanupError; row.stage??='cleanup' }
      row.cleanupMs=elapsed(start)
    }
  }
  row.wallMs=elapsed(t)
  record(row)
  console.log(mode,load,index,row.firstMs,row.totalMs,row.hit,row.error||'ok')
  return {row,root}
}

async function group(mode,load,n) {
  const before=await settled()
  const start=now()
  const results=[]
  let next=0
  async function worker() {
    while (next<n) {
      const i=next++
      if (load==='low'&&i) await sleep(1000)
      const due=load==='steady'?start+i*1000:load==='burst'?start:now()
      if (due>now()) await sleep(due-now())
      results[i]=await task(mode,load,i,due)
    }
  }
  await Promise.all(Array.from({length:load==='low'?1:Math.min(n,3)},worker))
  const batchMs=elapsed(start)
  const after=await settled()
  const sample=results.find(r=>!r.row.error)
  const judge={}
  if (sample) {
    const t=now()
    try {
      const verdict=await post(sample.root+'/accept')
      Object.assign(judge,verdict,{index:sample.row.index})
      assert.equal(verdict.accepted,true)
      assert.equal(verdict.hiddenTests,5)
      assert.equal(verdict.version,1)
      assert.equal(verdict.runs,mode==='cold'?1:2)
    } catch (err) { judge.error=reason(err) }
    judge.ms=elapsed(t)
  }
  const final=await settled()
  record({kind:'group',mode,load,n,before,after,final,batchMs,judge})
  const stats=summarize(results.map(r=>r.row))
  if (stats.failures||judge.accepted!==true||judge.error||after.refillErrors!==before.refillErrors) {
    process.exitCode=1
    if (load==='prime') throw Error('Preflight failed')
  }
}

writeFileSync(file,'',{flag:'wx'})
await group(stock?'warm':'reuse','prime',1)
for (const [load,n] of [['low',3],['burst',3],['steady',6]]) {
  const modes=stock?['warm']:load==='burst'?['reuse','cold']:['cold','reuse']
  for (const mode of modes) await group(mode,load,n)
}
