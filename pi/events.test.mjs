import test from 'node:test'
import assert from 'node:assert/strict'
import {exercises, evaluate} from './events.mjs'

for (const task of exercises) {
  test(task.id,()=>{
    assert.equal(evaluate(task.publicCases,task.initial),false)
    assert.equal(evaluate(task.publicCases,task.reference),true)
    assert.equal(evaluate(task.privateCases,task.reference),true)
    assert.equal(evaluate(task.privateCases,()=>false),false)
    assert.equal(evaluate(task.privateCases,()=>true),false)
  })
}
