package com.agent;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.entity.CounselingAppointmentEntity;
import com.entity.CounselorEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.service.CounselorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.Date;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Step 31 / {@link AppointmentBookingTools} 的 Mockito 纯单元测试。
 *
 * <p>使用真实 {@link AppointmentConfirmToken} 与 {@link PendingAppointmentDraft} 验证凭证与草稿状态机；
 * 只在 Service / 数据库边界使用 Mockito，不启动 Spring、不连 DB。
 */
@SuppressWarnings({"unchecked", "rawtypes"})
@DisplayName("Step 31 / AppointmentBookingTools Mockito 单元测试")
class Step31AppointmentBookingToolsMockitoTest {

    private static final int USER_ID = 7;
    private static final int COUNSELOR_ID = 2;
    private static final int OTHER_USER_ID = 8;

    private AppointmentWriteService writeService;
    private AppointmentConfirmToken tokenService;
    private AppointmentConfirmToken expiredTokenService;
    private CounselorService counselorService;
    private AgentDictLabels labels;
    private BaseMapper counselorMapper;
    private AppointmentBookingTools tools;

    @BeforeEach
    void setUp() {
        writeService = mock(AppointmentWriteService.class);
        counselorService = mock(CounselorService.class);
        labels = mock(AgentDictLabels.class);
        counselorMapper = Step31MockitoSupport.mockMapper(CounselorEntity.class);
        Step31MockitoSupport.stubLambdaQuery(counselorService, counselorMapper);

        tokenService = new AppointmentConfirmToken("step31-test-secret", new ObjectMapper(), 300);
        expiredTokenService = new AppointmentConfirmToken("step31-test-secret", new ObjectMapper(), 0);
        tools = new AppointmentBookingTools(writeService, tokenService, counselorService, labels);

        when(labels.label(anyString(), any())).thenAnswer(invocation -> {
            Object code = invocation.getArgument(1);
            if (code == null) {
                return null;
            }
            return Integer.valueOf(3).equals(code) ? "10:00-11:00" : "08:00-09:00";
        });
    }

    // ================== 夹具 ==================

    private static ToolContext student(int userId) {
        return bookingCtx(userId, AgentIdentity.TABLE_STUDENT, null, null);
    }

    private static ToolContext bookingCtx(int userId, String userTable, PendingAppointmentDraft draft, String token) {
        Map<String, Object> context = new HashMap<>();
        context.put(AgentIdentity.CTX_USER_ID, userId);
        context.put(AgentIdentity.CTX_USER_TABLE, userTable);
        if (draft != null) {
            context.put(AgentIdentity.CTX_PENDING_DRAFT, draft);
        }
        if (token != null) {
            context.put(AgentIdentity.CTX_PENDING_TOKEN, token);
        }
        return new ToolContext(context);
    }

    private void stubCounselor(CounselorEntity<Object> counselor) {
        when(counselorMapper.selectOne(any(Wrapper.class))).thenReturn(counselor);
    }

    private static CounselorEntity<Object> counselor(int id, String name, String expertise) {
        CounselorEntity<Object> c = new CounselorEntity<>();
        c.setId(id);
        c.setName(name);
        c.setExpertise(expertise);
        return c;
    }

    private static CounselingAppointmentEntity<Object> pendingAppointment(int id, int studentId,
                                                                          int counselorId, LocalDate date,
                                                                          int slot) {
        CounselingAppointmentEntity<Object> e = new CounselingAppointmentEntity<>();
        e.setId(id);
        e.setStudentId(studentId);
        e.setCounselorId(counselorId);
        e.setAppointmentDate(Date.valueOf(date));
        e.setTimeSlot(slot);
        e.setStatus(1);
        return e;
    }

    private static void assertIdentityDenied(Runnable action, String message) {
        assertThatThrownBy(action::run)
                .isInstanceOf(AgentIdentityDeniedException.class)
                .hasMessage(message);
    }

    private void assertCounselorQueryUsesWhitelist() {
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(counselorMapper).selectOne(captor.capture());
        LambdaQueryWrapper<?> wrapper = Step31MockitoSupport.captureQuery(captor.getValue());
        Step31MockitoSupport.assertFiltersBy(wrapper, "id", COUNSELOR_ID);
        assertThat(wrapper.getSqlSelect())
                .contains("name", "expertise")
                .doesNotContain("password", "phone", "email", "username", "avatar_url");
    }

    // ================== previewAppointment ==================

    @Test
    @DisplayName("previewAppointment【正常】生成预览、签发凭证并写入草稿，不写库")
    void previewAppointment_normal() {
        LocalDate date = LocalDate.now().plusDays(1);
        stubCounselor(counselor(COUNSELOR_ID, "李老师", "情绪调节"));
        when(writeService.existsActiveSlot(COUNSELOR_ID, date, 3)).thenReturn(false);
        PendingAppointmentDraft draft = new PendingAppointmentDraft();

        AppointmentPreviewResult result = tools.previewAppointment(
                COUNSELOR_ID, date.toString(), 3, bookingCtx(USER_ID, "student", draft, null));

        assertThat(result.success()).isTrue();
        assertThat(result.token()).isNotBlank();
        assertThat(result.expiresInSeconds()).isEqualTo(300);
        assertThat(result.message())
                .contains("预约预览（尚未提交）", "李老师", "情绪调节", date.toString(), "10:00-11:00", "待老师审核");
        assertThat(draft.issuedToken()).isEqualTo(result.token());
        assertThat(draft.sessionToken()).isEqualTo(result.token());
        verify(writeService).existsActiveSlot(COUNSELOR_ID, date, 3);
        verify(writeService, never()).create(anyInt(), anyInt(), any(LocalDate.class), anyInt());
        assertCounselorQueryUsesWhitelist();
    }

    @Test
    @DisplayName("previewAppointment【参数错误】缺失/格式/边界参数均返回失败，不触达 Service 且不签发凭证")
    void previewAppointment_paramErrors() {
        LocalDate today = LocalDate.now();
        PendingAppointmentDraft draft = new PendingAppointmentDraft();
        ToolContext context = bookingCtx(USER_ID, "student", draft, null);

        assertThat(tools.previewAppointment(null, today.toString(), 3, context).message())
                .contains("缺少咨询师信息");
        assertThat(tools.previewAppointment(COUNSELOR_ID, null, 3, context).message())
                .contains("缺少预约日期");
        assertThat(tools.previewAppointment(COUNSELOR_ID, "   ", 3, context).message())
                .contains("缺少预约日期");
        assertThat(tools.previewAppointment(COUNSELOR_ID, "2026/12/30", 3, context).message())
                .contains("日期格式不正确，应为 yyyy-MM-dd");
        assertThat(tools.previewAppointment(COUNSELOR_ID, today.minusDays(1).toString(), 3, context).message())
                .contains("不能预约过去的日期，请选择今天或之后的日期");
        assertThat(tools.previewAppointment(COUNSELOR_ID, today.plusDays(31).toString(), 3, context).message())
                .contains("只能预约今天起 30 天内的时段");
        assertThat(tools.previewAppointment(COUNSELOR_ID, today.toString(), null, context).message())
                .contains("缺少预约时段");
        assertThat(tools.previewAppointment(COUNSELOR_ID, today.toString(), 0, context).message())
                .contains("预约时段不合法（应为 1-8）");
        assertThat(tools.previewAppointment(COUNSELOR_ID, today.toString(), 9, context).message())
                .contains("预约时段不合法（应为 1-8）");

        assertThat(draft.issuedToken()).isNull();
        assertThat(draft.sessionToken()).isNull();
        verifyNoInteractions(writeService, counselorService, counselorMapper);
    }

    @Test
    @DisplayName("previewAppointment【用户越权】非学生域与非法身份上下文抛异常且不触达数据层")
    void previewAppointment_unauthorized() {
        LocalDate date = LocalDate.now().plusDays(1);
        assertIdentityDenied(() -> tools.previewAppointment(COUNSELOR_ID, date.toString(), 3,
                        bookingCtx(USER_ID, "counselor", null, null)),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> tools.previewAppointment(COUNSELOR_ID, date.toString(), 3,
                        bookingCtx(USER_ID, "admin_user", null, null)),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> tools.previewAppointment(COUNSELOR_ID, date.toString(), 3, null),
                "agent identity context invalid");
        assertIdentityDenied(() -> tools.previewAppointment(COUNSELOR_ID, date.toString(), 3,
                        new ToolContext(Map.of())),
                "agent identity context invalid");
        assertIdentityDenied(() -> tools.previewAppointment(COUNSELOR_ID, date.toString(), 3,
                        new ToolContext(Map.of(AgentIdentity.CTX_USER_ID, "7",
                                AgentIdentity.CTX_USER_TABLE, "student"))),
                "agent identity context invalid");
        verifyNoInteractions(writeService, counselorService, counselorMapper);
    }

    @Test
    @DisplayName("previewAppointment【数据不存在/状态冲突】咨询师不存在或时段已占用时失败且不签发凭证")
    void previewAppointment_notExistOrOccupied() {
        LocalDate date = LocalDate.now().plusDays(1);
        PendingAppointmentDraft missingDraft = new PendingAppointmentDraft();
        stubCounselor(null);

        AppointmentPreviewResult missing = tools.previewAppointment(
                COUNSELOR_ID, date.toString(), 3, bookingCtx(USER_ID, "student", missingDraft, null));

        assertThat(missing.success()).isFalse();
        assertThat(missing.message()).contains("未找到该咨询师，请先从可咨询教师名录中选择");
        assertThat(missing.token()).isNull();
        assertThat(missingDraft.issuedToken()).isNull();
        verify(writeService, never()).existsActiveSlot(anyInt(), any(LocalDate.class), anyInt());
        verify(writeService, never()).create(anyInt(), anyInt(), any(LocalDate.class), anyInt());
        assertCounselorQueryUsesWhitelist();

        stubCounselor(counselor(COUNSELOR_ID, "李老师", "情绪调节"));
        when(writeService.existsActiveSlot(COUNSELOR_ID, date, 3)).thenReturn(true);
        PendingAppointmentDraft occupiedDraft = new PendingAppointmentDraft();

        AppointmentPreviewResult occupied = tools.previewAppointment(
                COUNSELOR_ID, date.toString(), 3, bookingCtx(USER_ID, "student", occupiedDraft, null));

        assertThat(occupied.success()).isFalse();
        assertThat(occupied.message()).contains("该时段已被预约，请选择其他时段");
        assertThat(occupied.token()).isNull();
        assertThat(occupiedDraft.issuedToken()).isNull();
        verify(writeService, never()).create(anyInt(), anyInt(), any(LocalDate.class), anyInt());
    }

    // ================== confirmAppointment ==================

    @Test
    @DisplayName("confirmAppointment【正常】合法凭证创建成功、草稿消费、userId 取自上下文")
    void confirmAppointment_normal() {
        LocalDate date = LocalDate.now().plusDays(1);
        String token = tokenService.issue(USER_ID, COUNSELOR_ID, date, 3);
        PendingAppointmentDraft draft = new PendingAppointmentDraft(token);
        stubCounselor(counselor(COUNSELOR_ID, "李老师", "情绪调节"));
        when(writeService.existsActiveSlot(COUNSELOR_ID, date, 3)).thenReturn(false);
        when(writeService.create(USER_ID, COUNSELOR_ID, date, 3)).thenReturn(99);

        AppointmentConfirmResult result = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft, token));

        assertThat(result.success()).isTrue();
        assertThat(result.appointmentId()).isEqualTo(99);
        assertThat(result.message()).contains("预约已提交（记录编号 99）", "等待老师审核");
        assertThat(draft.consumed()).isTrue();
        verify(writeService).existsActiveSlot(COUNSELOR_ID, date, 3);
        verify(writeService).create(USER_ID, COUNSELOR_ID, date, 3);
        assertCounselorQueryUsesWhitelist();
    }

    @Test
    @DisplayName("confirmAppointment【用户越权】非学生域抛异常；他人/错误动作/篡改/过期凭证拒绝且不写库")
    void confirmAppointment_unauthorizedAndInvalidToken() {
        LocalDate date = LocalDate.now().plusDays(1);
        assertIdentityDenied(() -> tools.confirmAppointment(bookingCtx(USER_ID, "counselor", null, null)),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> tools.confirmAppointment(bookingCtx(USER_ID, "admin_user", null, null)),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> tools.confirmAppointment(null),
                "agent identity context invalid");
        verifyNoInteractions(writeService, counselorService, counselorMapper);

        // 他人凭证
        String otherUserToken = tokenService.issue(OTHER_USER_ID, COUNSELOR_ID, date, 3);
        PendingAppointmentDraft draft1 = new PendingAppointmentDraft(otherUserToken);
        AppointmentConfirmResult wrongUser = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft1, otherUserToken));
        assertThat(wrongUser.success()).isFalse();
        assertThat(wrongUser.message()).contains("预约信息已失效，请重新生成预约预览");
        assertThat(draft1.consumed()).as("现行实现：confirmAppointment 入口即消费草稿").isTrue();

        // 错误动作（取消凭证用于创建确认）
        String cancelToken = tokenService.issueCancel(USER_ID, 55);
        PendingAppointmentDraft draft2 = new PendingAppointmentDraft(cancelToken);
        AppointmentConfirmResult wrongAction = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft2, cancelToken));
        assertThat(wrongAction.success()).isFalse();
        assertThat(wrongAction.message()).contains("预约信息已失效，请重新生成预约预览");
        assertThat(draft2.consumed()).isTrue();

        // 篡改签名
        String valid = tokenService.issue(USER_ID, COUNSELOR_ID, date, 3);
        String tampered = tamperSignature(valid);
        PendingAppointmentDraft draft3 = new PendingAppointmentDraft(tampered);
        AppointmentConfirmResult tamperedResult = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft3, tampered));
        assertThat(tamperedResult.success()).isFalse();
        assertThat(tamperedResult.message()).contains("预约信息已失效，请重新生成预约预览");
        assertThat(draft3.consumed()).isTrue();

        // 过期凭证
        String expired = expiredTokenService.issue(USER_ID, COUNSELOR_ID, date, 3);
        PendingAppointmentDraft draft4 = new PendingAppointmentDraft(expired);
        AppointmentConfirmResult expiredResult = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft4, expired));
        assertThat(expiredResult.success()).isFalse();
        assertThat(expiredResult.message()).contains("预约信息已失效，请重新生成预约预览");
        assertThat(draft4.consumed()).isTrue();

        verifyNoInteractions(writeService, counselorService, counselorMapper);
    }

    @Test
    @DisplayName("confirmAppointment【状态边界】缺失/空白凭证与无效载荷被拒绝且不写库")
    void confirmAppointment_missingTokenAndInvalidPayload() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        PendingAppointmentDraft draft1 = new PendingAppointmentDraft();
        AppointmentConfirmResult missing = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft1, null));
        assertThat(missing.success()).isFalse();
        assertThat(missing.message()).contains("当前没有待确认的预约，请先生成预约预览");
        assertThat(draft1.consumed()).isTrue();

        PendingAppointmentDraft draft2 = new PendingAppointmentDraft();
        AppointmentConfirmResult blank = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft2, "   "));
        assertThat(blank.success()).isFalse();
        assertThat(blank.message()).contains("当前没有待确认的预约，请先生成预约预览");
        assertThat(draft2.consumed()).isTrue();
        verifyNoInteractions(writeService, counselorService, counselorMapper);

        // 凭证内容通过验签但日期已过去（写入前重新复检）
        LocalDate past = LocalDate.now().minusDays(1);
        String pastToken = tokenService.issue(USER_ID, COUNSELOR_ID, past, 3);
        PendingAppointmentDraft draft3 = new PendingAppointmentDraft(pastToken);
        AppointmentConfirmResult pastResult = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft3, pastToken));
        assertThat(pastResult.success()).isFalse();
        assertThat(pastResult.message()).contains("不能预约过去的日期，请选择今天或之后的日期");
        assertThat(draft3.consumed()).isTrue();
        verifyNoInteractions(writeService, counselorService, counselorMapper);

        // 凭证内容通过验签但时段非法
        String badSlotToken = tokenService.issue(USER_ID, COUNSELOR_ID, tomorrow, 9);
        PendingAppointmentDraft draft4 = new PendingAppointmentDraft(badSlotToken);
        AppointmentConfirmResult badSlotResult = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft4, badSlotToken));
        assertThat(badSlotResult.success()).isFalse();
        assertThat(badSlotResult.message()).contains("预约时段不合法（应为 1-8）");
        assertThat(draft4.consumed()).isTrue();
        verifyNoInteractions(writeService, counselorService, counselorMapper);
    }

    @Test
    @DisplayName("confirmAppointment【数据/冲突】咨询师失效、时段被占用、唯一键冲突均失败且不报成功")
    void confirmAppointment_conflicts() {
        LocalDate date = LocalDate.now().plusDays(1);

        // 预览后咨询师失效
        String token1 = tokenService.issue(USER_ID, COUNSELOR_ID, date, 3);
        PendingAppointmentDraft draft1 = new PendingAppointmentDraft(token1);
        stubCounselor(null);

        AppointmentConfirmResult missingCounselor = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft1, token1));

        assertThat(missingCounselor.success()).isFalse();
        assertThat(missingCounselor.message()).contains("未找到该咨询师，请重新生成预约预览");
        assertThat(missingCounselor.appointmentId()).isNull();
        assertThat(draft1.consumed()).isTrue();
        verify(writeService, never()).existsActiveSlot(anyInt(), any(LocalDate.class), anyInt());
        verify(writeService, never()).create(anyInt(), anyInt(), any(LocalDate.class), anyInt());

        // 预览后时段被占用
        String token2 = tokenService.issue(USER_ID, COUNSELOR_ID, date, 3);
        PendingAppointmentDraft draft2 = new PendingAppointmentDraft(token2);
        stubCounselor(counselor(COUNSELOR_ID, "李老师", "情绪调节"));
        when(writeService.existsActiveSlot(COUNSELOR_ID, date, 3)).thenReturn(true);

        AppointmentConfirmResult occupied = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft2, token2));

        assertThat(occupied.success()).isFalse();
        assertThat(occupied.message()).contains("该时段已被预约，请选择其他时段");
        assertThat(draft2.consumed()).isTrue();
        verify(writeService, never()).create(anyInt(), anyInt(), any(LocalDate.class), anyInt());

        // 并发下 DB 唯一键兜底
        String token3 = tokenService.issue(USER_ID, COUNSELOR_ID, date, 3);
        PendingAppointmentDraft draft3 = new PendingAppointmentDraft(token3);
        when(writeService.existsActiveSlot(COUNSELOR_ID, date, 3)).thenReturn(false);
        when(writeService.create(USER_ID, COUNSELOR_ID, date, 3))
                .thenThrow(new DataIntegrityViolationException("uk_counselor_slot"));

        AppointmentConfirmResult conflict = tools.confirmAppointment(
                bookingCtx(USER_ID, "student", draft3, token3));

        assertThat(conflict.success()).isFalse();
        assertThat(conflict.message()).contains("该时段已被预约，请选择其他时段");
        assertThat(conflict.appointmentId()).isNull();
        assertThat(draft3.consumed()).isTrue();
        verify(writeService).create(USER_ID, COUNSELOR_ID, date, 3);
    }

    // ================== previewCancelAppointment ==================

    @Test
    @DisplayName("previewCancelAppointment【正常】本人待审核生成取消预览并签发凭证，不删除记录")
    void previewCancelAppointment_normal() {
        LocalDate date = LocalDate.now().plusDays(2);
        CounselingAppointmentEntity<Object> pending =
                pendingAppointment(55, USER_ID, COUNSELOR_ID, date, 3);
        when(writeService.findOwnedPending(USER_ID, 55)).thenReturn(pending);
        stubCounselor(counselor(COUNSELOR_ID, "李老师", "情绪调节"));
        PendingAppointmentDraft draft = new PendingAppointmentDraft();

        AppointmentPreviewResult result = tools.previewCancelAppointment(
                55, bookingCtx(USER_ID, "student", draft, null));

        assertThat(result.success()).isTrue();
        assertThat(result.token()).isNotBlank();
        assertThat(result.expiresInSeconds()).isEqualTo(300);
        assertThat(result.message())
                .contains("取消预约预览（尚未删除）", "李老师", date.toString(), "10:00-11:00", "待审核",
                        "请确认是否取消该预约，确认后才会删除");
        assertThat(draft.issuedToken()).isEqualTo(result.token());
        assertThat(draft.sessionToken()).isEqualTo(result.token());
        verify(writeService).findOwnedPending(USER_ID, 55);
        verify(writeService, never()).cancel(anyInt(), anyInt());
        assertCounselorQueryUsesWhitelist();
    }

    @Test
    @DisplayName("previewCancelAppointment【参数错误】appointmentId 为 null/0/负数时失败，不触达 Service 且不签发凭证")
    void previewCancelAppointment_paramErrors() {
        PendingAppointmentDraft draft = new PendingAppointmentDraft();
        ToolContext context = bookingCtx(USER_ID, "student", draft, null);

        assertThat(tools.previewCancelAppointment(null, context).message())
                .contains("缺少有效的预约记录编号，请先查询我的预约");
        assertThat(tools.previewCancelAppointment(0, context).message())
                .contains("缺少有效的预约记录编号，请先查询我的预约");
        assertThat(tools.previewCancelAppointment(-5, context).message())
                .contains("缺少有效的预约记录编号，请先查询我的预约");

        assertThat(draft.issuedToken()).isNull();
        assertThat(draft.sessionToken()).isNull();
        verifyNoInteractions(writeService, counselorService, counselorMapper);
    }

    @Test
    @DisplayName("previewCancelAppointment【用户越权】非学生域抛异常；他人预约按当前 userId 查不到且不签发凭证")
    void previewCancelAppointment_unauthorized() {
        assertIdentityDenied(() -> tools.previewCancelAppointment(55,
                        bookingCtx(USER_ID, "counselor", null, null)),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> tools.previewCancelAppointment(55,
                        bookingCtx(USER_ID, "admin_user", null, null)),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> tools.previewCancelAppointment(55, null),
                "agent identity context invalid");
        verifyNoInteractions(writeService, counselorService, counselorMapper);

        // 他人预约：服务端只按上下文 userId 查询，查不到时失败且无任何写入/凭证副作用
        PendingAppointmentDraft draft = new PendingAppointmentDraft();
        when(writeService.findOwnedPending(USER_ID, 55)).thenReturn(null);

        AppointmentPreviewResult result = tools.previewCancelAppointment(
                55, bookingCtx(USER_ID, "student", draft, null));

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("未找到可取消的待审核预约（可能不属于本人或已被审核处理）");
        assertThat(result.token()).isNull();
        assertThat(draft.issuedToken()).isNull();
        assertThat(draft.sessionToken()).isNull();
        verify(writeService).findOwnedPending(USER_ID, 55);
        verify(writeService, never()).findOwnedPending(OTHER_USER_ID, 55);
        verify(writeService, never()).cancel(anyInt(), anyInt());
        verifyNoInteractions(counselorService, counselorMapper);
    }

    @Test
    @DisplayName("previewCancelAppointment【数据不存在/不可取消】记录不存在或非待审核状态返回失败且无副作用")
    void previewCancelAppointment_notExist() {
        PendingAppointmentDraft draft = new PendingAppointmentDraft();
        when(writeService.findOwnedPending(USER_ID, 999)).thenReturn(null);

        AppointmentPreviewResult result = tools.previewCancelAppointment(
                999, bookingCtx(USER_ID, "student", draft, null));

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("未找到可取消的待审核预约（可能不属于本人或已被审核处理）");
        assertThat(result.token()).isNull();
        assertThat(draft.issuedToken()).isNull();
        verify(writeService).findOwnedPending(USER_ID, 999);
        verify(writeService, never()).cancel(anyInt(), anyInt());
        verifyNoInteractions(counselorService, counselorMapper);
    }

    // ================== confirmCancelAppointment ==================

    @Test
    @DisplayName("confirmCancelAppointment【正常】验签后消费草稿并条件删除（rows=1），返回成功")
    void confirmCancelAppointment_normal() {
        LocalDate date = LocalDate.now().plusDays(3);
        String token = tokenService.issueCancel(USER_ID, 55);
        PendingAppointmentDraft draft = new PendingAppointmentDraft(token);
        CounselingAppointmentEntity<Object> pending =
                pendingAppointment(55, USER_ID, COUNSELOR_ID, date, 3);
        when(writeService.findOwnedPending(USER_ID, 55)).thenReturn(pending);
        when(writeService.cancel(USER_ID, 55)).thenReturn(1);

        AppointmentConfirmResult result = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft, token));

        assertThat(result.success()).isTrue();
        assertThat(result.appointmentId()).isEqualTo(55);
        assertThat(result.message()).contains("预约已取消。");
        assertThat(draft.consumed()).isTrue();
        verify(writeService).findOwnedPending(USER_ID, 55);
        verify(writeService).cancel(USER_ID, 55);
        verifyNoInteractions(counselorService, counselorMapper);
    }

    @Test
    @DisplayName("confirmCancelAppointment【用户越权】非学生域抛异常；他人/创建/过期/篡改/缺失凭证拒绝且不消费草稿")
    void confirmCancelAppointment_unauthorizedAndInvalidToken() {
        assertIdentityDenied(() -> tools.confirmCancelAppointment(
                        bookingCtx(USER_ID, "counselor", null, null)),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> tools.confirmCancelAppointment(
                        bookingCtx(USER_ID, "admin_user", null, null)),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> tools.confirmCancelAppointment(null),
                "agent identity context invalid");
        verifyNoInteractions(writeService, counselorService, counselorMapper);

        // 他人取消凭证
        String otherUserToken = tokenService.issueCancel(OTHER_USER_ID, 55);
        PendingAppointmentDraft draft1 = new PendingAppointmentDraft(otherUserToken);
        AppointmentConfirmResult wrongUser = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft1, otherUserToken));
        assertThat(wrongUser.success()).isFalse();
        assertThat(wrongUser.message()).contains("取消凭证已失效，请重新生成取消预览");
        assertThat(draft1.consumed()).as("验签失败不消费草稿").isFalse();

        // 创建凭证用于取消确认
        String createToken = tokenService.issue(USER_ID, COUNSELOR_ID, LocalDate.now().plusDays(1), 3);
        PendingAppointmentDraft draft2 = new PendingAppointmentDraft(createToken);
        AppointmentConfirmResult wrongAction = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft2, createToken));
        assertThat(wrongAction.success()).isFalse();
        assertThat(wrongAction.message()).contains("取消凭证已失效，请重新生成取消预览");
        assertThat(draft2.consumed()).isFalse();

        // 过期取消凭证
        String expired = expiredTokenService.issueCancel(USER_ID, 55);
        PendingAppointmentDraft draft3 = new PendingAppointmentDraft(expired);
        AppointmentConfirmResult expiredResult = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft3, expired));
        assertThat(expiredResult.success()).isFalse();
        assertThat(expiredResult.message()).contains("取消凭证已失效，请重新生成取消预览");
        assertThat(draft3.consumed()).isFalse();

        // 篡改/畸形凭证
        PendingAppointmentDraft draft4 = new PendingAppointmentDraft("not-a-token");
        AppointmentConfirmResult tampered = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft4, "not-a-token"));
        assertThat(tampered.success()).isFalse();
        assertThat(tampered.message()).contains("取消凭证已失效，请重新生成取消预览");
        assertThat(draft4.consumed()).isFalse();

        // 缺失 / 空白 token
        PendingAppointmentDraft draft5 = new PendingAppointmentDraft();
        AppointmentConfirmResult missing = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft5, null));
        assertThat(missing.success()).isFalse();
        assertThat(missing.message()).contains("当前没有待确认的取消预约，请先生成取消预览");
        assertThat(draft5.consumed()).isFalse();

        PendingAppointmentDraft draft6 = new PendingAppointmentDraft();
        AppointmentConfirmResult blank = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft6, "  "));
        assertThat(blank.success()).isFalse();
        assertThat(blank.message()).contains("当前没有待确认的取消预约，请先生成取消预览");
        assertThat(draft6.consumed()).isFalse();

        verifyNoInteractions(writeService, counselorService, counselorMapper);
    }

    @Test
    @DisplayName("confirmCancelAppointment【数据不存在/状态竞争】缺失记录或 delete rows=0 均失败且不报成功")
    void confirmCancelAppointment_notExistOrRace() {
        LocalDate date = LocalDate.now().plusDays(3);

        // 验签通过但记录已不存在（或状态已变化）
        String token1 = tokenService.issueCancel(USER_ID, 55);
        PendingAppointmentDraft draft1 = new PendingAppointmentDraft(token1);
        when(writeService.findOwnedPending(USER_ID, 55)).thenReturn(null);

        AppointmentConfirmResult missing = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft1, token1));

        assertThat(missing.success()).isFalse();
        assertThat(missing.message()).contains("预约已不存在、不属于本人或状态已变化，无法取消");
        assertThat(missing.appointmentId()).isNull();
        assertThat(draft1.consumed()).isTrue();
        verify(writeService, never()).cancel(anyInt(), anyInt());

        // 预检通过但条件删除未命中（并发被其他请求处理）
        String token2 = tokenService.issueCancel(USER_ID, 55);
        PendingAppointmentDraft draft2 = new PendingAppointmentDraft(token2);
        CounselingAppointmentEntity<Object> pending =
                pendingAppointment(55, USER_ID, COUNSELOR_ID, date, 3);
        when(writeService.findOwnedPending(USER_ID, 55)).thenReturn(pending);
        when(writeService.cancel(USER_ID, 55)).thenReturn(0);

        AppointmentConfirmResult race = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft2, token2));

        assertThat(race.success()).as("影响行数为 0 绝不能报告成功").isFalse();
        assertThat(race.message()).contains("预约已被其他请求处理，无法取消");
        assertThat(race.appointmentId()).isNull();
        assertThat(draft2.consumed()).isTrue();
        verify(writeService).cancel(USER_ID, 55);
    }

    @Test
    @DisplayName("confirmCancelAppointment【状态边界】共享草稿已被消费时拒绝重复提交，不再读库或删除")
    void confirmCancelAppointment_duplicateSubmission() {
        String token = tokenService.issueCancel(USER_ID, 55);
        PendingAppointmentDraft draft = new PendingAppointmentDraft(token);
        assertThat(draft.tryConsume()).as("模拟并发请求已取得消费权").isTrue();

        AppointmentConfirmResult result = tools.confirmCancelAppointment(
                bookingCtx(USER_ID, "student", draft, token));

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("该取消请求已被处理，请勿重复提交");
        verifyNoInteractions(writeService, counselorService, counselorMapper);
    }

    private static String tamperSignature(String token) {
        int last = token.length() - 1;
        char replacement = token.charAt(last) == 'A' ? 'B' : 'A';
        return token.substring(0, last) + replacement;
    }
}
