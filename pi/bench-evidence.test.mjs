import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {groupRows} from './bench-report.mjs'

const read=name=>readFileSync(new URL('../docs/experiments/023-'+name+'.jsonl',import.meta.url),'utf8')
  .trim().split(/\r?\n/).map(line=>JSON.parse(line))

test('023 archived HTTP evidence matches both revisions, independent verdicts and resource counts',()=>{
  const groups=groupRows([...read('baseline'),...read('warm')])
  for (const {mode,tasks,judge,before,after,final,stats} of groups) {
    const stock=mode==='warm'?1:0
    assert.equal(stats.failures,0)
    assert.equal(stats.allocations,tasks.length)
    for (const t of tasks) {
      assert.deepEqual([t.initial.version,t.initial.tests,t.initial.failed],[0,2,2])
      assert.deepEqual([t.retest.version,t.retest.tests,t.retest.failed],[1,2,0])
      assert.equal(t.totalMs,t.firstMs+t.secondMs)
      assert.equal(!!t.replacement,mode==='cold')
      if (mode!=='warm') assert.equal(t.hit,false)
      if (t.replacement) assert.equal(t.replacement.hit,false)
      for (const key of ['lockUs','provisionUs','initialReadyMs','retestReadyMs','freezeMs','cleanupMs'])
        assert.ok(Number.isFinite(t[key])&&t[key]>=0,key)
    }
    assert.deepEqual([judge.accepted,judge.version,judge.runs,judge.hiddenTests,judge.hiddenFailed,judge.error],
      [true,1,mode==='cold'?1:2,5,0,undefined])
    for (const e of [before,after,final])
      assert.deepEqual([e.occupied,e.stock,e.admitted,e.busy,e.refillErrors],[stock,stock,0,0,0])
    assert.equal(after.refills-before.refills,stats.hits)
  }
})

test('023 failed preflight remains separately traceable',()=>{
  const [attempt,group]=read('preflight')
  assert.deepEqual([attempt.load,attempt.retest.failed,attempt.stage,attempt.error,group.final.occupied],
    ['prime',0,'freeze','HTTP 409',0])
})
