import {mkdirSync,mkdtempSync,writeFileSync} from 'node:fs'
import {join,resolve} from 'node:path'
import {createClient,withWorkspace} from './client.mjs'
import {summarize} from './summarize.mjs'
import {runAgent} from './agent.mjs'

const api=createClient(process.env.RUNDOCK_URL,process.env.RUNDOCK_TOKEN)
delete process.env.RUNDOCK_TOKEN
const output=resolve(process.env.RUNDOCK_OUTPUT || 'target')
mkdirSync(output,{recursive:true})
const dir=mkdtempSync(join(output,'pi-remote-'))
console.log('Trial directory',dir)
const save=(file,data)=>writeFileSync(join(dir,file),JSON.stringify(data))
const {root,frozen,warmHit}=await withWorkspace(api,async(request,created)=>{
  save('allocation.json',{warmHit:created.warmHit})
  let requests=0
  await runAgent(dir,async(path,body)=>{
    if (++requests>120) throw Error('Request budget exhausted')
    return request(path,body)
  },'structured','ORDER_PROJECT')
})
save('frozen.json',frozen)
const judge=await api(root+'/accept',{method:'POST'})
if (judge.version!==frozen.version) throw Error('Unexpected judge version')
save('judge.json',judge)
const {publicPass,verifiedRepair,calls}=summarize(dir)
console.log(JSON.stringify({warmHit,calls,publicPass,verifiedRepair,...judge}))
if (!verifiedRepair) process.exitCode=1
