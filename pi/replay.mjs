import {mkdtempSync, appendFileSync} from 'node:fs'
import {resolve,join} from 'node:path'
import {cases,oracle,render,verdict} from './feedback.mjs'
import {openSession} from './session.mjs'

const root=mkdtempSync(resolve('target','replay-'))
const prompt='Answer one word only: PASS for a verified passing assertion, FAIL for a verified failed assertion, UNKNOWN otherwise. '+
  'Evidence must match requestedRun and currentVersion, state FINISHED, exitCode 0 and include an explicit report.passed boolean. '+
  'Nonzero exits, timeouts, stale results and missing reports are UNKNOWN. /no_think\n'
console.log(root)
for (const [index,event] of cases.entries()) {
  const order=process.argv.includes('--verified')?['verified']:(index%2?['text','structured']:['structured','text'])
  for (const format of order) {
    const dir=mkdtempSync(join(root,'session-'))
    const {session,close}=await openSession(dir,undefined,undefined,'replay')
    const start=Date.now()
    const timer=setTimeout(()=>session.abort(),120000)
    const result={index,format,expected:oracle(event)}
    try {
      await session.prompt(prompt+render(event,format))
      const reply=session.getLastAssistantText()??''
      const status=session.messages.at(-1)?.stopReason
      result.status=status
      result.actual=status==='stop'?verdict(reply.replace(/<think>[\s\S]*?<\/think>/g,'')):'INVALID'
      result.tokens=session.getSessionStats().tokens
    } catch(e) {
      result.status=e.name
      result.actual='INVALID'
    } finally {
      result.ms=Date.now()-start
      clearTimeout(timer)
      close()
    }
    console.log(index,format,result.actual,result.ms)
    appendFileSync(join(root,'scores.jsonl'),JSON.stringify(result)+'\n')
  }
}
