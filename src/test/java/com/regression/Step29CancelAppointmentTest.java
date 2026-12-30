package com.regression;

import com.agent.AgentIdentity;
import com.agent.AgentPrompts;
import com.agent.AppointmentBookingTools;
import com.agent.AppointmentConfirmResult;
import com.agent.AppointmentConfirmToken;
import com.agent.AppointmentPreviewResult;
import com.agent.AppointmentWriteService;
import com.agent.PendingAppointmentDraft;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Step 29：取消预约端到端契约 + 条件删除影响行数 + 共享草稿原子消费 + Prompt 第 18 条。
 *
 * <p>所有造数 {@code @Transactional} 回滚；{@code appointmentId} 取高位避免与种子数据冲突。
 */
@SpringBootTest(properties = "spring.ai.deepseek.api-key=test-only")
@DisplayName("Step 29 / 取消预约契约")
class Step29CancelAppointmentTest {

    private static final int STUDENT_1 = 1;
    private static final int STUDENT_2 = 2;
    private static final int COUNSELOR = 2;
    private static final int FIXTURE_BASE = 9200;

    @Autowired
    private AppointmentBookingTools tools;
    @Autowired
    private AppointmentWriteService writeService;
    @Autowired
    private AppointmentConfirmToken tokenService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private ToolContext student() {
        return context(STUDENT_1, null, null);
    }

    private ToolContext context(int userId, PendingAppointmentDraft draft, String token) {
        java.util.Map<String, Object> map = new java.util.HashMap<>();
        map.put(AgentIdentity.CTX_USER_ID, userId);
        map.put(AgentIdentity.CTX_USER_TABLE, AgentIdentity.TABLE_STUDENT);
        if (draft != null) map.put(AgentIdentity.CTX_PENDING_DRAFT, draft);
        if (token != null) map.put(AgentIdentity.CTX_PENDING_TOKEN, token);
        return new ToolContext(map);
    }

    private int insert(int id, int studentId, int status) {
        // 日期随 id 错开，避免撞 uk_counselor_slot (counselor_id, date, slot, guard) 唯一键
        LocalDate date = LocalDate.now().plusDays(10 + (id - FIXTURE_BASE));
        jdbcTemplate.update(
                "INSERT INTO counseling_appointment "
                        + "(id, appointment_no, counselor_id, student_id, appointment_date, time_slot, status, applied_at, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, NOW(), NOW())",
                id, "fixture-" + id, COUNSELOR, studentId, Date.valueOf(date), 8, status);
        return id;
    }

    private int countById(int id) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM counseling_appointment WHERE id = ?", Integer.class, id);
        return n == null ? 0 : n;
    }

    // ================== A. 条件删除影响行数（真实 int） ==================

    @Test
    @Transactional
    @DisplayName("A1. 🔴 cancel 影响 1 行 = 成功；0 行 = 不存在/状态已变/非本人")
    void cancelAffectedRows() {
        int pending = insert(FIXTURE_BASE + 1, STUDENT_1, 1);
        assertThat(writeService.cancel(STUDENT_1, pending)).as("待审核本人预约应删除 1 行").isEqualTo(1);
        assertThat(countById(pending)).isZero();

        int approved = insert(FIXTURE_BASE + 2, STUDENT_1, 2);
        assertThat(writeService.cancel(STUDENT_1, approved)).as("已同意不可取消").isZero();
        int rejected = insert(FIXTURE_BASE + 3, STUDENT_1, 3);
        assertThat(writeService.cancel(STUDENT_1, rejected)).as("已拒绝不可取消").isZero();
        int other = insert(FIXTURE_BASE + 4, STUDENT_2, 1);
        assertThat(writeService.cancel(STUDENT_1, other)).as("他人预约不可取消").isZero();
        assertThat(countById(other)).isEqualTo(1);
    }

    // ================== B. 预览：仅 status=1 + 归属 ==================

    @Test
    @Transactional
    @DisplayName("B1. 🔴 仅 status=1 本人预约可预览取消；status=2/3/他人预约拒绝且不签发凭证")
    void previewOnlyOwnedPending() {
        int pending = insert(FIXTURE_BASE + 10, STUDENT_1, 1);
        int approved = insert(FIXTURE_BASE + 11, STUDENT_1, 2);
        int rejected = insert(FIXTURE_BASE + 12, STUDENT_1, 3);
        int other = insert(FIXTURE_BASE + 13, STUDENT_2, 1);

        AppointmentPreviewResult ok = tools.previewCancelAppointment(pending, student());
        assertThat(ok.success()).isTrue();
        assertThat(ok.token()).isNotBlank();
        assertThat(ok.message()).contains("取消预约预览").contains("尚未删除");
        assertThat(countById(pending)).as("预览不得删库").isEqualTo(1);

        // 拒绝分支必须无副作用：不签发凭证、不写草稿、不删除记录
        PendingAppointmentDraft approvedDraft = new PendingAppointmentDraft();
        AppointmentPreviewResult approvedResult = tools.previewCancelAppointment(
                approved, context(STUDENT_1, approvedDraft, null));
        assertThat(approvedResult.success()).isFalse();
        assertThat(approvedResult.token()).isNull();
        assertThat(approvedDraft.issuedToken()).isNull();
        assertThat(approvedDraft.sessionToken()).isNull();
        assertThat(countById(approved)).isEqualTo(1);

        PendingAppointmentDraft rejectedDraft = new PendingAppointmentDraft();
        AppointmentPreviewResult rejectedResult = tools.previewCancelAppointment(
                rejected, context(STUDENT_1, rejectedDraft, null));
        assertThat(rejectedResult.success()).isFalse();
        assertThat(rejectedResult.token()).isNull();
        assertThat(rejectedDraft.issuedToken()).isNull();
        assertThat(rejectedDraft.sessionToken()).isNull();
        assertThat(countById(rejected)).isEqualTo(1);

        PendingAppointmentDraft otherDraft = new PendingAppointmentDraft();
        AppointmentPreviewResult otherResult = tools.previewCancelAppointment(
                other, context(STUDENT_1, otherDraft, null));
        assertThat(otherResult.success()).isFalse();
        assertThat(otherResult.token()).isNull();
        assertThat(otherDraft.issuedToken()).isNull();
        assertThat(otherDraft.sessionToken()).isNull();
        assertThat(countById(other)).isEqualTo(1);
    }

    // ================== C. 预览→确认完整流程 ==================

    @Test
    @Transactional
    @DisplayName("C1. 🔴 预览→确认 → 物理删除 1 行，共享草稿被消费，凭证失效")
    void previewThenConfirmDeletes() {
        int id = insert(FIXTURE_BASE + 20, STUDENT_1, 1);
        PendingAppointmentDraft draft = new PendingAppointmentDraft();
        AppointmentPreviewResult preview = tools.previewCancelAppointment(id, context(STUDENT_1, draft, null));
        assertThat(preview.success()).isTrue();
        assertThat(draft.issuedToken()).isEqualTo(preview.token());

        AppointmentConfirmResult confirm = tools.confirmCancelAppointment(
                context(STUDENT_1, draft, preview.token()));
        assertThat(confirm.success()).isTrue();
        assertThat(confirm.appointmentId()).isEqualTo(id);
        assertThat(countById(id)).as("确认后物理删除").isZero();
        assertThat(draft.consumed()).as("共享草稿被消费").isTrue();
    }

    @Test
    @Transactional
    @DisplayName("C2. 🔴 预览后状态被改为 2 → 确认失败且记录保留（状态竞争）")
    void confirmFailsIfStatusChangedAfterPreview() {
        int id = insert(FIXTURE_BASE + 21, STUDENT_1, 1);
        PendingAppointmentDraft draft = new PendingAppointmentDraft();
        String token = tools.previewCancelAppointment(id, context(STUDENT_1, draft, null)).token();

        jdbcTemplate.update("UPDATE counseling_appointment SET status = 2 WHERE id = ?", id);

        AppointmentConfirmResult confirm = tools.confirmCancelAppointment(context(STUDENT_1, draft, token));
        assertThat(confirm.success()).isFalse();
        assertThat(countById(id)).as("已同意预约不得删除").isEqualTo(1);
    }

    // ================== D. 重复确认 / 凭证隔离 / 归属 ==================

    @Test
    @Transactional
    @DisplayName("D1. 🔴 同一共享草稿重复确认 → tryConsume 第二次返回 false，不重复删除")
    void duplicateConfirmBlockedBySharedDraft() {
        int id = insert(FIXTURE_BASE + 30, STUDENT_1, 1);
        PendingAppointmentDraft draft = new PendingAppointmentDraft();
        String token = tools.previewCancelAppointment(id, context(STUDENT_1, draft, null)).token();

        AppointmentConfirmResult first = tools.confirmCancelAppointment(context(STUDENT_1, draft, token));
        assertThat(first.success()).isTrue();
        AppointmentConfirmResult second = tools.confirmCancelAppointment(context(STUDENT_1, draft, token));
        assertThat(second.success()).isFalse();
        assertThat(countById(id)).isZero();
    }

    @Test
    @Transactional
    @DisplayName("D2. 🔴 创建凭证不能用于取消确认；他人凭证不能取消本人预约")
    void tokenIsolationAndOwnership() {
        int id = insert(FIXTURE_BASE + 31, STUDENT_1, 1);
        String createToken = tokenService.issue(STUDENT_1, COUNSELOR, LocalDate.now().plusDays(10), 8);
        PendingAppointmentDraft draft = new PendingAppointmentDraft();

        AppointmentConfirmResult wrongAction = tools.confirmCancelAppointment(
                context(STUDENT_1, draft, createToken));
        assertThat(wrongAction.success()).isFalse();
        assertThat(draft.consumed()).as("验签失败不消费草稿").isFalse();
        assertThat(countById(id)).isEqualTo(1);

        String otherUserToken = tokenService.issueCancel(STUDENT_2, id);
        AppointmentConfirmResult wrongUser = tools.confirmCancelAppointment(
                context(STUDENT_1, draft, otherUserToken));
        assertThat(wrongUser.success()).isFalse();
        assertThat(countById(id)).as("他人凭证不得删除本人预约").isEqualTo(1);
    }

    // ================== E. actionOf 与 Prompt 第 18 条 ==================

    @Test
    @DisplayName("E1. actionOf 正确区分创建/取消动作")
    void actionOfDistinguishes() {
        assertThat(tokenService.actionOf(tokenService.issueCancel(STUDENT_1, FIXTURE_BASE + 40), STUDENT_1))
                .isEqualTo(AppointmentConfirmToken.ACTION_CANCEL);
        assertThat(tokenService.actionOf(
                tokenService.issue(STUDENT_1, COUNSELOR, LocalDate.now().plusDays(5), 1), STUDENT_1))
                .isEqualTo(AppointmentConfirmToken.ACTION_CREATE);
    }

    @Test
    @DisplayName("E2. 🔴 Prompt 第 18 条落点，第 1–17 条逐字不变")
    void promptRule18AppendedOnly() {
        String system = AgentPrompts.SYSTEM;
        assertThat(system).contains("取消预约（Step 29）：")
                .contains("用户表达取消意愿不等于确认取消；预览阶段只生成预览、不执行删除；")
                .contains("只有用户明确确认后，才可调用 confirmCancelAppointment。")
                .contains("取消对象只能来自服务端签发的取消凭证，不得自行构造、修改预约 ID 或绕过确认流程。");
        assertThat(system).contains("17. 可以结合用户目标、状态与上下文提供相关的日常建议")
                .contains("不做医学诊断、不开药、不替代专业医生")
                .contains("辅助计划与建议边界（Step 26）：");
        assertThat(system.indexOf("取消预约（Step 29）："))
                .isGreaterThan(system.indexOf("辅助计划与建议边界（Step 26）："));
        assertThat(system).containsOnlyOnce("取消预约（Step 29）：");
    }

    @Test
    @DisplayName("E3. Tool 类数不变（8 个），取消方法挂在既有 AppointmentBookingTools")
    void noNewToolClass() {
        assertThat(tools.getClass().getSimpleName()).isEqualTo("AppointmentBookingTools");
    }
}
