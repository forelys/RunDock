import { Type } from 'typebox'
import { verify } from './feedback.mjs'
import { createHash } from 'node:crypto'
import { setTimeout as delay } from 'node:timers/promises'

export function createTools(request, trace = () => {}, format = 'structured', exercise = 'ALLOCATION') {
  const task = exerciseSpec(exercise)
  const version = Type.Integer({minimum:0})
  const key = call => createHash('sha256').update(call).digest('hex')
  const tool = (name, description, args, invoke) => ({
    name, label:name, description,
    parameters: Type.Object(args, {additionalProperties:false}),
    async execute(callId, input, signal) {
      try {
        const details = await invoke(input, key(callId), signal)
        trace({name, input, details})
        const text = format === 'text' && name === 'get_result'
          ? renderLog(details) : JSON.stringify(details)
        return {content:[{type:'text', text}], details}
      } catch (e) {
        trace({name, input, error:e.message})
        throw e
      }
    }
  })
  const tools = [
    tool('read_file','Read '+task.file+' and its current version.',{},
      () => request('/source')),
    tool('apply_patch',task.patch,
      {baseVersion:version, expression:Type.String({minLength:1,maxLength:96})},
      (input, requestId) => request('/patch',{...input,requestId})),
    tool('run_tests','Start public tests on this version. Use get_result on the returned runId.',{version},
      ({version}, requestId) => request('/runs',{requestId,scenario:'PUBLIC_V1',sourceVersion:version})),
    tool('get_result','Wait for this exact run. A missing report is not a pass.',
      {runId:Type.String({minLength:1,maxLength:64})}, async ({runId}, _, signal) => {
        const end = Date.now()+30000
        do {
          const run = (await request('/runs')).find(r => r.runId === runId)
          if (!run) throw Error('Unknown runId')
          if (!['RUNNING','QUEUED','STOPPING','TIMING_OUT'].includes(run.state)) {
            if (format !== 'verified') return run
            const source = await request('/source')
            return verify({...run,requestedRun:runId,currentVersion:source.version})
          }
          await delay(400, undefined, {signal})
        } while (Date.now() < end)
        throw Error('Wait expired. Query the same runId again.')
      })
  ]
  if (exercise !== 'ORDER_PROJECT') return tools
  const path = Type.String({minLength:1,maxLength:64})
  const edit = Type.Object({path,before:Type.String({minLength:1,maxLength:1024}),
    after:Type.String({maxLength:1024})},{additionalProperties:false})
  return [
    tool('list_files','List the project files, writable paths and version.',{},()=>request('/files')),
    tool('read_file','Read one listed file at the current version.',{path},
      ({path})=>request('/files?path='+encodeURIComponent(path))),
    tool('apply_patch',task.patch,
      {baseVersion:version, edits:Type.Array(edit,{minItems:1,maxItems:2})},
      (input,requestId)=>request('/files',{...input,requestId})),
    ...tools.slice(2)
  ]
}

export function renderLog(r) {
  return Object.entries(r).map(([k,v]) => k+'='+JSON.stringify(v)).join('\n')
}

export function exerciseSpec(exercise) {
  switch (exercise) {
    case 'ORDER_PROJECT': return {
      patch:'Commit one batch. For each writable path replace a unique exact before substring with after. Keep signatures. Use only simple assignments, integer arithmetic (+ - * // %), min, max and return.',
      prompt:'Fix order settlement for all nonnegative integer cent amounts. Coupon cannot reduce the payable amount below zero. Refund the proportional amount for returned units rounded down to whole cents (0 <= returned <= quantity, quantity positive). '
    }
    case 'ALLOCATION': return {
      file:'allocation.py',
      patch:'Replace ONLY the last amount expression. Use total, share, single digits, parentheses, + - *. No other syntax.',
      prompt:'Fix allocation.py. Split total in 3 cent-rounded shares. Keep the first two shares unchanged. The third must absorb the rounding difference so the sum equals total for every input. '
    }
    case 'RESCHEDULE': return {
      file:'reschedule.py',
      patch:'Replace the return expression with one Python comparison using saved and incoming, or a boolean literal. No statements.',
      prompt:'Fix reschedule.py. Accept a rescheduling event only if its incoming integer version is strictly newer than the saved version. '
    }
    case 'DUPLICATE_REQUEST': return {
      file:'duplicate_request.py',
      patch:'Replace the return expression with one Python membership test using request_id and seen, or a boolean literal. No statements.',
      prompt:'Fix duplicate_request.py. Accept a request only on its first occurrence. seen is a list of previous request IDs. Match the entire ID case-sensitively. '
    }
    default: throw Error('Unknown exercise')
  }
}
