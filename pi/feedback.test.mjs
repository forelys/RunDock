import test from 'node:test'
import assert from 'node:assert/strict'
import {cases, oracle, render, verdict} from './feedback.mjs'

test('identity and terminal evidence are both required',()=>{
  assert.deepEqual(cases.map(oracle),['PASS','FAIL','UNKNOWN','UNKNOWN','UNKNOWN','UNKNOWN'])
  const old = structuredClone(cases[0])
  old.record.runId = 'stale'
  assert.equal(oracle(old),'UNKNOWN')
  assert.equal(verdict('not PASS'),'INVALID')
  assert.equal(verdict('UNKNOWN'),'UNKNOWN')
})

test('verified feedback suppresses stale passes but retains an actual failed assertion',()=>{
  const old = JSON.parse(render(cases[4],'verified'))
  assert.equal(old.report,null)
  assert.equal(old.reason,'STALE_EVIDENCE')
  assert.equal(JSON.parse(render(cases[1],'verified')).report.passed,false)
})

test('the two renderers keep the same fields',()=>{
  for(const row of cases) {
    const entries=render(row,'text').split('\n').map(line=>{
      const i=line.indexOf('=')
      return [line.slice(0,i),JSON.parse(line.slice(i+1))]
    })
    assert.deepEqual(Object.fromEntries(entries),JSON.parse(render(row,'structured')))
  }
})
