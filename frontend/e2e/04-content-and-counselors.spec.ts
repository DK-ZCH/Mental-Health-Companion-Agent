import { expect, test } from '@playwright/test'
import {
  execE2eSql,
  expectToast,
  inputByTestId,
  login,
  runWithCleanup,
  visibleDialog,
  visibleMessageBox
} from './support/auth'

test.describe('知识 / 通知 / 咨询师', () => {
  test('健康知识列表与详情', async ({ page }) => {
    await page.goto('/knowledge')

    await expect(page.getByTestId('knowledge-count')).toHaveText('共 5 条')
    await page.getByTestId('knowledge-item-1').getByRole('link').click()
    await expect(page).toHaveURL(/\/knowledge\/1$/)
    await expect(page.getByTestId('knowledge-detail-title')).toHaveText('健康知识名称1')
    await expect(page.getByTestId('knowledge-detail-content')).toHaveText('健康知识详情1')
  })

  test('通知公告列表与详情', async ({ page }) => {
    await page.goto('/notifications')

    await expect(page.getByTestId('notification-count')).toHaveText('共 5 条')
    await expect(page.getByTestId('notification-table')).toContainText('通知名称1')
    await page.getByTestId('notification-table').getByRole('link', { name: '通知名称1' }).click()
    await expect(page).toHaveURL(/\/notifications\/1$/)
    await expect(page.getByTestId('notification-detail-title')).toHaveText('通知名称1')
    await expect(page.getByTestId('notification-detail-content')).toHaveText('通知详情1')
  })

  test('心理老师列表与详情', async ({ page }) => {
    await page.goto('/counselors')

    await expect(page.getByTestId('counselor-count')).toHaveText('共 3 位')
    await page
      .getByTestId('counselor-item-1')
      .getByRole('link', { name: '心理老师姓名1' })
      .click()
    await expect(page).toHaveURL(/\/counselors\/1$/)
    await expect(page.getByTestId('counselor-detail-name')).toHaveText('心理老师姓名1')
    await expect(page.locator('body')).toContainText('擅长1')
    await expect(page.locator('body')).toContainText('履历1')
  })

  test('咨询师详情：收藏写操作（学生 a3 新增后取消，恢复初始状态）', async ({ page }) => {
    // 显式准备自身数据：清除 a3 对 3 号咨询师可能残留的收藏，保证起点为「未收藏」
    const resetFavorite = () =>
      execE2eSql('DELETE FROM counselor_favorite WHERE student_id = 3 AND counselor_id = 3;', 'a3 收藏准备/清理')
    resetFavorite()

    await runWithCleanup(resetFavorite, async () => {
      await login(page, 'a3')
      await page.goto('/counselors/3')
      await expect(page.getByTestId('counselor-detail-name')).toHaveText('心理老师姓名3')

      const favButton = page.getByTestId('op-favorite')
      await expect(favButton).toHaveText('收藏')
      await favButton.click()
      await expectToast(page, '收藏成功')
      await expect(favButton).toHaveText('已收藏（点击取消）')

      await favButton.click()
      await expectToast(page, '已取消收藏')
      await expect(favButton).toHaveText('收藏')
    })
  })

  test('咨询师详情：提交留言并可在我的留言查看（学生 a2）', async ({ page }) => {
    // 显式准备自身数据：只清理本测试以固定前缀创建的留言，不动种子留言
    const cleanupOwnMessages = () =>
      execE2eSql(
        "DELETE FROM counselor_message WHERE student_id = 2 AND content LIKE 'E2E 留言内容 %';",
        'a2 留言准备/清理'
      )
    cleanupOwnMessages()

    await runWithCleanup(cleanupOwnMessages, async () => {
      await login(page, 'a2')
      await page.goto('/counselors/1')
      await expect(page.getByTestId('counselor-detail-name')).toHaveText('心理老师姓名1')

      await page.getByTestId('op-message').click()
      const dialog = visibleDialog(page)
      await expect(dialog).toContainText('给老师留言')
      const content = `E2E 留言内容 ${Date.now()}`
      await inputByTestId(page, 'detail-message-content').fill(content)
      await page.getByTestId('detail-message-submit').click()
      await expectToast(page, '留言已提交')
      await expect(visibleMessageBox(page)).toHaveCount(0)

      // 仅校验自身创建的留言，不依赖「总条数」这类受其他测试影响的固定值
      await page.goto('/me/messages')
      const table = page.getByTestId('message-table')
      await expect(table.getByText(content, { exact: true })).toHaveCount(1)
    })
  })
})
