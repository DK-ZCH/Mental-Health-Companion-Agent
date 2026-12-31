import { expect, test } from '@playwright/test'
import { login, logout } from './support/auth'

test.describe('登录与首页入口', () => {
  test('访客访问首页：展示公开内容且不进入 Dashboard', async ({ page }) => {
    await page.goto('/')

    await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible()
    await expect(page.getByTestId('dashboard')).toHaveCount(0)
    await expect(page.getByTestId('knowledge-count')).toHaveText('共 5 条')
    await expect(page.getByTestId('notification-count')).toHaveText('共 5 条')
    await expect(page.getByTestId('counselor-count')).toHaveText('共 3 位')
    await expect(page.getByTestId('more-knowledge')).toBeVisible()
    await expect(page.getByTestId('more-notifications')).toBeVisible()
    await expect(page.getByTestId('more-counselors')).toBeVisible()
  })

  test('登录成功：进入 Dashboard 并展示今日概览与最近测评', async ({ page }) => {
    await login(page, 'a1')

    await expect(page.getByTestId('dashboard')).toBeVisible()
    await expect(page.getByTestId('stat-今日测评')).toBeVisible()
    await expect(page.getByTestId('stat-近期预约')).toBeVisible()
    await expect(page.getByTestId('stat-老师已回复')).toBeVisible()
    await expect(page.getByTestId('overview-note')).toHaveText(
      '以上为平台内数据活动概览，不构成心理评估或诊断。'
    )
    await expect(page.getByTestId('record-1648530233813')).toBeVisible()
    await expect(page.getByTestId('ai-box')).toBeVisible()
  })

  test('登录失败：提示错误且不写入登录态', async ({ page }) => {
    await page.goto('/login')
    await page.getByPlaceholder('例如 a1').fill('a1')
    await page.getByPlaceholder('请输入密码').fill('wrong-password')
    await page.getByRole('button', { name: '登录', exact: true }).click()

    await expect(page.getByText('账号或密码不正确')).toBeVisible()
    await expect(page).toHaveURL(/\/login/)
    const token = await page.evaluate(() => localStorage.getItem('mh_token'))
    expect(token).toBeNull()
  })

  test('登出：清除登录态并回到访客首页', async ({ page }) => {
    await login(page, 'a1')
    await logout(page)

    const token = await page.evaluate(() => localStorage.getItem('mh_token'))
    expect(token).toBeNull()
    await expect(page.getByTestId('dashboard')).toHaveCount(0)
    await expect(page.getByTestId('knowledge-count')).toBeVisible()
  })

  test('未登录访问受保护路由：重定向到登录页并保留 redirect', async ({ page }) => {
    await page.goto('/me')

    await expect(page).toHaveURL(/\/login\?redirect=(%2F|\/)me/)
    await expect(page.getByRole('heading', { name: '学生登录' })).toBeVisible()
    await expect(page.getByTestId('me-username')).toHaveCount(0)
  })

  test('API 返回 401：清除登录态并跳转登录页', async ({ page }) => {
    await login(page, 'a1')

    await page.route('**/api/assessmentRecord/list*', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 401, msg: '请先登录' })
      })
    })

    await page.goto('/me/records')
    await expect(page).toHaveURL(/\/login\?redirect=(%2F|\/)me(%2F|\/)records/)
    await expect(page.getByRole('heading', { name: '学生登录' })).toBeVisible()
    const token = await page.evaluate(() => localStorage.getItem('mh_token'))
    expect(token).toBeNull()
  })
})
