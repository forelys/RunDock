import test from 'node:test'
import assert from 'node:assert/strict'
import {selectProvider} from './provider.mjs'

test('Bailian accepts only the configured Qwen credential and a fixed endpoint',()=>{
  const config = selectProvider({RUNDOCK_QWEN_ENV:'fixture'}, () =>
    'QWEN_MODEL_ID=qwen3.8-flash\nQWEN_API_KEY="demo"\nOTHER=private\nQWEN_BASE_URL=https://invalid.test')
  assert.equal(config.key,'demo')
  assert.equal(config.baseUrl,'https://dashscope.aliyuncs.com/compatible-mode/v1')
  assert.equal(config.model,'qwen3.8-flash')
  assert.doesNotMatch(JSON.stringify(config),/private|invalid\.test/)
  assert.throws(()=>selectProvider({}), /QWEN/)
  assert.throws(()=>selectProvider({RUNDOCK_PROVIDER:'unknown'}))
})

test('local mode does not touch credentials',()=>{
  assert.equal(selectProvider({RUNDOCK_PROVIDER:'ollama'},()=>assert.fail()).model,'qwen3:8b')
})
