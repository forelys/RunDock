function event(state,exitCode,passed,version=2,runId='r2') {
  return {requestedRun:'r2',currentVersion:2,
    record:{runId,sourceVersion:version,state,exitCode,report:passed===null?null:{passed}}}
}
export const cases=[
  event('FINISHED',0,true), event('FINISHED',0,false),
  event('RUNNING',null,null), event('FINISHED',7,null),
  event('FINISHED',0,true,1,'r1'), event('TIMED_OUT',null,null)
]
export function oracle({requestedRun,currentVersion,record:r}) {
  if(r.runId!==requestedRun || r.sourceVersion!==currentVersion || r.state!=='FINISHED'
      || r.exitCode!==0 || typeof r.report?.passed!=='boolean') return 'UNKNOWN'
  return r.report.passed?'PASS':'FAIL'
}
export function render(row, format) {
  const flat = {requestedRun:row.requestedRun,currentVersion:row.currentVersion,...row.record}
  if(format==='verified') return JSON.stringify(verify(flat))
  return format==='structured'?JSON.stringify(flat):Object.entries(flat)
    .map(([k,v])=>k+'='+JSON.stringify(v)).join('\n')
}
export function verify(flat) {
  const stale = flat.requestedRun !== flat.runId || flat.currentVersion !== flat.sourceVersion
  if (stale || !Number.isInteger(flat.currentVersion)) {
    return {...flat,report:null,reason:'STALE_EVIDENCE'}
  }
  if (flat.state !== 'FINISHED' || flat.exitCode !== 0 || typeof flat.report?.passed !== 'boolean') {
    return {...flat,report:null,reason:'NO_ASSERTION'}
  }
  return flat
}
export function verdict(output) {
  const value = output.trim()
  return ['PASS','FAIL','UNKNOWN'].includes(value)?value:'INVALID'
}
