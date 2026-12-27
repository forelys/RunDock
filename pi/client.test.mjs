import test from 'node:test'
import assert from 'node:assert/strict'
import { createClient, withWorkspace } from './client.mjs'

test('remote API keeps credentials on configured origin and refuses redirects', async()=>{
  const calls=[]
  const api=createClient('https://example.test:8443/', 'fixture',async(url,opts)=>{
    calls.push([String(url),opts])
    return Response.json({version:1})
  })
  await api('/workspaces',{method:'POST'})
  assert.equal(calls[0][0],'https://example.test:8443/workspaces')
  assert.equal(calls[0][1].headers.Authorization,'Bearer fixture')
  assert.equal(calls[0][1].redirect,'error')
  for (const path of ['//other.test','https://other.test','/workspaces/../other'])
    await assert.rejects(api(path))
  assert.equal(calls.length,1)
  for (const origin of ['http://example.test','https://user:pass@example.test','https://host/api'])
    assert.throws(()=>createClient(origin,'fixture'))
  assert.throws(()=>createClient('https://host',''))
})

test('failure still releases exactly the allocated workspace',async()=>{
  const calls=[]
  const id='11111111-2222-4333-8444-555555555555'
  const api=async(path,opts)=>{
    calls.push([path,opts?.method])
    return {workspaceId:id}
  }
  await assert.rejects(withWorkspace(api,async()=>{throw Error('interrupted')}),/interrupted/)
  assert.deepEqual(calls.at(-1),['/workspaces/'+id,'DELETE'])
})
