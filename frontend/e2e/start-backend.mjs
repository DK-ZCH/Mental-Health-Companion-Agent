import { spawn, spawnSync } from 'node:child_process'

let db
try {
  db = await import('./support/e2e-db.mjs')
} catch (err) {
  console.error(`[e2e] 数据库配置被拒绝，后端不会启动：${err.message}`)
  process.exit(1)
}
const { REPO_ROOT, resetE2eDatabase, dbConfig } = db

const backendPort = process.env.E2E_BACKEND_PORT || '18080'

console.log(`[e2e] 重建独立 E2E 数据库：${dbConfig.name}`)
try {
  resetE2eDatabase()
} catch (err) {
  console.error(`[e2e] 数据库初始化被拒绝，后端不会启动：${err.message}`)
  process.exit(1)
}
console.log('[e2e] 数据库初始化完成，启动 Spring Boot ...')

const datasourceUrl =
  `jdbc:mysql://${dbConfig.host}:${dbConfig.port}/${dbConfig.name}` +
  '?useUnicode=true&characterEncoding=utf-8&useJDBCCompliantTimezoneShift=true' +
  '&useLegacyDatetimeCode=false&serverTimezone=GMT%2B8'

const env = {
  ...process.env,
  SPRING_DATASOURCE_URL: datasourceUrl,
  SPRING_DATASOURCE_USERNAME: dbConfig.user,
  SPRING_DATASOURCE_PASSWORD: dbConfig.password,
  SERVER_PORT: backendPort,
  // 仅用于满足 Spring AI 装配（fail-fast）；E2E 所有 /api/agent/chat 请求均在浏览器层 Mock
  DEEPSEEK_API_KEY: process.env.E2E_DEEPSEEK_API_KEY || 'e2e-mock-key'
}

const isWindows = process.platform === 'win32'
const child = spawn(isWindows ? 'mvn.cmd' : 'mvn', ['-q', '-DskipTests', 'spring-boot:run'], {
  cwd: REPO_ROOT,
  env,
  stdio: 'inherit',
  shell: isWindows
})

let stopping = false
function shutdown(signal) {
  if (stopping) return
  stopping = true
  if (!child.pid) process.exit(0)
  if (isWindows) {
    spawnSync('taskkill', ['/pid', String(child.pid), '/T', '/F'], { stdio: 'ignore' })
  } else {
    child.kill('SIGTERM')
  }
  process.exit(0)
}

process.on('SIGTERM', () => shutdown('SIGTERM'))
process.on('SIGINT', () => shutdown('SIGINT'))
child.on('exit', (code) => {
  if (!stopping) process.exit(code ?? 0)
})
child.on('error', (err) => {
  console.error(`[e2e] 启动后端失败：${err.message}`)
  process.exit(1)
})
