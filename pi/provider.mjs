import { readFileSync } from 'node:fs'
import { parseEnv } from 'node:util'

export function selectProvider(env, read = path => readFileSync(path,'utf8')) {
  const provider = env.RUNDOCK_PROVIDER || 'bailian'
  if (provider === 'ollama') {
    return {provider,model:'qwen3:8b',baseUrl:'http://127.0.0.1:11434/v1',key:'ollama'}
  }
  if (provider !== 'bailian') throw Error('Unsupported RunDock provider')
  const file = env.RUNDOCK_QWEN_ENV ? parseEnv(read(env.RUNDOCK_QWEN_ENV)) : {}
  const key = (env.QWEN_API_KEY || file.QWEN_API_KEY)?.trim()
  if (!key) throw Error('Configure RUNDOCK_QWEN_ENV or QWEN_API_KEY')
  const model = env.QWEN_MODEL_ID || file.QWEN_MODEL_ID || 'qwen3.8-flash'
  if (!/^qwen[\w.-]+$/i.test(model)) throw Error('Invalid QWEN_MODEL_ID')
  return {provider,model,baseUrl:'https://dashscope.aliyuncs.com/compatible-mode/v1',key}
}
