import {verifiedRepair} from './repair.mjs'
import {existsSync,readFileSync} from 'node:fs'
import {join} from 'node:path'
import {pathToFileURL} from 'node:url'

export function summarize(dir) {
  const read = file=>readFileSync(join(dir,file),'utf8')
  const events = read('trace.jsonl').trim().split(/\r?\n/).map(line => JSON.parse(line))
  const judge = existsSync(join(dir,'judge.json')) ? JSON.parse(read('judge.json')) : {accepted:null,runs:null}
  const frozen = existsSync(join(dir,'frozen.json')) ? JSON.parse(read('frozen.json')) : {version:null}
  const end = events.at(-1)
  const ids = new Map()
  function alias(id) {
    if (!id) return undefined
    if (!ids.has(id)) ids.set(id,'run-'+(ids.size+1))
    return ids.get(id)
  }
  const steps = events.filter(e=>e.name).map(({ms,name,input,details:d,error})=>({
    ms,name,version:d?.version ?? d?.sourceVersion ?? input.version ?? input.baseVersion,
    path:input.path,content:d?.content,edits:input.edits,baseVersion:input.baseVersion,
    project:d?.report?.project,
    expression:name==='apply_patch'?input.expression:undefined,
    run:alias(d?.runId ?? input.runId),state:d?.state,exitCode:d?.exitCode,
    passed:d?.report?.passed,error
  }))
  const evidence = steps.filter(s=>s.name==='get_result' && s.version===frozen.version
    && s.state==='FINISHED' && s.exitCode===0).at(-1)
  return {exercise:events[0].exercise,provider:events[0].provider,model:events[0].model,format:events[0].format,steps,version:frozen.version,
    publicPass:evidence?.passed??null,verifiedRepair:verifiedRepair(steps,frozen,judge.accepted,end.stop),
    answer:end.answer?.replace(/<think>[\s\S]*?<\/think>/g,'').trim(),stop:end.stop,error:end.error,
    connections:events.filter(e=>e.connectRetry).map(({ms,code,connectRetry})=>({ms,code,connectRetry})),
    ms:end.ms,calls:end.calls,tokens:end.tokens,...judge}
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  for (const dir of process.argv.slice(2)) console.log(JSON.stringify(summarize(dir),null,2))
}
