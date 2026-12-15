import fs from 'node:fs'

export const benchmarks = ['baseline', 'lead', 'leadTrail', 'predicateTrue', 'spliceProceed', 'siteInvoke']

export function validateJmh(file) {
  const records = JSON.parse(fs.readFileSync(file, 'utf8'))
  if (records.length !== benchmarks.length) throw new Error(`JMH 数量错误: ${file}`)
  return Object.fromEntries(benchmarks.map(name => {
    const row = records.find(r => r.benchmark.endsWith('.' + name))
    const primary = row?.primaryMetric
    const gc = row?.secondaryMetrics?.['gc.alloc.rate.norm']
    if (!row || primary?.scoreUnit !== 'ns/op' || !Number.isFinite(primary.score) ||
        gc?.scoreUnit !== 'B/op' || !Number.isFinite(gc.score)) throw new Error(`JMH 缺少 ${name} 的 ns/op 或 B/op：${file}`)
    return [name, row]
  }))
}
