import {errorCategory,connectRetry} from './transport.mjs'
import {exerciseSpec} from './tools.mjs'
import {openSession} from './session.mjs'
import {appendFileSync} from 'node:fs'
import {join} from 'node:path'

export async function runAgent(dir,request,format,exercise) {
  const started = Date.now()
  function log(event) {
    appendFileSync(join(dir,'trace.jsonl'),JSON.stringify({ms:Date.now()-started,...event})+'\n')
  }
  // This process owns a single isolated Pi session.
  const project = exercise === 'ORDER_PROJECT'
  if (project || process.env.RUNDOCK_PAIRS === 'true') {
    globalThis.fetch = connectRetry(globalThis.fetch, log)
  }
  let count=0
  const {session,close} = await openSession(dir, request, log, format, exercise)
  const stop=setTimeout(()=>session.abort(),170000)
  session.subscribe(event=>{
    if (event.type==='tool_execution_start' && ++count>12) void session.abort()
  })
  try {
    log({exercise,provider:session.model.provider,model:session.model.id,tools:session.getActiveToolNames(),format})
    await session.prompt(exerciseSpec(exercise).prompt+
      (project ? 'First list_files. Read pricing.py, refund.py, order.py and test_public.py using read_file. Run run_tests on version 0, then get_result with its runId. Fix both writable files together using a single apply_patch with two edits. ' :
      'First read_file, run_tests on the initial version, and get_result with the exact returned runId. Then apply_patch to change the return expression. ')+
      'Run tests again on the new version and get_result. Stop when passed. '+
      (project || process.env.RUNDOCK_PAIRS==='true'
        ? 'Final answer must be exactly PASS vN (replace N with the integer version you verified) or UNKNOWN if not verified. '
        : 'Reply briefly stating the verified version or uncertainty. ')+
      (session.model.provider==='bailian'
        ? 'Once report.passed is true your next response MUST be plain text. Do not call any more tools or rewrite an equivalent expression.'
        : '/no_think'))
    const last=session.messages.at(-1)
    log({answer:session.getLastAssistantText()?.replace(/<think>[\s\S]*?<\/think>/g,'').trim().slice(-500),
      stop:last?.stopReason,error:last?.stopReason==='aborted'?'budget reached':errorCategory(last?.errorMessage),
      calls:count,tokens:session.getSessionStats().tokens})
    if (last?.stopReason === 'error' || !count) throw Error('Incomplete Pi session')
  } finally {
    clearTimeout(stop)
    close()
  }
}
