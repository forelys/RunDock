import {createAgentSession, DefaultResourceLoader, ModelRuntime, SettingsManager, SessionManager}
  from '@earendil-works/pi-coding-agent'
import {join} from 'node:path'
import {createTools} from './tools.mjs'

export async function openSession(dir, request, trace, format) {
  const replay = format === 'replay'
  const runtime = await ModelRuntime.create({
    authPath:join(dir,'auth.json'), modelsPath:null, modelsStorePath:join(dir,'cache.json'),
    allowModelNetwork:false, refreshOnCreate:false
  })
  const baseUrl = 'http://127.0.0.1:11434/v1'
  runtime.registerProvider('rundock-local', {
    api:'openai-completions',baseUrl,apiKey:'ollama',
    models:[{id:'qwen3:8b',name:'qwen3:8b',input:['text'],reasoning:false,
      contextWindow:8192,maxTokens:600,cost:{input:0,output:0,cacheRead:0,cacheWrite:0},
      compat:{supportsDeveloperRole:false,supportsStore:false}}]
  })
  const model = runtime.getModel('rundock-local','qwen3:8b')
  if (model?.baseUrl !== baseUrl) throw Error('Local model unavailable')
  const settingsManager = SettingsManager.inMemory({retry:{enabled:false},compaction:{enabled:false}})
  const loader = new DefaultResourceLoader({
    cwd:dir, agentDir:dir, settingsManager, noExtensions:true,noSkills:true,noPromptTemplates:true,
    noThemes:true,noContextFiles:true,
    systemPrompt:replay ? 'Classify only the supplied execution evidence. /no_think' :
      'Solve the requested coding exercise using only the supplied tools. Use one tool at a time. No shell. /no_think'
  })
  await loader.reload()
  const tools = replay ? [] : createTools(request, trace, format)
  const {session} = await createAgentSession({
    cwd:dir,agentDir:dir,resourceLoader:loader,settingsManager,
    sessionManager:SessionManager.inMemory(dir),modelRuntime:runtime,model,thinkingLevel:'off',
    noTools:replay?'all':'builtin',customTools:tools
  })
  const names = tools.map(t=>t.name)
  session.setActiveToolsByName(names)
  if (session.getActiveToolNames().sort().join() !== names.sort().join()
      || session.model?.baseUrl !== baseUrl) throw Error('Unexpected tools or provider')
  return {session,close(){session.dispose();runtime.dispose()}}
}
