import { expect, test } from '@playwright/test'
import { login } from './support/auth'

test.describe('测评模块（只读，不覆盖答题提交）', () => {
  test('试卷列表：展示启用试卷且不提供答题入口', async ({ page }) => {
    await page.goto('/assessment')

    await expect(page.getByTestId('paper-count')).toHaveText('共 1 份')
    const card = page.locator('[data-test^="paper-card-"]').first()
    await expect(card).toBeVisible()
    await expect(card).toContainText('E2E 测评试卷')
    await expect(card).toContainText('100')
    await expect(card).toContainText('30 分钟')
    await expect(page.getByText('开始答题')).toHaveCount(0)
    await expect(page.getByText('在线答题暂未开放')).toBeVisible()
  })

  test('我的测评记录、记录详情与错题本（学生 a1）', async ({ page }) => {
    await login(page, 'a1')

    await page.goto('/me/records')
    await expect(page.getByTestId('record-count')).toHaveText('共 1 条')
    await expect(page.getByTestId('record-table')).toContainText('1648530233813')
    await expect(page.getByTestId('record-score')).toHaveText('15')

    await page.goto('/me/records/1648530233813')
    await expect(page.getByTestId('record-no')).toHaveText('1648530233813')
    await expect(page.getByTestId('record-score')).toHaveText('15')
    await expect(page.getByTestId('answer-count')).toHaveText('共 5 题')

    await page.goto('/me/wrong-questions')
    await expect(page.getByTestId('wrong-count')).toHaveText('共 3 题')
    await expect(page.getByTestId('wrong-question-content')).toHaveCount(3)
    await expect(page.getByTestId('wrong-question-content').first()).toBeVisible()
  })
})
