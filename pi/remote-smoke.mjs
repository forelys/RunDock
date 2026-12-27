// Two independently provisioned clients of a dedicated test node.
import assert from 'node:assert/strict'
import {createClient,withWorkspace} from './client.mjs'
import {createTools} from './tools.mjs'
import {readFileSync,writeFileSync,unlinkSync} from 'node:fs'

const {RUNDOCK_URL:url,RUNDOCK_TOKEN:token,RUNDOCK_PEER_TOKEN:other}=process.env
const api=createClient(url,token)
const peer=createClient(url,other)
const [mode,state]=process.argv.slice(2)
const post={method:'POST'}
const reject=(promise,status=404)=>assert.rejects(promise,e=>e.status===status)

if (mode==='before') {
  const created=await api('/workspaces?exercise=ORDER_PROJECT',post)
  const previous=await api('/workspaces/'+created.workspaceId)
  assert.equal(previous.state,'READY')
  writeFileSync(state,JSON.stringify({id:created.workspaceId,expires:Date.parse(previous.expiresAt)}),{flag:'wx'})
  console.log('Created before restart, warmHit='+created.warmHit)
} else if (mode==='after') {
  const {id,expires}=JSON.parse(readFileSync(state,'utf8'))
  const root='/workspaces/'+id
  await reject(peer(root))
  await reject(peer(root+'/runs'))
  await reject(peer(root,{method:'DELETE'}))
  const current=await api(root)
  assert.equal(current.state,'READY')
  assert.equal(Date.parse(current.expiresAt),expires)
  assert.equal((await api(root+'/files')).version,0)
  await api(root+'/runs')
  await api(root,{method:'DELETE'})
  unlinkSync(state)
  console.log('Restart ownership and release passed')
} else {
  assert.equal((await fetch(url+'/workspaces/capacity',{redirect:'error'})).status,401)
  await reject(createClient(url,'invalid')('/workspaces/capacity'),401)
  const {root,frozen,warmHit}=await withWorkspace(api,async(request,{workspaceId})=>{
    const prefix='/workspaces/'+workspaceId
    for (const path of ['','/source','/files','/runs']) await reject(peer(prefix+path))
    for (const path of ['/renew','/files','/runs','/patch','/freeze?version=0','/accept'])
      await reject(peer(prefix+path,post))
    await reject(peer(prefix,{method:'DELETE'}))
    await reject(api(prefix+'/accept',post),409)
    const tools=Object.fromEntries(createTools(request,undefined,'structured','ORDER_PROJECT').map(t=>[t.name,t]))
    const run=async(version)=>{
      const {details:{runId}}=await tools.run_tests.execute('test'+version,{version})
      await reject(peer(prefix+'/runs/'+runId+'/cancel',post))
      const {details}=await tools.get_result.execute('read'+version,{runId})
      assert.equal(details.report.passed,version===1)
    }
    await run(0)
    await tools.apply_patch.execute('fix',{baseVersion:0,edits:[
      {path:'pricing.py',before:'subtotal - coupon',after:'max(0, subtotal - coupon)'},
      {path:'refund.py',before:'paid // quantity * returned',after:'paid * returned // quantity'}]})
    await run(1)
  })
  assert.equal(frozen.version,1)
  await reject(peer(root+'/runs'))
  await reject(peer(root+'/accept',post))
  const judge=await api(root+'/accept',post)
  assert.equal(judge.accepted,true)
  assert.equal(judge.hiddenTests,5)
  assert.equal(judge.runs,2)
  console.log(JSON.stringify({warmHit,...judge,auth:true,ownership:true}))
}
