import {runAgent} from './agent.mjs'

const [dir,port,id,format='structured',exercise='ALLOCATION'] = process.argv.slice(2)
if (!/^\d+$/.test(port) || !/^[a-f0-9-]{36}$/.test(id)) throw Error('Invalid test workspace')
const endpoint = 'http://127.0.0.1:'+port+'/workspaces/'+id
let requests=0
async function request(path,body) {
  if (++requests > 120) throw Error('Request budget exhausted')
  const response = await fetch(endpoint+path,{
    method:body?'POST':'GET', redirect:'error',signal:AbortSignal.timeout(15000),
    headers:{'Content-Type':'application/json'},body:body?JSON.stringify(body):undefined
  })
  if (!response.ok) throw Error('RunDock HTTP '+response.status+' at '+path)
  return response.json()
}
await runAgent(dir,request,format,exercise)
