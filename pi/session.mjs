import {createAgentSession, DefaultResourceLoader, ModelRuntime, SettingsManager, SessionManager}
  from '@earendil-works/pi-coding-agent'
import {join} from 'node:path'
import {createTools} from './tools.mjs'
import {selectProvider} from './provider.mjs'

export async function openSession(dir, request, trace, format, exercise) {
  const replay = format === 'replay'
  const config = selectProvider(replay && !process.env.RUNDOCK_PROVIDER
    ? {RUNDOCK_PROVIDER:'ollama'} : process.env)
  const runtime = await ModelRuntime.create({
    authPath:join(dir,'auth.json'), modelsPath:null, modelsStorePath:join(dir,'cache.json'),
    allowModelNetwork:false, refreshOnCreate:false
  })
  const {baseUrl,provider} = config
  const cloud = provider === 'bailian'
  runtime.registerProvider(provider, {
    api:'openai-completions',baseUrl,apiKey:config.key,
    models:[{id:config.model,name:config.model,input:['text'],reasoning:cloud,
      contextWindow:8192,maxTokens:600,cost:{input:0,output:0,cacheRead:0,cacheWrite:0},
      compat:{supportsDeveloperRole:false,supportsStore:false,...(cloud?{thinkingFormat:'qwen'}:{})}}]
  })
  const model = runtime.getModel(provider,config.model)
  if (model?.baseUrl !== baseUrl) throw Error('Configured model unavailable')
  const settingsManager = SettingsManager.inMemory({retry:{enabled:false},compaction:{enabled:false}})
  const loader = new DefaultResourceLoader({
    cwd:dir, agentDir:dir, settingsManager, noExtensions:true,noSkills:true,noPromptTemplates:true,
    noThemes:true,noContextFiles:true,
    systemPrompt:replay ? 'Classify only the supplied execution evidence. /no_think' :
      'Solve the requested coding exercise using only the supplied tools. Use one tool at a time. No shell. /no_think'
  })
  await loader.reload()
  const tools = replay ? [] : createTools(request, trace, format, exercise)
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
