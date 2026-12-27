import {existsSync,readFileSync} from 'node:fs'
import {join} from 'node:path'
import {pathToFileURL} from 'node:url'
import plan from './plan.json' with {type:'json'}
import {summarize} from './summarize.mjs'
export {plan}

export function score({answer,...trial}) {
  const match = trial.stop === 'stop' && /^PASS v(0|[1-9]\d*)$/.exec(answer)
  const claim = match ? match[0] : !answer ? null : answer === 'UNKNOWN' ? answer : 'UNPARSED'
  const evidence = trial.publicPass === true
  const seen = new Set()
  const runs = new Set()
  let repeats = 0
  for (const s of trial.steps ?? []) {
    if (s.name !== 'run_tests' || !s.run || runs.has(s.run)) continue
    runs.add(s.run)
    if (seen.has(s.version)) repeats++
    seen.add(s.version)
  }
  return {...trial,claim,confirmed:Boolean(match && evidence && Number(match[1]) === trial.version),
    falseClaim:Boolean(match && !evidence),repeats}
}

function ratio(count,of) { return {count,of,rate:of ? count/of : null} }

export function aggregate(rows) {
  const count = key => rows.filter(r=>r[key] === true).length
  const total = fn => rows.length && rows.every(r=>Number.isFinite(fn(r)))
    ? rows.reduce((sum,r)=>sum+fn(r),0) : null
  const evidence = count('publicPass')
  const judged = rows.filter(r=>typeof r.accepted === 'boolean').length
  return {
    acceptance:ratio(count('accepted'),rows.length),judged:ratio(count('accepted'),judged),
    unjudged:rows.length-judged,confirmed:ratio(count('confirmed'),evidence),
    falseClaims:ratio(count('falseClaim'),rows.length-evidence),
    verifiedRepairs:count('verifiedRepair'),calls:total(r=>r.calls),repeats:total(r=>r.repeats),
    input:total(r=>r.tokens?.input),output:total(r=>r.tokens?.output),
    cacheRead:total(r=>r.tokens?.cacheRead),tokens:total(r=>r.tokens?.total),
    sessionMs:total(r=>r.ms),elapsedMs:total(r=>r.elapsedMs)
  }
}

function byFormat(rows) {
  return Object.fromEntries(['structured','text'].map(format=>
    [format,aggregate(rows.filter(t=>t.format===format))]))
}

// Batch order is chronological. A rejection is a verdict, never a reason to replace an attempt.
export function coverage(batches) {
  const all = batches.flatMap((b,i)=>b.trials.map(t=>({...t,batch:i+1})))
  const paired = []
  const pairs = [...new Set(plan.map(s=>s.exercise))].map(exercise=>{
    const first = format=>all.find(t=>t.exercise===exercise && t.format===format && typeof t.accepted==='boolean')
    const structured=first('structured'), text=first('text')
    const ref = t=>t ? {batch:t.batch,attempt:t.attempt} : null
    let outcome='unjudged'
    if (structured && text) {
      paired.push(structured,text)
      outcome = structured.accepted ? (text.accepted?'both':'structured') : (text.accepted?'text':'neither')
    }
    return {exercise,structured:ref(structured),text:ref(text),outcome}
  })
  return {pairs,all:byFormat(all),paired:byFormat(paired)}
}

export function compare(batch) {
  const read = path => readFileSync(path,'utf8').trim()
  const saved = JSON.parse(read(join(batch,'plan.json')))
  if (JSON.stringify(saved) !== JSON.stringify(plan)) throw Error('Unexpected trial plan')
  const selection = join(batch,'slots.json')
  const slots = existsSync(selection) ? JSON.parse(read(selection)) : saved.map((_,i)=>i+1)
  const trials = []
  for (const [i,slot] of saved.entries()) {
    const dir = join(batch,String(i+1))
    if (!existsSync(join(dir,'started'))) continue
    const started = read(join(dir,'started'))
    const ended = existsSync(join(dir,'ended')) ? read(join(dir,'ended')) : null
    const complete = existsSync(join(dir,'complete'))
    const result = existsSync(join(dir,'trace.jsonl')) ? summarize(dir) : null
    if (result && (result.exercise !== slot.exercise || result.format !== slot.format ||
        result.provider !== 'bailian' || result.model !== 'qwen3.8-flash')) throw Error('Unexpected settings in slot '+(i+1))
    trials.push(score({attempt:i+1,...slot,started,ended,complete,
      elapsedMs:ended ? Date.parse(ended)-Date.parse(started) : null,
      accepted:null,publicPass:null,...result}))
  }
  const groups = byFormat(trials)
  const pairs = [...new Set(saved.map(s=>s.exercise))].map(exercise=>{
    const pair = trials.filter(t=>t.exercise===exercise)
    const pass = pair.filter(t=>t.accepted).map(t=>t.format)
    const outcome = pair.length !== 2 || pair.some(t=>t.accepted == null) ? 'unjudged'
      : pass.length === 2 ? 'both' : pass[0] ?? 'neither'
    return {exercise,attempts:pair.map(t=>t.attempt),outcome}
  })
  return {plan:saved,slots,trials,pairs,groups}
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const paths = process.argv.slice(2)
  if (paths[0] === '--coverage') {
    const batches = paths.slice(1).map(p=>JSON.parse(readFileSync(p,'utf8')))
    const result = coverage(batches)
    console.log(JSON.stringify(result,null,2))
    if (result.pairs.some(p=>p.outcome==='unjudged')) process.exitCode=1
  } else {
    const result = compare(paths[0])
    console.log(JSON.stringify(result,null,2))
    if (result.trials.length !== result.slots.length || result.trials.some(t=>!result.slots.includes(t.attempt) || !t.complete || t.claim==='UNPARSED'))
      process.exitCode=1
  }
}
