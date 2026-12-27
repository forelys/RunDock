// A correct final patch alone does not prove the agent observed a failure and verified its fix.
export function verifiedRepair(steps, frozen, accepted, stop) {
  if (stop !== 'stop' || accepted !== true || !(frozen.version > 0)) return false
  let read = false, failed = false, patched = false
  const runs = new Map()
  for (const step of steps) {
    if (step.error) continue
    const {name,version,run} = step
    if (name === 'read_file' && version === 0) read = true
    if (name === 'apply_patch' && failed && version === frozen.version
        && step.expression === frozen.expression) patched = true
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
