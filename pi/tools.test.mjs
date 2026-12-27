import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createTools } from './tools.mjs'

test('event tools describe only the bound exercise', () => {
  for (const [task,field] of [['RESCHEDULE','incoming'],['DUPLICATE_REQUEST','seen']]) {
    const tools = createTools(null, undefined, 'structured', task)
    assert.equal(tools.length,4)
    assert.match(tools[1].description,new RegExp(field))
    assert.doesNotMatch(tools[1].description,/share/)
  }
  assert.throws(()=>createTools(null,undefined,'structured','UNKNOWN'))
})

test('tool set is closed and a retry keeps the run key', async () => {
  const calls = []
  const tools = createTools(async (path, body) => {
    calls.push([path, body])
    return {runId: 'r', sourceVersion: 3, state: 'QUEUED'}
  })
  assert.deepEqual(tools.map(t => t.name), ['read_file','apply_patch','run_tests','get_result'])
  await tools[2].execute('a', {version:3})
  await tools[2].execute('a', {version:3})
  assert.equal(calls[0][1].requestId, calls[1][1].requestId)
  assert.equal(calls[0][1].sourceVersion, 3)
  await tools[2].execute('b', {version:3})
  assert.notEqual(calls[0][1].requestId, calls[2][1].requestId)
})

test('no result borrows a prior pass', async () => {
  const tools = createTools(async () => [
    {runId:'old',state:'FINISHED',report:{passed:true}},
    {runId:'new',state:'FINISHED',exitCode:7,report:null}
  ])
  const failed = await tools[3].execute('v', {runId:'new'})
  assert.equal(failed.details.exitCode,7)
  assert.equal(failed.details.report,null)
  assert.doesNotMatch(failed.content[0].text, /passed.*true/)
  await assert.rejects(() => tools[3].execute('x',{runId:'missing'}))
})
