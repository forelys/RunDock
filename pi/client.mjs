import {setTimeout as sleep} from 'node:timers/promises'

export function createClient(base,token,send=globalThis.fetch) {
  const server=new URL(base)
  if (server.username || server.password || server.pathname!=='/' || server.search || server.hash
      || !token?.trim() || (server.protocol!=='https:' && !(server.protocol==='http:' &&
        ['127.0.0.1','localhost','[::1]'].includes(server.hostname)))) throw Error('Invalid RunDock endpoint or token')
  return async (path,{method='GET',body}={})=>{
    const url=new URL(path,server)
    if (url.origin!==server.origin || !/^\/workspaces(?:\/|$)/.test(url.pathname)
        || !path.startsWith('/workspaces') || url.pathname!==path.split('?')[0])
      throw Error('Invalid service path')
    const response=await send(url,{method,redirect:'error',signal:AbortSignal.timeout(30000),
      headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
      body:body===undefined?undefined:JSON.stringify(body)})
    if (!response.ok) throw Object.assign(Error('RunDock HTTP '+response.status),{status:response.status})
    if (response.status!==204) return response.json()
  }
}

export async function withWorkspace(api,work) {
  const created=await api('/workspaces?exercise=ORDER_PROJECT',{method:'POST'})
  const id=created.workspaceId
  if (!/^[0-9a-f-]{36}$/.test(id)) throw Error('Invalid workspace response')
  const root='/workspaces/'+id
  const request=(path,body)=>api(root+path,{method:body===undefined?'GET':'POST',body})
  let renewing
  const timer=setInterval(()=>{
    if (!renewing) renewing=request('/renew',{}).catch(()=>{}).finally(()=>{renewing=null})
  },20000)
  try {
    await work(request,created)
    const source=await request('/source')
    const frozen=await request('/freeze?version='+source.version,{})
    return {root,frozen,warmHit:created.warmHit}
  } finally {
    clearInterval(timer)
    await renewing
    for (let n=0; ; n++) {
      try { await api(root,{method:'DELETE'}); break }
      catch (err) {
        if (err.status!==409 || n>=30) throw err
        await sleep(500)
      }
    }
  }
}
