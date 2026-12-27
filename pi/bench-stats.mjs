import assert from 'node:assert/strict'
import {setTimeout as sleep} from 'node:timers/promises'

export async function waitReady(read) {
  const start=performance.now()
  do {
    const {state}=await read()
    if (state==='READY') return Math.round(performance.now()-start)
    assert.ok(['RUNNING','QUEUED'].includes(state))
    await sleep(200)
  } while (performance.now()-start<30000)
  throw Error('timeout')
}

export function distribution(values) {
  if (!values.every(n=>Number.isFinite(n)&&n>=0)) throw Error('Invalid duration')
  const sorted=values.slice().sort((a,b)=>a-b)
  const rank=p=>sorted[Math.ceil(p*sorted.length)-1]??null
  return {n:values.length,p50:rank(.5),p95:rank(.95)}
}

export function verifyRound(run,id,version) {
  assert.equal(run.runId,id)
  assert.equal(run.sourceVersion,version)
  assert.equal(run.state,'FINISHED')
  assert.equal(run.exitCode,0)
  assert.equal(run.report.passed,version===1)
  const p=run.report.project
  assert.equal(p.tests,2)
  assert.equal(p.failed,version===0?2:0)
  for (const key of ['queueUs','execUs','initUs','prepareUs','pytestUs'])
    assert.ok(Number.isSafeInteger(p[key])&&p[key]>=0,key)
  const {tests,failed,summary,...timing}=p
  return {version,tests,failed,...timing}
}

export function summarize(rows) {
  const allocated=rows.filter(r=>typeof r.hit==='boolean')
  const first=allocated.filter(r=>r.firstMs!=null)
  const completed=rows.filter(r=>!r.error&&r.totalMs!=null)
  const metric=(items,key)=>distribution(items.map(r=>r[key]).filter(n=>n!=null))
  return {attempts:rows.length,completed:completed.length,
    failures:rows.length-completed.length,timeouts:rows.filter(r=>r.error==='timeout').length,
    rejected:rows.filter(r=>r.error==='HTTP 429').length,
    allocations:allocated.length,hits:allocated.filter(r=>r.hit).length,
    firstMs:metric(first,'firstMs'),totalMs:metric(completed,'totalMs'),
    secondMs:metric(completed,'secondMs'),
    hitFirstMs:metric(first.filter(r=>r.hit),'firstMs'),
    missFirstMs:metric(first.filter(r=>!r.hit),'firstMs'),
    cleanupMs:metric(rows,'cleanupMs'),clientWaitMs:metric(rows,'clientWaitMs'),
    allocateMs:metric(rows,'allocateMs')}
}
