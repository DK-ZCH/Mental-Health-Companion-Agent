import { expect, test } from '@playwright/test'
import {
  execE2eSql,
  expectToast,
  futureDate,
  login,
  runWithCleanup,
  visibleDialog,
  visibleMessageBox
} from './support/auth'

test.describe('预约模块', () => {
  test('预约列表展示既有预约（学生 a1，只读）', async ({ page }) => {
    await login(page, 'a1')
    await page.goto('/me/appointments')

    await expect(page.getByTestId('appointment-count')).toHaveText('共 3 条')
    const table = page.getByTestId('appointment-table')
    await expect(table).toBeVisible()
    await expect(table).toContainText('心理老师姓名2')
    await expect(page.getByTestId('appt-status-3')).toHaveText('同意')
    // 仅待审核（status=1）提供取消入口；已同意记录不显示取消按钮
    await expect(page.getByTestId('appointment-cancel-1')).toBeVisible()
    await expect(page.getByTestId('appointment-cancel-2')).toBeVisible()
    await expect(page.getByTestId('appointment-cancel-3')).toHaveCount(0)
  })

  test('预约创建 → 列表可见 → 取消预览/返回 → 确认取消（学生 a2）', async ({ page }) => {
    // 创建与清理共用同一 date，精确匹配本用例创建的学生/咨询师/日期/时段，不清空 a2 全部预约
    const date = futureDate(30)
    const cleanupOwnAppointment = () =>
      execE2eSql(
        "DELETE FROM counseling_appointment WHERE student_id = 2 AND counselor_id = 2 " +
          `AND appointment_date = '${date}' AND time_slot = 1;`,
        'a2 预约准备/清理'
      )
    cleanupOwnAppointment()

    await runWithCleanup(cleanupOwnAppointment, async () => {
      await login(page, 'a2')

      // 从咨询师详情页进入预约弹窗
      await page.goto('/counselors/2')
      await expect(page.getByTestId('counselor-detail-name')).toHaveText('心理老师姓名2')
      await page.getByTestId('op-appointment').click()

      const dialog = visibleDialog(page)
      await expect(dialog).toContainText('预约心理咨询')
      const dateInput = dialog.getByRole('combobox', { name: '预约日期' })
      await dateInput.click()
      await dateInput.fill(date)
      await dateInput.press('Enter')
      await expect(dateInput).toHaveValue(date)

      await page.getByTestId('slot-1').click()
      await page.getByTestId('booking-submit').click()
      await expectToast(page, '预约已提交，等待老师审核')

      // 列表可见本测试创建的预约（起点已显式准备为空）
      await page.goto('/me/appointments')
      await expect(page.getByTestId('appointment-count')).toHaveText('共 1 条')
      const table = page.getByTestId('appointment-table')
      await expect(table).toContainText('心理老师姓名2')
      await expect(table).toContainText(date)
      await expect(table).toContainText('待审核')

      // 取消预览：确认弹窗包含日期与时段；点击「返回」不删除
      const cancelButton = page.locator('[data-test^="appointment-cancel-"]').first()
      await expect(cancelButton).toBeVisible()
      await cancelButton.click()
      let box = visibleMessageBox(page)
      await expect(box).toContainText('取消预约')
      await expect(box).toContainText(date)
      await expect(box).toContainText('08:00-09:00')
      await box.getByRole('button', { name: '返回', exact: true }).click()
      await expect(page.locator('.el-message-box')).toHaveCount(0)
      await expect(page.getByTestId('appointment-count')).toHaveText('共 1 条')

      // 再次取消并确认：后端物理删除，列表刷新为空
      await cancelButton.click()
      box = visibleMessageBox(page)
      await box.getByRole('button', { name: '确定', exact: true }).click()
      await expectToast(page, '已取消预约')
      await expect(page.getByTestId('appointment-count')).toHaveText('共 0 条')
      await expect(page.getByText('暂无预约')).toBeVisible()
    })
  })
})
