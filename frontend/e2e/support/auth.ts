import { expect, type Page } from '@playwright/test'
import { execE2eSql as execE2eSqlRaw } from './e2e-db.mjs'

export const STUDENT_PASSWORD = '123456'

/** 在固定 E2E 库上执行显式数据准备/清理（仅 DML，连接目标与最小权限已核验） */
export function execE2eSql(sql: string, label = 'test fixture') {
  execE2eSqlRaw(sql, label)
}

function formatError(err: unknown): string {
  return err instanceof Error ? err.message : String(err)
}

/**
 * 包裹写操作测试：无论断言成功或失败，finally 都会执行清理；
 * 若清理本身失败，抛出包含清理错误与原始错误的异常，确保问题被报告而非静默吞掉。
 */
export async function runWithCleanup<T>(
  cleanup: () => void | Promise<void>,
  body: () => Promise<T>
): Promise<T> {
  let bodyError: unknown
  try {
    return await body()
  } catch (err) {
    bodyError = err
    throw err
  } finally {
    try {
      await cleanup()
    } catch (cleanupErr) {
      const original = bodyError ? `\n同时原始失败为：${formatError(bodyError)}` : ''
      throw new Error(`E2E 测试数据清理失败（必须修复）：${formatError(cleanupErr)}${original}`)
    }
  }
}

/** 页面文本/日期/文本域输入定位：兼容 Element Plus 把 data-test 透传到内层或留在包裹层 */
export function inputByTestId(page: Page, testId: string) {
  return page
    .locator(
      `input[data-test="${testId}"], textarea[data-test="${testId}"], ` +
        `[data-test="${testId}"] input, [data-test="${testId}"] textarea`
    )
    .first()
}

export async function login(page: Page, username: string, password = STUDENT_PASSWORD) {
  await page.goto('/login')
  await expect(page.getByRole('heading', { name: '学生登录' })).toBeVisible()
  await page.getByPlaceholder('例如 a1').fill(username)
  await page.getByPlaceholder('请输入密码').fill(password)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/\/$/)
  await expect(page.getByTestId('dashboard')).toBeVisible()
}

export async function logout(page: Page) {
  await page.getByRole('button', { name: '退出', exact: true }).click()
  await expect(page).toHaveURL(/\/$/)
  await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible()
}

export async function expectToast(page: Page, text: string) {
  await expect(page.locator('.el-message').filter({ hasText: text }).first()).toBeVisible()
}

export function visibleDialog(page: Page) {
  return page.locator('.el-dialog:visible').last()
}

export function visibleMessageBox(page: Page) {
  return page.locator('.el-message-box:visible').last()
}

export function futureDate(daysAhead = 30): string {
  const d = new Date()
  d.setDate(d.getDate() + daysAhead)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}
