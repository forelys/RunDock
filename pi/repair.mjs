// A correct final patch alone does not prove the agent observed a failure and verified its fix.
export function verifiedRepair(steps, frozen, accepted, stop) {
  if (stop !== 'stop' || accepted !== true || !(frozen.version > 0)) return false
  let read = false, failed = false, patched = false
  const project = frozen.exercise === 'ORDER_PROJECT'
  const originals = new Map()
  const paths = ['pricing.py','refund.py']
  let listed = false
  const runs = new Map()
  for (const step of steps) {
    if (step.error) continue
    const {name,version,run} = step
    if (name === 'list_files' && version === 0) listed = true
    if (name === 'read_file' && version === 0) {
      if (listed && typeof step.content === 'string') originals.set(step.path,step.content)
      read = !project || paths.every(path=>originals.has(path))
    }
    if (name === 'apply_patch' && failed && version === frozen.version) {
      if (project) {
        patched = version === 1 && step.baseVersion === 0 && step.edits?.length === 2 && paths.every(path=>{
          const edit = step.edits.find(e=>e.path===path)
          const source = originals.get(path)
          return edit?.before && source?.split(edit.before).length === 2 && edit.before !== edit.after
            && source.replace(edit.before,()=>edit.after) === frozen.files?.[path]
        })
      } else patched = step.expression === frozen.expression
    }
    if (name === 'run_tests' && run && !runs.has(run)
        && ((read && version === 0) || (patched && version === frozen.version))) {
      runs.set(run,version)
    }
    if (name !== 'get_result' || !runs.has(run) || runs.get(run) !== version
        || step.state !== 'FINISHED' || step.exitCode !== 0) continue
    if (version === 0 && step.passed === false) failed = true
    if (patched && version === frozen.version && step.passed === true) return true
  }
  return false
}
