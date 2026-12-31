import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { test } from 'node:test'

// 哨兵 mysql 路径：若 execMysql 被调用，会因 ENOENT 被包装成「E2E 数据库初始化失败」
const BASE_ENV = {
  ...process.env,
  E2E_DB_PASSWORD: 'sentinel-not-a-real-password',
  // 若 execMysql 被调用，execFileSync 会报 ENOENT 并被包装成「E2E 数据库初始化失败」
  E2E_MYSQL_BIN: '__e2e_mysql_sentinel_must_not_be_invoked__'
}

process.env.E2E_DB_PASSWORD = BASE_ENV.E2E_DB_PASSWORD
const { validateDmlStatements } = await import('../e2e/support/e2e-db.mjs')

/** 在独立子进程中调用 execE2eSql，返回捕获的异常信息（无异常则返回 null） */
function probeExecE2eSql(sql, envOverrides = {}) {
  const code = `
    import { execE2eSql } from './e2e/support/e2e-db.mjs'
    try {
      execE2eSql(${JSON.stringify(sql)}, 'safety-test')
      console.log('UNEXPECTED_OK')
    } catch (err) {
      console.log('THROWN:' + (err && err.message ? err.message : String(err)))
    }
  `
  const out = execFileSync(process.execPath, ['--input-type=module', '-e', code], {
    cwd: process.cwd(),
    env: { ...BASE_ENV, ...envOverrides },
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe']
  })
  return out.trim()
}

/** 断言：拒绝发生在 execMysql 之前（未出现连接/执行失败的包装信息） */
function assertRejectedBeforeDb(output, reasonFragment) {
  assert.ok(output.startsWith('THROWN:'), `应抛出异常而非执行成功：${output}`)
  assert.ok(
    output.includes(reasonFragment),
    `异常应包含校验原因「${reasonFragment}」：${output}`
  )
  assert.ok(
    !output.includes('E2E 数据库初始化失败') && !output.includes('ENOENT'),
    `execMysql 不应被调用（否则会出现初始化失败/ENOENT）：${output}`
  )
}

test('DML 白名单：拒绝 CALL / SET / LOAD DATA / DDL 等非 DML 语句，且不连接数据库', () => {
  const cases = [
    ['CALL some_proc();', '仅允许 SELECT / INSERT / UPDATE / DELETE'],
    ['SET @x = 1;', '仅允许 SELECT / INSERT / UPDATE / DELETE'],
    ["LOAD DATA INFILE '/tmp/x' INTO TABLE student;", '仅允许 SELECT / INSERT / UPDATE / DELETE'],
    ['DROP DATABASE mental_health_companion_agent_e2e;', '仅允许 SELECT / INSERT / UPDATE / DELETE'],
    ['ALTER TABLE student ADD COLUMN x INT;', '仅允许 SELECT / INSERT / UPDATE / DELETE'],
    ['DELETE FROM student WHERE id = 1; DROP DATABASE other_db;', '仅允许 SELECT / INSERT / UPDATE / DELETE'],
    ['-- comment\nDROP DATABASE other_db;', '仅允许 SELECT / INSERT / UPDATE / DELETE'],
    ['# comment\nCALL p();', '仅允许 SELECT / INSERT / UPDATE / DELETE'],
    ['/* comment */ ALTER TABLE student ADD COLUMN x INT;', '仅允许 SELECT / INSERT / UPDATE / DELETE']
  ]
  for (const [sql, reason] of cases) {
    assertRejectedBeforeDb(probeExecE2eSql(sql), reason)
  }
})

test('DML 白名单：拒绝 INTO OUTFILE / INTO DUMPFILE / LOAD_FILE 与 MySQL 可执行注释', () => {
  const cases = [
    ["SELECT * FROM student INTO OUTFILE '/tmp/x';", '包含禁止用法'],
    ["SELECT * FROM student INTO DUMPFILE '/tmp/x';", '包含禁止用法'],
    ["SELECT LOAD_FILE('/etc/passwd');", '包含禁止用法'],
    ['/*! DROP DATABASE other_db */;', '可执行注释']
  ]
  for (const [sql, reason] of cases) {
    assertRejectedBeforeDb(probeExecE2eSql(sql), reason)
  }
})

test('SQL 分割器：正确识别引号内分号、转义与注释，逐语句校验', () => {
  const allowed = [
    "INSERT INTO student (name) VALUES ('a; DROP DATABASE other_db;');",
    "UPDATE student SET name = 'it''s ok; still one' WHERE id = 3;",
    'SELECT id FROM student -- trailing comment; with semicolon\nWHERE id = 3;',
    "DELETE FROM student WHERE name = \"a;b\"; # end comment\nSELECT 1;"
  ]
  for (const sql of allowed) {
    const statements = validateDmlStatements(sql, 'splitter-test')
    assert.ok(statements.length >= 1, `应解析出可执行语句：${sql}`)
    for (const stmt of statements) {
      assert.match(stmt, /^(SELECT|INSERT|UPDATE|DELETE)\b/i, `语句应以允许的关键字开头：${stmt}`)
    }
  }
  assert.equal(validateDmlStatements("SELECT 'x;y' AS a;", 'splitter-test').length, 1)
})

test('密码：默认仅用于 E2E 专用账号，且可由 E2E_DB_PASSWORD 覆盖', () => {
  const code = `
    import('./e2e/support/e2e-db.mjs').then(({ dbConfig }) => {
      console.log('PWD:' + dbConfig.password)
    })
  `
  const envWithoutPassword = { ...BASE_ENV }
  delete envWithoutPassword.E2E_DB_PASSWORD
  const defaultOut = execFileSync(process.execPath, ['--input-type=module', '-e', code], {
    cwd: process.cwd(),
    env: envWithoutPassword,
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe']
  }).trim()
  assert.equal(defaultOut, 'PWD:mh_e2e_test_only')

  const overrideOut = execFileSync(process.execPath, ['--input-type=module', '-e', code], {
    cwd: process.cwd(),
    env: { ...BASE_ENV, E2E_DB_PASSWORD: 'custom-local-e2e-pwd' },
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe']
  }).trim()
  assert.equal(overrideOut, 'PWD:custom-local-e2e-pwd')
})
