import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {distribution,summarize} from './bench-stats.mjs'

export function groupRows(records) {
  const groups=[]
  const rows=records.filter(r=>r.load!=='prime')
  let count=0
  for (const [load,n] of [['low',3],['burst',3],['steady',6]]) {
    for (const mode of ['cold','reuse','warm']) {
      const batch=rows.filter(r=>r.mode===mode&&r.load===load)
      const tasks=batch.filter(r=>r.kind==='task')
      const summaries=batch.filter(r=>r.kind==='group')
      assert.equal(summaries.length,1,mode+' '+load+' group')
      assert.equal(summaries[0].n,n)
      assert.deepEqual(tasks.map(t=>t.index).sort((a,b)=>a-b),Array.from({length:n},(_,i)=>i))
      groups.push({...summaries[0],tasks,stats:summarize(tasks)})
      count+=n+1
    }
  }
  assert.equal(rows.length,count,'Unexpected records')
  return groups
}

const pair=d=>d.n?d.p50+' / '+d.p95:'—'
const median=values=>distribution(values.filter(n=>n!=null)).p50
const ms=us=>us==null?'—':Math.round(us/1000)
const split=d=>d.n?d.n+' 次，'+pair(d):'—'

function report(groups) {
  console.log('# 023 单节点实测明细\n')
  console.log('时间单位为毫秒。耗时双值为最近秩 P50 / P95，每组至多 6 项，P95 等于最大值。— 表示没有样本。预备任务单独留在原始记录中。')
  function table(title,columns,values,filter=()=>true) {
    const header=['负载','模式',...columns]
    const row=cells=>console.log('| '+cells.join(' | ')+' |')
    console.log('\n## '+title+'\n')
    row(header)
    row(header.map(()=>'---'))
    for (const g of groups.filter(filter)) row([g.load,g.mode,...values(g,g.stats)])
  }
  table('客户端观测',['完成 / 尝试','失败 / 超时 / 429','首次申请','首轮报告','第二阶段','两轮合计','最终释放'],
    (g,s)=>[s.completed+' / '+s.attempts,[s.failures,s.timeouts,s.rejected].join(' / '),
      pair(s.allocateMs),pair(s.firstMs),pair(s.secondMs),pair(s.totalMs),pair(s.cleanupMs)])
  table('首轮各环节 P50',['等锁','锁内领取或创建','执行排队','执行整体','导入','文件准备','pytest'],
    g=>[...['lockUs','provisionUs'].map(k=>ms(median(g.tasks.map(r=>r[k])))),
      ...['queueUs','execUs','initUs','prepareUs','pytestUs'].map(k=>ms(median(g.tasks.map(r=>r.initial?.[k]))))])
  console.log('\n导入、文件准备和 pytest 均在执行整体内，各列分位数不可相加。等锁小于 0.5 ms 显示为 0。')
  table('预热命中与补充',['命中 / 已分配','命中首轮','未命中首轮','补充次数','补充耗时合计','补充失败'],
    ({before:b,after:a},s)=>[s.hits+' / '+s.allocations,split(s.hitFirstMs),split(s.missFirstMs),
      a.refills-b.refills,ms(a.refillUs-b.refillUs),a.refillErrors-b.refillErrors],g=>g.mode==='warm')
  table('批次与独立验收',['客户端等待','批次耗时','批次完成数/分钟','抽验通过数','抽验耗时','最终占用 / 库存'],
    ({batchMs,judge:j,final:f},s)=>[pair(s.clientWaitMs),batchMs,(60000*s.completed/batchMs).toFixed(2),
      j.accepted&&!j.error?(j.hiddenTests-j.hiddenFailed)+' / '+j.hiddenTests:'未通过或缺失',j.ms??'—',f.occupied+' / '+f.stock])
  console.log('\n批次含到达间隔、客户端等待、冻结和最终释放，抽验在批次结束后执行。预热组保留一份库存。')
}

if (import.meta.main) {
  const rows=process.argv.slice(2).flatMap(file=>readFileSync(file,'utf8').trim().split(/\r?\n/).map(line=>JSON.parse(line)))
  report(groupRows(rows))
}
