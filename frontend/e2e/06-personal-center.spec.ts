import { expect, test } from '@playwright/test'
import {
  execE2eSql,
  expectToast,
  inputByTestId,
  login,
  runWithCleanup,
  visibleMessageBox
} from './support/auth'

test.describe('个人中心', () => {
  test('查看个人信息（学生 a1）', async ({ page }) => {
    await login(page, 'a1')
    await page.goto('/me')

    await expect(page.getByTestId('me-username')).toHaveText('a1')
    await expect(page.getByTestId('me-name')).toHaveText('学生姓名1')
    await expect(page.getByTestId('me-phone')).toHaveText('17703786901')
    await expect(page.getByTestId('me-email')).toHaveText('1@qq.com')
  })

  test('编辑个人信息并持久化（学生 a3）', async ({ page }) => {
    // 显式准备自身数据：将 a3 资料恢复为种子值，测试结束后同样还原，避免污染其他测试
    const restoreProfile = () =>
      execE2eSql(
        "UPDATE student SET name = '学生姓名3', email = '3@qq.com' WHERE id = 3;",
        'a3 资料准备/还原'
      )
    restoreProfile()

    await runWithCleanup(restoreProfile, async () => {
      await login(page, 'a3')
      await page.goto('/me')
      await expect(page.getByTestId('me-username')).toHaveText('a3')

      await page.getByRole('button', { name: '编辑', exact: true }).click()
      const newName = `E2E学生姓名${Date.now() % 100000}`
      const newEmail = 'e2e_student3@example.com'
      await inputByTestId(page, 'edit-name').fill(newName)
      await inputByTestId(page, 'edit-email').fill(newEmail)
      await page.getByTestId('save').click()

      await expectToast(page, '保存成功')
      await expect(page.getByTestId('me-name')).toHaveText(newName)
      await expect(page.getByTestId('me-email')).toHaveText(newEmail)

      // 刷新后仍为更新后的数据
      await page.reload()
      await expect(page.getByTestId('me-name')).toHaveText(newName)
      await expect(page.getByTestId('me-email')).toHaveText(newEmail)
    })
  })

  test('收藏列表与取消收藏写操作（学生 a3）', async ({ page }) => {
    // 显式准备自身数据：将 a3 收藏还原为两条种子收藏，消除对执行顺序的依赖
    const restoreFavorites = () =>
      execE2eSql(
        'DELETE FROM counselor_favorite WHERE student_id = 3;\n' +
          'INSERT INTO counselor_favorite (counselor_id, student_id, favorite_type, favorited_at, created_at) ' +
          'VALUES (2, 3, 1, NOW(), NOW()), (1, 3, 1, NOW(), NOW());',
        'a3 收藏准备/还原'
      )
    restoreFavorites()

    await runWithCleanup(restoreFavorites, async () => {
      await login(page, 'a3')
      await page.goto('/me/favorites')

      await expect(page.getByTestId('favorite-count')).toHaveText('共 2 条')
      await expect(page.locator('[data-test^="favorite-item-"]')).toHaveCount(2)

      await page.locator('[data-test^="favorite-remove-"]').first().click()
      const box = visibleMessageBox(page)
      await expect(box).toContainText('取消收藏')
      await expect(box).toContainText('确定取消收藏该老师吗？')
      await box.getByRole('button', { name: '确定', exact: true }).click()

      await expectToast(page, '已取消收藏')
      await expect(page.getByTestId('favorite-count')).toHaveText('共 1 条')
      await expect(page.locator('[data-test^="favorite-item-"]')).toHaveCount(1)
    })
  })

  test('留言列表：只读展示留言与老师回复（学生 a1）', async ({ page }) => {
    await login(page, 'a1')
    await page.goto('/me/messages')

    await expect(page.getByTestId('message-count')).toHaveText('共 2 条')
    const table = page.getByTestId('message-table')
    await expect(table).toContainText('留言内容2')
    await expect(table).toContainText('回复信息2')
    await expect(table.locator('[data-test^="message-reply-"]')).toHaveCount(2)
    await expect(page.getByTestId('message-new')).toBeVisible()
  })
})
