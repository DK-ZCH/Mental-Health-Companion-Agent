import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))

/** 仓库根目录（frontend/e2e/support -> ../../..） */
export const REPO_ROOT = path.resolve(here, '../../..')

/** E2E 专用库名固定，禁止通过环境变量改写，防止误指向开发/生产库 */
export const E2E_DB_NAME = 'mental_health_companion_agent_e2e'

if (process.env.E2E_DB_NAME !== undefined) {
  throw new Error(
    `E2E 数据库名固定为 ${E2E_DB_NAME}，禁止通过 E2E_DB_NAME 覆盖（当前值：${process.env.E2E_DB_NAME}）`
  )
}

const ALLOWED_HOSTS = new Set(['127.0.0.1', 'localhost', '::1'])
const FORBIDDEN_USERS = new Set(['root', 'mysql', 'mysqladmin', 'admin', 'sa'])

const host = process.env.E2E_DB_HOST || '127.0.0.1'
if (!ALLOWED_HOSTS.has(host)) {
  throw new Error(
    `E2E 数据库仅允许连接本机回环地址（127.0.0.1 / localhost / ::1），拒绝远程主机：${host}`
  )
}

const rawPort = process.env.E2E_DB_PORT || '3306'
if (!/^\d+$/.test(rawPort) || Number(rawPort) < 1 || Number(rawPort) > 65535) {
  throw new Error(`E2E_DB_PORT 必须是 1-65535 的整数，当前值非法：${rawPort}`)
}
const port = Number(rawPort)

const user = process.env.E2E_DB_USER || 'mh_e2e'
if (!/^[a-zA-Z0-9_]+$/.test(user) || FORBIDDEN_USERS.has(user.toLowerCase())) {
  throw new Error(
    `E2E 数据库必须使用最小权限专用账号，拒绝高权限或非法用户名：${user}`
  )
}

// 仅用于独立 E2E 测试账号 mh_e2e；可用 E2E_DB_PASSWORD 覆盖，不得复用开发/生产库真实密码
const password = process.env.E2E_DB_PASSWORD ?? 'mh_e2e_test_only'

export const dbConfig = {
  host,
  port,
  user,
  password,
  name: E2E_DB_NAME
}

function execMysql(sql, label) {
  const mysqlBin = process.env.E2E_MYSQL_BIN || 'mysql'
  // 不显式指定数据库，避免预检阶段就落到任何业务库上
  const args = [
    '--default-character-set=utf8mb4',
    '-h',
    dbConfig.host,
    '-P',
    String(dbConfig.port),
    '-u',
    dbConfig.user,
    '--batch',
    '--raw'
  ]
  try {
    return execFileSync(mysqlBin, args, {
      input: sql,
      encoding: 'utf8',
      env: { ...process.env, MYSQL_PWD: dbConfig.password },
      stdio: ['pipe', 'pipe', 'pipe'],
      maxBuffer: 64 * 1024 * 1024
    })
  } catch (err) {
    const detail = (err && (err.stderr || err.message)) || String(err)
    throw new Error(`E2E 数据库初始化失败（${label}）：${detail}`)
  }
}

/**
 * 写入前核验实际连接目标与账号权限：
 *   1. 服务器端口与配置一致，CURRENT_USER() 用户与账号匹配且来源为回环地址
 *   2. 除 USAGE 外不允许任何 ON *.* 全局权限
 *   3. 只允许存在 E2E 专用库上的授权，且具备重建所需的 CREATE / DROP
 * 任一项不满足立即抛错，绝不执行任何 DROP / CREATE。
 */
let targetVerified = false

function verifyTargetAndPrivileges() {
  if (targetVerified) return
  const targetOut = execMysql(
    'SELECT @@hostname AS e2e_hostname, @@port AS e2e_port, CURRENT_USER() AS e2e_current_user;',
    '目标实例预检'
  )
  const targetLines = targetOut.trim().split(/\r?\n/)
  if (targetLines.length < 2) {
    throw new Error(`E2E 目标实例预检返回为空：${targetOut}`)
  }
  const [serverHostname, serverPortStr, currentUser] = targetLines[1].split('\t')
  if (!serverPortStr || Number(serverPortStr) !== dbConfig.port) {
    throw new Error(
      `E2E 目标端口不匹配：配置 ${dbConfig.port}，实际 ${serverPortStr}，终止初始化`
    )
  }
  // mysql --batch --raw 下 CURRENT_USER() 形如 mh_e2e@127.0.0.1（部分版本带单引号）
  const userMatch = /^'?([^'@]+)'?@'?([^'@]+)'?$/.exec((currentUser || '').trim())
  if (!userMatch) {
    throw new Error(`无法解析 CURRENT_USER()：${currentUser}，终止初始化`)
  }
  const [, connectedUser, connectedHost] = userMatch
  if (connectedUser !== dbConfig.user) {
    throw new Error(
      `E2E 目标账号不匹配：配置 ${dbConfig.user}，实际 ${connectedUser}，终止初始化`
    )
  }
  if (!ALLOWED_HOSTS.has(connectedHost)) {
    throw new Error(
      `E2E 连接来源非本机回环地址：${currentUser}，终止初始化`
    )
  }

  const grantsOut = execMysql('SHOW GRANTS FOR CURRENT_USER();', '权限预检')
  const grantLines = grantsOut
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => /^GRANT\s+/i.test(line))

  let hasE2eGrant = false
  for (const line of grantLines) {
    const m = /^GRANT\s+(.+?)\s+ON\s+(.+?)\s+TO\s+/i.exec(line)
    if (!m) {
      throw new Error(`无法解析授权信息：${line}，终止初始化`)
    }
    const privileges = m[1]
      .split(',')
      .map((p) => p.trim().toUpperCase())
      .filter(Boolean)
    const target = m[2].replaceAll('`', '')

    if (target === '*.*') {
      if (!(privileges.length === 1 && privileges[0] === 'USAGE')) {
        throw new Error(
          `E2E 账号存在全局权限（${privileges.join(', ')} ON *.*），违反最小权限要求，终止初始化`
        )
      }
      continue
    }
    if (target !== `${E2E_DB_NAME}.*`) {
      throw new Error(
        `E2E 账号存在非目标库授权（${line}），终止初始化`
      )
    }
    hasE2eGrant = true
    if (!privileges.includes('CREATE') || !privileges.includes('DROP')) {
      throw new Error(
        `E2E 账号缺少重建目标库所需的 CREATE / DROP 权限（${privileges.join(', ')}），终止初始化`
      )
    }
  }
  if (!hasE2eGrant) {
    throw new Error(
      `E2E 账号未被授予 ${E2E_DB_NAME}.* 上的权限，终止初始化`
    )
  }

  console.log(
    `[e2e-db] 目标实例：hostname=${serverHostname}, port=${serverPortStr}, CURRENT_USER()=${currentUser}`
  )
  console.log(`[e2e-db] 目标数据库：${E2E_DB_NAME}（最小权限校验通过）`)
  targetVerified = true
}

/** 去掉 SQL 行注释与块注释，避免注释中的示例语句干扰目标库校验 */
function stripSqlComments(sql) {
  return sql
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/--[^\r\n]*/g, ' ')
}

/**
 * 静态校验待执行 SQL 中所有 DROP DATABASE / CREATE DATABASE / USE 的目标库名，
 * 确保除固定 E2E 库外不会改写任何其他数据库。
 */
function validateSqlTargets(sql, label) {
  const targetRe = /\b(DROP\s+DATABASE(?:\s+IF\s+EXISTS)?|CREATE\s+DATABASE|USE)\s+`?([a-zA-Z0-9_]+)`?/gi
  let found = 0
  for (const m of sql.matchAll(targetRe)) {
    found += 1
    const [, verb, dbName] = m
    if (dbName !== E2E_DB_NAME) {
      throw new Error(
        `${label} 中发现非目标库语句（${verb} ${dbName}），仅允许操作 ${E2E_DB_NAME}，终止初始化`
      )
    }
  }
  if (found === 0) {
    throw new Error(`${label} 未包含目标库声明，拒绝执行，终止初始化`)
  }
}

/**
 * 重建独立 E2E 数据库（仅操作固定库名 mental_health_companion_agent_e2e）。
 *
 * 步骤：
 *   0. 核验实际连接目标实例与最小权限账号，打印目标实例与库名
 *   1. 读取生产基线 SQL，仅把数据库名替换为 E2E 库名后导入（等价于全新初始化）
 *   2. 追加基线 SQL 尚未包含的最新结构、BCrypt 测试账号密码与 E2E 只读试卷夹具
 *   3. 每段 SQL 执行前静态校验目标库名，任一步失败立即抛错，阻止后端启动
 */
export function resetE2eDatabase() {
  verifyTargetAndPrivileges()

  const baselinePath = path.join(REPO_ROOT, 'src/main/resources/mental_health_companion_agent.sql')
  const baseline = readFileSync(baselinePath, 'utf8')
  const transformed = stripSqlComments(
    baseline.replaceAll('`mental_health_companion_agent`', `\`${E2E_DB_NAME}\``)
  )
  validateSqlTargets(transformed, 'baseline schema')
  execMysql(transformed, 'baseline schema')

  const extraPath = path.join(here, '../sql/e2e-extra.sql')
  const extra = readFileSync(extraPath, 'utf8')
  const extraSql = stripSqlComments(`USE \`${E2E_DB_NAME}\`;\n${extra}`)
  validateSqlTargets(extraSql, 'extra schema and fixtures')
  execMysql(extraSql, 'extra schema and fixtures')
}

/**
 * 将 SQL 拆分为逐条可执行语句，正确处理引号内的分号与各类注释：
 *   - 单引号 / 双引号 / 反引号中的分号视为字符串内容
 *   - '' / "" / `` 双写转义，以及单/双引号内的反斜杠转义
 *   - -- （后接空白/行尾）、# 行注释，以及斜杠星号块注释
 *   - MySQL 可执行注释（斜杠星号加叹号）会改变实际执行语义，直接拒绝而非剥离
 */
function splitSqlStatements(sql) {
  const statements = []
  let buf = ''
  let state = 'normal' // normal | single | double | backtick | lineComment | blockComment

  for (let i = 0; i < sql.length; i++) {
    const ch = sql[i]
    const next = sql[i + 1]

    if (state === 'lineComment') {
      if (ch === '\n') {
        state = 'normal'
        buf += ' '
      }
      continue
    }
    if (state === 'blockComment') {
      if (ch === '*' && next === '/') {
        state = 'normal'
        i++
        buf += ' '
      }
      continue
    }
    if (state === 'single' || state === 'double' || state === 'backtick') {
      const quote = state === 'single' ? "'" : state === 'double' ? '"' : '`'
      if (ch === '\\' && state !== 'backtick' && next !== undefined) {
        buf += ch + next
        i++
        continue
      }
      if (ch === quote) {
        if (next === quote) {
          buf += ch + next
          i++
          continue
        }
        state = 'normal'
      }
      buf += ch
      continue
    }

    // state === 'normal'
    if (ch === '/' && next === '*') {
      if (sql[i + 2] === '!') {
        throw new Error('E2E 测试数据操作禁止 MySQL 可执行注释 /*! ... */，拒绝执行')
      }
      state = 'blockComment'
      i++
      buf += ' '
      continue
    }
    if (ch === '-' && next === '-' && (i + 2 >= sql.length || /\s/.test(sql[i + 2]))) {
      state = 'lineComment'
      i++
      buf += ' '
      continue
    }
    if (ch === '#') {
      state = 'lineComment'
      buf += ' '
      continue
    }
    if (ch === "'") {
      state = 'single'
      buf += ch
      continue
    }
    if (ch === '"') {
      state = 'double'
      buf += ch
      continue
    }
    if (ch === '`') {
      state = 'backtick'
      buf += ch
      continue
    }
    if (ch === ';') {
      const stmt = buf.trim()
      if (stmt) statements.push(stmt)
      buf = ''
      continue
    }
    buf += ch
  }

  if (state === 'blockComment') {
    throw new Error('E2E 测试数据操作存在未闭合的块注释，拒绝执行')
  }
  if (state === 'single' || state === 'double' || state === 'backtick') {
    throw new Error('E2E 测试数据操作存在未闭合的引号，拒绝执行')
  }
  const last = buf.trim()
  if (last) statements.push(last)
  return statements
}

const ALLOWED_DML_KEYWORDS = new Set(['SELECT', 'INSERT', 'UPDATE', 'DELETE'])
const FORBIDDEN_DML_PATTERNS = [
  /\bINTO\s+OUTFILE\b/i,
  /\bINTO\s+DUMPFILE\b/i,
  /\bLOAD_FILE\s*\(/i,
  /\bLOAD\s+DATA\b/i,
  /\bCALL\b/i
]

/**
 * 纯校验：逐语句白名单，仅允许 SELECT / INSERT / UPDATE / DELETE；
 * 不触碰数据库，任何拒绝都发生在 execMysql 之前。
 */
export function validateDmlStatements(sql, label = 'test fixture') {
  const statements = splitSqlStatements(sql)
  if (statements.length === 0) {
    throw new Error(`E2E 测试数据操作为空，拒绝执行：${label}`)
  }
  for (const stmt of statements) {
    const match = /^([a-zA-Z]+)/.exec(stmt)
    const keyword = match ? match[1].toUpperCase() : ''
    if (!ALLOWED_DML_KEYWORDS.has(keyword)) {
      throw new Error(
        `E2E 测试数据仅允许 SELECT / INSERT / UPDATE / DELETE，拒绝语句（${label}）：${stmt.slice(0, 120)}`
      )
    }
    for (const pattern of FORBIDDEN_DML_PATTERNS) {
      if (pattern.test(stmt)) {
        throw new Error(`E2E 测试数据包含禁止用法（${label}）：${stmt.slice(0, 120)}`)
      }
    }
  }
  return statements
}

/**
 * 供单个测试显式准备/清理自身数据使用：仅允许对固定 E2E 库的 DML 操作，
 * 禁止 CALL / LOAD DATA / INTO OUTFILE / DDL 等；执行前核验连接目标与最小权限。
 * 数据校验（validateDmlStatements）先于任何数据库连接与 execMysql 调用。
 */
export function execE2eSql(sql, label = 'test fixture') {
  validateDmlStatements(sql, label)
  verifyTargetAndPrivileges()
  const fullSql = `USE \`${E2E_DB_NAME}\`;\n${sql}`
  validateSqlTargets(fullSql, label)
  return execMysql(fullSql, label)
}
