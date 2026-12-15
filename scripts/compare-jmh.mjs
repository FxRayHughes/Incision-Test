import fs from 'node:fs'
import path from 'node:path'
import { validateJmh, benchmarks } from './validate-jmh.mjs'

const [, , root, ...selected] = process.argv
const output = ['# Incision JMH 前后对照', '', '独立 Paper 进程，forks=0。差值为 after − before；单轮结果只作观察，分配率含服务端噪声。', '']
const keys = ['jmhVersion', 'jdkVersion', 'vmVersion', 'jvmArgs', 'mode', 'threads', 'forks', 'warmupIterations', 'warmupTime', 'measurementIterations', 'measurementTime']
for (const backend of selected.length ? selected : ['jvmti', 'instrumentation']) {
  const [before, after] = ['before', 'after'].map(stage => validateJmh(path.join(root, `${stage}-${backend}`, 'plugins/Incision-Test/jmh', `${backend}.json`)))
  output.push(`## ${backend}`, '', '| 方法 | 旧 ns/op ± 误差 | 新 ns/op ± 误差 | Δ ns/op | 旧 B/op | 新 B/op | Δ B/op |', '|---|---:|---:|---:|---:|---:|---:|')
  for (const name of benchmarks) {
    const a = before[name], b = after[name]
    for (const key of keys) {
      if (JSON.stringify(a[key]) !== JSON.stringify(b[key])) throw new Error(`${name}: ${key} differs`)
    }
    const score = row => row.primaryMetric.score
    const alloc = row => row.secondaryMetrics['gc.alloc.rate.norm'].score
    const timing = row => `${score(row).toFixed(3)} ± ${row.primaryMetric.scoreError.toFixed(3)}`
    output.push(`| ${name} | ${timing(a)} | ${timing(b)} | ${(score(b) - score(a)).toFixed(3)} | ${alloc(a).toFixed(3)} | ${alloc(b).toFixed(3)} | ${(alloc(b) - alloc(a)).toFixed(3)} |`)
  }
  output.push('')
}
fs.writeFileSync(path.join(root, 'comparison.md'), output.join('\n'))
console.log(output.join('\n'))
