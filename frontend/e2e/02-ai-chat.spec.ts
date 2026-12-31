import { expect, test } from '@playwright/test'
import { inputByTestId, login } from './support/auth'

test.describe('AI 对话（Mock /api/agent/chat，不调用真实 DeepSeek）', () => {
  test('发送消息：展示加载状态与 Mock 回答', async ({ page }) => {
    await login(page, 'a1')

    let requestBody: { message?: string } | null = null
    await page.route('**/api/agent/chat', async (route) => {
      requestBody = route.request().postDataJSON() as { message?: string }
      await new Promise((resolve) => setTimeout(resolve, 600))
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          answer: 'MOCK_ANSWER：**今日** 已记录 `1` 条测评',
          conversationId: 101
        })
      })
    })

    const message = '我有几条测评记录？'
    await inputByTestId(page, 'ai-input').fill(message)
    await page.getByTestId('ai-send').click()

    // 请求进行中：按钮展示加载态
    await expect(page.getByTestId('ai-send')).toContainText('正在查询')
    // 用户消息先进入消息流
    await expect(page.getByTestId('ai-transcript')).toContainText(message)

    // Mock 响应返回后展示回答（极简安全渲染：粗体/行内代码）
    await expect(page.getByTestId('ai-transcript')).toContainText('MOCK_ANSWER')
    await expect(page.getByTestId('ai-transcript')).toContainText('今日')
    await expect(page.getByTestId('ai-transcript').locator('strong')).toHaveText('今日')
    await expect(page.getByTestId('ai-transcript').locator('code')).toHaveText('1')
    await expect(page.getByTestId('ai-send')).toContainText('发送')

    expect(requestBody?.message).toBe(message)
  })

  test('AI 请求失败：展示统一错误提示且不展示回答', async ({ page }) => {
    await login(page, 'a1')

    await page.route('**/api/agent/chat', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 500, msg: '上游异常' })
      })
    })

    const message = '这条消息会触发 Mock 失败'
    await inputByTestId(page, 'ai-input').fill(message)
    await page.getByTestId('ai-send').click()

    await expect(page.getByTestId('ai-error')).toBeVisible()
    await expect(page.getByTestId('ai-error')).toContainText('服务暂时不可用，请稍后再试')
    await expect(page.getByTestId('ai-transcript')).toContainText(message)
    await expect(page.getByTestId('ai-transcript')).not.toContainText('AI 助手')
    await expect(page.getByTestId('ai-send')).toContainText('发送')
  })
})
