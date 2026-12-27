import test from 'node:test'
import assert from 'node:assert/strict'
import {connectRetry, errorCategory} from './transport.mjs'

test('only retry failed connections to the model before sending',async()=>{
  const url='https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions'
  const failure=code=>new TypeError('fetch failed',{cause:{code}})
  let calls=0
  const logs=[]
  const request=connectRetry(async()=>{
    if (++calls<3) throw failure('UND_ERR_CONNECT_TIMEOUT')
    return 'ok'
  },e=>logs.push(e))
  assert.equal(await request(url,{body:'{}'}),'ok')
  assert.equal(logs.length,2)
  for (const [host,code,limit] of [[url,'ECONNRESET',1],[url,'UND_ERR_CONNECT_TIMEOUT',3],
      ['http://127.0.0.1/runs','UND_ERR_CONNECT_TIMEOUT',1]]) {
    calls=0
    const fn=connectRetry(async()=>{calls++;throw failure(code)},()=>{})
    await assert.rejects(fn(host,{body:'{}'}))
    assert.equal(calls,limit)
  }
  assert.equal(errorCategory('Connect Timeout Error (attempted address: host:443)'), 'provider timeout')
  assert.equal(errorCategory('429 too many requests'), 'provider HTTP 429')
})
