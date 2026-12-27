import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createTools } from './tools.mjs'
import { verifiedRepair } from './repair.mjs'

const edits = ['pricing.py','refund.py'].map(path => ({path,before:'wrong',after:'fixed'}))
test('project exposes five tools and sends one idempotent batch', async () => {
  const log = []
  const tools = createTools(async (path,body)=>log.push({path,body}),undefined,'structured','ORDER_PROJECT')
  assert.deepEqual(tools.map(t=>t.name),['list_files','read_file','apply_patch','run_tests','get_result'])
  await tools[0].execute('list',{})
  await tools[1].execute('read',{path:'pricing.py'})
  for (let i=0;i<2;i++) await tools[2].execute('same',{baseVersion:0,edits})
  assert.deepEqual(log.map(r=>r.path),['/files','/files?path=pricing.py','/files','/files'])
  assert.deepEqual(log[2].body.edits,edits)
  assert.deepEqual(log[2],log[3])
})

test('project repair links both files to the frozen version and both exact runs', () => {
  const frozen = {exercise:'ORDER_PROJECT',version:1,files:{'pricing.py':'fixed','refund.py':'fixed'}}
  const runs = version => [
    {name:'run_tests',version,run:'r'+version},
    {name:'get_result',version,run:'r'+version,passed:!!version,state:'FINISHED',exitCode:0}
  ]
  const trace = [{name:'list_files',version:0},
    ...edits.map(({path})=>({name:'read_file',path,version:0,content:'wrong'})),
    ...runs(0), {name:'apply_patch',version:1,baseVersion:0,edits}, ...runs(1)]
  assert.equal(verifiedRepair(trace,frozen,true,'stop'),true)
  for (let i=0;i<trace.length;i++)
    assert.equal(verifiedRepair(trace.filter((_,j)=>i!==j),frozen,true,'stop'),false)
  frozen.files['refund.py']='other'
  assert.equal(verifiedRepair(trace,frozen,true,'stop'),false)
})
