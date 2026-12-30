package com.agent;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.entity.AssessmentPaperEntity;
import com.entity.AssessmentQuestionEntity;
import com.entity.AssessmentRecordEntity;
import com.entity.AssessmentWrongQuestionEntity;
import com.entity.CounselingAppointmentEntity;
import com.entity.CounselorEntity;
import com.entity.CounselorFavoriteEntity;
import com.entity.CounselorMessageEntity;
import com.service.AssessmentPaperService;
import com.service.AssessmentQuestionService;
import com.service.AssessmentRecordService;
import com.service.AssessmentWrongQuestionService;
import com.service.CounselingAppointmentService;
import com.service.CounselorFavoriteService;
import com.service.CounselorMessageService;
import com.service.CounselorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Step 31 / 只读 Tool 的 Mockito 纯单元测试。
 *
 * <p>不启动 Spring、不连接数据库、不调用 LLM。链式查询使用真实
 * {@link com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper}
 * 加 Mock {@link BaseMapper}，并通过 ArgumentCaptor 检查查询条件与参数绑定值。
 */
@SuppressWarnings({"unchecked", "rawtypes"})
@DisplayName("Step 31 / 只读 Tool Mockito 单元测试")
class Step31QueryToolsMockitoTest {

    private CounselingAppointmentService appointmentService;
    private AssessmentRecordService recordService;
    private AssessmentPaperService paperService;
    private CounselorService counselorService;
    private CounselorFavoriteService favoriteService;
    private CounselorMessageService messageService;
    private AssessmentQuestionService questionService;
    private AssessmentWrongQuestionService wrongQuestionService;
    private AgentDictLabels labels;

    private BaseMapper appointmentMapper;
    private BaseMapper recordMapper;
    private BaseMapper paperMapper;
    private BaseMapper counselorMapper;
    private BaseMapper favoriteMapper;
    private BaseMapper messageMapper;
    private BaseMapper questionMapper;
    private BaseMapper wrongQuestionMapper;

    private AppointmentTools appointmentTools;
    private MessageTools messageTools;
    private WrongQuestionTools wrongQuestionTools;
    private CounselorCatalogTools counselorCatalogTools;
    private FavoriteTools favoriteTools;
    private AssessmentTools assessmentTools;
    private TrendTools trendTools;

    @BeforeEach
    void setUp() {
        appointmentService = mock(CounselingAppointmentService.class);
        recordService = mock(AssessmentRecordService.class);
        paperService = mock(AssessmentPaperService.class);
        counselorService = mock(CounselorService.class);
        favoriteService = mock(CounselorFavoriteService.class);
        messageService = mock(CounselorMessageService.class);
        questionService = mock(AssessmentQuestionService.class);
        wrongQuestionService = mock(AssessmentWrongQuestionService.class);
        labels = mock(AgentDictLabels.class);

        appointmentMapper = Step31MockitoSupport.mockMapper(CounselingAppointmentEntity.class);
        recordMapper = Step31MockitoSupport.mockMapper(AssessmentRecordEntity.class);
        paperMapper = Step31MockitoSupport.mockMapper(AssessmentPaperEntity.class);
        counselorMapper = Step31MockitoSupport.mockMapper(CounselorEntity.class);
        favoriteMapper = Step31MockitoSupport.mockMapper(CounselorFavoriteEntity.class);
        messageMapper = Step31MockitoSupport.mockMapper(CounselorMessageEntity.class);
        questionMapper = Step31MockitoSupport.mockMapper(AssessmentQuestionEntity.class);
        wrongQuestionMapper = Step31MockitoSupport.mockMapper(AssessmentWrongQuestionEntity.class);

        Step31MockitoSupport.stubLambdaQuery(appointmentService, appointmentMapper);
        Step31MockitoSupport.stubLambdaQuery(recordService, recordMapper);
        Step31MockitoSupport.stubLambdaQuery(paperService, paperMapper);
        Step31MockitoSupport.stubLambdaQuery(counselorService, counselorMapper);
        Step31MockitoSupport.stubLambdaQuery(favoriteService, favoriteMapper);
        Step31MockitoSupport.stubLambdaQuery(messageService, messageMapper);
        Step31MockitoSupport.stubLambdaQuery(questionService, questionMapper);
        Step31MockitoSupport.stubLambdaQuery(wrongQuestionService, wrongQuestionMapper);

        appointmentTools = new AppointmentTools(appointmentService, counselorService, labels);
        messageTools = new MessageTools(messageService, counselorService);
        wrongQuestionTools = new WrongQuestionTools(wrongQuestionService, questionService, paperService);
        counselorCatalogTools = new CounselorCatalogTools(counselorService, labels);
        favoriteTools = new FavoriteTools(favoriteService, counselorService, labels);
        assessmentTools = new AssessmentTools(recordService, paperService);
        trendTools = new TrendTools(recordService, paperService);
    }

    // ================== 夹具 ==================

    private static ToolContext student(int userId) {
        return new ToolContext(Map.of(
                AgentIdentity.CTX_USER_ID, userId,
                AgentIdentity.CTX_USER_TABLE, AgentIdentity.TABLE_STUDENT));
    }

    private static ToolContext ctx(int userId, String userTable) {
        return new ToolContext(Map.of(
                AgentIdentity.CTX_USER_ID, userId,
                AgentIdentity.CTX_USER_TABLE, userTable));
    }

    private static void stubCount(BaseMapper mapper, long total) {
        when(mapper.selectCount(any(Wrapper.class))).thenReturn(total);
    }

    private static void stubList(BaseMapper mapper, List<?> rows) {
        when(mapper.selectList(any(Wrapper.class))).thenReturn(rows);
    }

    private static CounselorEntity<Object> counselor(int id, String name, Integer gender, String expertise,
                                                      String resume, String introduction) {
        CounselorEntity<Object> c = new CounselorEntity<>();
        c.setId(id);
        c.setName(name);
        c.setGender(gender);
        c.setExpertise(expertise);
        c.setResume(resume);
        c.setIntroduction(introduction);
        return c;
    }

    private static List<CounselorEntity<Object>> counselorList(CounselorEntity<Object>... items) {
        return List.of(items);
    }

    private static void assertIdentityDenied(Runnable action, String message) {
        assertThatThrownBy(action::run)
                .isInstanceOf(AgentIdentityDeniedException.class)
                .hasMessage(message);
    }

    // ================== T1 AppointmentTools ==================

    @Test
    @DisplayName("T1-getMyAppointments【正常】字段映射/中文字典标签/未知咨询师/只按上下文 userId 查询")
    void getMyAppointments_normal() {
        int userId = 7;
        stubCount(appointmentMapper, 2L);

        CounselingAppointmentEntity<Object> first = new CounselingAppointmentEntity<>();
        first.setAppointmentDate(java.sql.Date.valueOf("2026-12-20"));
        first.setTimeSlot(3);
        first.setStatus(2);
        first.setCounselorId(2);
        CounselingAppointmentEntity<Object> second = new CounselingAppointmentEntity<>();
        second.setAppointmentDate(java.sql.Date.valueOf("2026-12-21"));
        second.setTimeSlot(1);
        second.setStatus(1);
        second.setCounselorId(99);
        stubList(appointmentMapper, List.of(first, second));

        when(labels.label("time_slot", 3)).thenReturn("10:00-11:00");
        when(labels.label("time_slot", 1)).thenReturn("08:00-09:00");
        when(labels.label("appointment_status", 2)).thenReturn("同意");
        when(labels.label("appointment_status", 1)).thenReturn("待审核");

        stubList(counselorMapper, counselorList(counselor(2, "李老师", 1, "情绪调节", "履历", "介绍")));

        AppointmentToolResult result = appointmentTools.getMyAppointments(student(userId));

        assertThat(result.total()).isEqualTo(2L);
        assertThat(result.truncated()).isFalse();
        assertThat(result.items()).containsExactly(
                new AppointmentToolResult.Item("2026-12-20", "10:00-11:00", "同意", "李老师"),
                new AppointmentToolResult.Item("2026-12-21", "08:00-09:00", "待审核", "未知咨询师"));

        ArgumentCaptor<Wrapper> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(appointmentMapper).selectCount(countCaptor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(countCaptor.getValue()), "student_id", userId);

        ArgumentCaptor<Wrapper> listCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(appointmentMapper).selectList(listCaptor.capture());
        LambdaQueryWrapper<?> listWrapper = Step31MockitoSupport.captureQuery(listCaptor.getValue());
        Step31MockitoSupport.assertFiltersBy(listWrapper, "student_id", userId);
        assertThat(listWrapper.getSqlSelect())
                .contains("appointment_date", "time_slot", "status", "counselor_id")
                .doesNotContain("review_comment", "appointment_no");

        ArgumentCaptor<Wrapper> counselorCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(counselorMapper).selectList(counselorCaptor.capture());
        LambdaQueryWrapper<?> counselorWrapper = Step31MockitoSupport.captureQuery(counselorCaptor.getValue());
        assertThat(counselorWrapper.getSqlSelect())
                .contains("name")
                .doesNotContain("password", "phone", "email", "username", "avatar_url");
    }

    @Test
    @DisplayName("T1-getMyAppointments【数据不存在】total=0 返回空结果且不再查询明细")
    void getMyAppointments_notExist() {
        int userId = 7;
        stubCount(appointmentMapper, 0L);

        AppointmentToolResult result = appointmentTools.getMyAppointments(student(userId));

        assertThat(result).isEqualTo(new AppointmentToolResult(List.of(), 0L, false));
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(appointmentMapper).selectCount(captor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(captor.getValue()), "student_id", userId);
        verify(appointmentMapper, never()).selectList(any(Wrapper.class));
        verifyNoInteractions(counselorService, counselorMapper);
    }

    @Test
    @DisplayName("T1-getMyAppointments【用户越权】非学生域与非法身份上下文均抛异常且不触达数据层")
    void getMyAppointments_unauthorized() {
        assertIdentityDenied(() -> appointmentTools.getMyAppointments(ctx(1, "counselor")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> appointmentTools.getMyAppointments(ctx(1, "admin_user")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> appointmentTools.getMyAppointments(ctx(1, "unknown")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> appointmentTools.getMyAppointments(null),
                "agent identity context invalid");
        assertIdentityDenied(() -> appointmentTools.getMyAppointments(new ToolContext(Map.of())),
                "agent identity context invalid");
        assertIdentityDenied(() -> appointmentTools.getMyAppointments(new ToolContext(Map.of(
                        AgentIdentity.CTX_USER_ID, "7", AgentIdentity.CTX_USER_TABLE, "student"))),
                "agent identity context invalid");

        verifyNoInteractions(appointmentService, counselorService, appointmentMapper, counselorMapper);
    }

    // ================== T2 MessageTools ==================

    @Test
    @DisplayName("T2-getMyMessages【正常】截断标记/未回复字段/时间格式/咨询师姓名与只查本人")
    void getMyMessages_normal() {
        int userId = 7;
        stubCount(messageMapper, 2L);

        CounselorMessageEntity<Object> replied = new CounselorMessageEntity<>();
        replied.setCounselorId(2);
        replied.setContent("短内容");
        replied.setSentAt(Timestamp.valueOf("2026-12-02 09:15:00"));
        replied.setReplyContent("回".repeat(500));
        replied.setRepliedAt(Timestamp.valueOf("2026-12-02 10:00:00"));

        CounselorMessageEntity<Object> longUnreplied = new CounselorMessageEntity<>();
        longUnreplied.setCounselorId(99);
        longUnreplied.setContent("长".repeat(501));
        longUnreplied.setSentAt(Timestamp.valueOf("2026-12-01 10:30:00"));
        longUnreplied.setReplyContent(null);
        longUnreplied.setRepliedAt(null);

        stubList(messageMapper, List.of(replied, longUnreplied));
        stubList(counselorMapper, counselorList(counselor(2, "李老师", 2, "家庭", "履历", "介绍")));

        MessageToolResult result = messageTools.getMyMessages(student(userId));

        assertThat(result.total()).isEqualTo(2L);
        assertThat(result.truncated()).isFalse();
        MessageToolResult.Item first = result.items().get(0);
        assertThat(first.content()).isEqualTo("短内容");
        assertThat(first.contentTruncated()).isFalse();
        assertThat(first.replyContent()).isEqualTo("回".repeat(500));
        assertThat(first.replyTruncated()).isFalse();
        assertThat(first.sentAt()).isEqualTo("2026-12-02 09:15");
        assertThat(first.repliedAt()).isEqualTo("2026-12-02 10:00");
        assertThat(first.counselorName()).isEqualTo("李老师");

        MessageToolResult.Item second = result.items().get(1);
        assertThat(second.content()).isEqualTo("长".repeat(500));
        assertThat(second.contentTruncated()).isTrue();
        assertThat(second.replyContent()).isNull();
        assertThat(second.replyTruncated()).isFalse();
        assertThat(second.sentAt()).isEqualTo("2026-12-01 10:30");
        assertThat(second.repliedAt()).isNull();
        assertThat(second.counselorName()).isEqualTo("未知咨询师");

        ArgumentCaptor<Wrapper> listCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(messageMapper).selectList(listCaptor.capture());
        LambdaQueryWrapper<?> listWrapper = Step31MockitoSupport.captureQuery(listCaptor.getValue());
        Step31MockitoSupport.assertFiltersBy(listWrapper, "student_id", userId);
        assertThat(listWrapper.getSqlSelect())
                .contains("content", "reply_content", "sent_at", "counselor_id")
                .doesNotContain("student_id");
    }

    @Test
    @DisplayName("T2-getMyMessages【数据不存在】无留言返回空结果且不查询明细/咨询师")
    void getMyMessages_notExist() {
        int userId = 7;
        stubCount(messageMapper, 0L);

        MessageToolResult result = messageTools.getMyMessages(student(userId));

        assertThat(result).isEqualTo(new MessageToolResult(List.of(), 0L, false));
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(messageMapper).selectCount(captor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(captor.getValue()), "student_id", userId);
        verify(messageMapper, never()).selectList(any(Wrapper.class));
        verifyNoInteractions(counselorService, counselorMapper);
    }

    @Test
    @DisplayName("T2-getMyMessages【用户越权】非学生域与非法上下文抛异常且不触达数据层")
    void getMyMessages_unauthorized() {
        assertIdentityDenied(() -> messageTools.getMyMessages(ctx(1, "counselor")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> messageTools.getMyMessages(ctx(1, "admin_user")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> messageTools.getMyMessages(null),
                "agent identity context invalid");
        assertIdentityDenied(() -> messageTools.getMyMessages(new ToolContext(Map.of())),
                "agent identity context invalid");
        verifyNoInteractions(messageService, counselorService, messageMapper, counselorMapper);
    }

    // ================== T3 WrongQuestionTools ==================

    private static AssessmentWrongQuestionEntity<Object> wrong(int paperId, Integer questionId) {
        AssessmentWrongQuestionEntity<Object> e = new AssessmentWrongQuestionEntity<>();
        e.setPaperId(paperId);
        e.setQuestionId(questionId);
        return e;
    }

    private static AssessmentQuestionEntity<Object> question(int id, String content) {
        AssessmentQuestionEntity<Object> q = new AssessmentQuestionEntity<>();
        q.setId(id);
        q.setContent(content);
        return q;
    }

    private static AssessmentPaperEntity<Object> paper(int id, String name, Integer totalScore) {
        AssessmentPaperEntity<Object> p = new AssessmentPaperEntity<>();
        p.setId(id);
        p.setName(name);
        p.setTotalScore(totalScore);
        return p;
    }

    @Test
    @DisplayName("T3-getMyWrongQuestionSummary【正常】按试卷聚合/降序排序/样例上限/未知试卷/字段白名单")
    void getMyWrongQuestionSummary_normal() {
        int userId = 7;
        stubList(wrongQuestionMapper, List.of(
                wrong(10, 1), wrong(10, 2), wrong(10, 3), wrong(10, 4),
                wrong(20, 5),
                wrong(30, 6)));
        stubList(questionMapper, List.of(
                question(1, "题1"), question(2, "题2"), question(3, "题3"),
                question(4, "题4"), question(5, "题5")));
        stubList(paperMapper, List.of(
                paper(10, "卷十", 100), paper(20, "卷二十", 10)));

        WrongQuestionToolResult result = wrongQuestionTools.getMyWrongQuestionSummary(student(userId));

        assertThat(result.totalPapers()).isEqualTo(3L);
        assertThat(result.totalWrongQuestions()).isEqualTo(6L);
        assertThat(result.truncated()).isFalse();
        assertThat(result.items()).hasSize(3);
        assertThat(result.items().get(0)).isEqualTo(
                new WrongQuestionToolResult.Item("卷十", 4, List.of("题1", "题2", "题3")));
        assertThat(result.items().get(1)).isEqualTo(
                new WrongQuestionToolResult.Item("卷二十", 1, List.of("题5")));
        assertThat(result.items().get(2)).isEqualTo(
                new WrongQuestionToolResult.Item("未知试卷", 1, List.of()));

        ArgumentCaptor<Wrapper> wrongCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(wrongQuestionMapper).selectList(wrongCaptor.capture());
        LambdaQueryWrapper<?> wrongWrapper = Step31MockitoSupport.captureQuery(wrongCaptor.getValue());
        Step31MockitoSupport.assertFiltersBy(wrongWrapper, "student_id", userId);
        assertThat(wrongWrapper.getSqlSelect())
                .contains("paper_id", "question_id")
                .doesNotContain("student_answer");

        ArgumentCaptor<Wrapper> questionCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(questionMapper).selectList(questionCaptor.capture());
        assertThat(Step31MockitoSupport.captureQuery(questionCaptor.getValue()).getSqlSelect())
                .contains("content")
                .doesNotContain("answer", "analysis", "options");

        ArgumentCaptor<Wrapper> paperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(paperMapper).selectList(paperCaptor.capture());
        assertThat(Step31MockitoSupport.captureQuery(paperCaptor.getValue()).getSqlSelect())
                .contains("name");
    }

    @Test
    @DisplayName("T3-getMyWrongQuestionSummary【数据不存在】无错题返回空结果且不查题目/试卷")
    void getMyWrongQuestionSummary_notExist() {
        int userId = 7;
        stubList(wrongQuestionMapper, List.of());

        WrongQuestionToolResult result = wrongQuestionTools.getMyWrongQuestionSummary(student(userId));

        assertThat(result).isEqualTo(new WrongQuestionToolResult(List.of(), 0L, 0L, false));
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(wrongQuestionMapper).selectList(captor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(captor.getValue()), "student_id", userId);
        verifyNoInteractions(questionService, paperService, questionMapper, paperMapper);
    }

    @Test
    @DisplayName("T3-getMyWrongQuestionSummary【用户越权】非学生域与非法上下文抛异常且不触达数据层")
    void getMyWrongQuestionSummary_unauthorized() {
        assertIdentityDenied(() -> wrongQuestionTools.getMyWrongQuestionSummary(ctx(1, "counselor")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> wrongQuestionTools.getMyWrongQuestionSummary(ctx(1, "admin_user")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> wrongQuestionTools.getMyWrongQuestionSummary(null),
                "agent identity context invalid");
        assertIdentityDenied(() -> wrongQuestionTools.getMyWrongQuestionSummary(new ToolContext(Map.of())),
                "agent identity context invalid");
        verifyNoInteractions(wrongQuestionService, questionService, paperService,
                wrongQuestionMapper, questionMapper, paperMapper);
    }

    // ================== T4 CounselorCatalogTools ==================

    @Test
    @DisplayName("T4-listAvailableCounselors【正常】公开字段白名单/性别标签与总数")
    void listAvailableCounselors_normal() {
        when(counselorService.count()).thenReturn(2L);
        when(labels.label("gender", 1)).thenReturn("男");
        when(labels.label("gender", 2)).thenReturn("女");
        stubList(counselorMapper, List.of(
                counselor(1, "张老师", 1, "情绪", "履历1", "介绍1"),
                counselor(2, "李老师", 2, "家庭", "履历2", "介绍2")));

        CounselorToolResult result = counselorCatalogTools.listAvailableCounselors(student(7));

        assertThat(result.total()).isEqualTo(2L);
        assertThat(result.truncated()).isFalse();
        assertThat(result.items()).containsExactly(
                new CounselorToolResult.Item(1, "张老师", "男", "情绪", "履历1", "介绍1"),
                new CounselorToolResult.Item(2, "李老师", "女", "家庭", "履历2", "介绍2"));

        verify(counselorService).count();
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(counselorMapper).selectList(captor.capture());
        LambdaQueryWrapper<?> wrapper = Step31MockitoSupport.captureQuery(captor.getValue());
        assertThat(wrapper.getSqlSelect())
                .contains("name", "gender", "expertise", "resume", "introduction")
                .doesNotContain("password", "phone", "email", "username", "avatar_url");
        assertThat(wrapper.getSqlSegment()).doesNotContain("student_id");
    }

    @Test
    @DisplayName("T4-listAvailableCounselors【数据不存在】名录为空 total=0 返回空结果且不查明细")
    void listAvailableCounselors_notExist() {
        when(counselorService.count()).thenReturn(0L);

        CounselorToolResult result = counselorCatalogTools.listAvailableCounselors(student(7));

        assertThat(result).isEqualTo(new CounselorToolResult(List.of(), 0L, false));
        verify(counselorService).count();
        verify(counselorService, never()).lambdaQuery();
        verifyNoInteractions(counselorMapper);
    }

    @Test
    @DisplayName("T4-listAvailableCounselors【用户越权】非学生域与非法上下文抛异常且不触达数据层")
    void listAvailableCounselors_unauthorized() {
        assertIdentityDenied(() -> counselorCatalogTools.listAvailableCounselors(ctx(1, "counselor")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> counselorCatalogTools.listAvailableCounselors(ctx(1, "admin_user")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> counselorCatalogTools.listAvailableCounselors(null),
                "agent identity context invalid");
        assertIdentityDenied(() -> counselorCatalogTools.listAvailableCounselors(new ToolContext(Map.of())),
                "agent identity context invalid");
        verifyNoInteractions(counselorService, counselorMapper);
    }

    // ================== T6 FavoriteTools ==================

    private static CounselorFavoriteEntity<Object> favorite(int id, Integer counselorId, Integer type,
                                                            Timestamp favoritedAt) {
        CounselorFavoriteEntity<Object> e = new CounselorFavoriteEntity<>();
        e.setId(id);
        e.setCounselorId(counselorId);
        e.setFavoriteType(type);
        e.setFavoritedAt(favoritedAt);
        return e;
    }

    @Test
    @DisplayName("T6-getMyFavorites【正常】同老师聚合/多类型保留/未知咨询师/无效行跳过")
    void getMyFavorites_normal() {
        int userId = 7;
        when(labels.label(any(String.class), any())).thenAnswer(invocation -> {
            Object code = invocation.getArgument(1);
            if (code == null) {
                return null;
            }
            return Integer.valueOf(1).equals(code) ? "关注" : "咨询";
        });
        stubList(favoriteMapper, List.of(
                favorite(4, null, 1, Timestamp.valueOf("2026-12-04 10:00:00")),
                favorite(3, 3, 1, Timestamp.valueOf("2026-12-03 10:00:00")),
                favorite(2, 3, 2, Timestamp.valueOf("2026-12-02 10:00:00")),
                favorite(1, 2, 1, Timestamp.valueOf("2026-12-01 10:00:00"))));
        stubList(counselorMapper, counselorList(
                counselor(2, "李老师", 1, "情绪调节", "履历", "介绍")));

        FavoriteToolResult result = favoriteTools.getMyFavorites(student(userId));

        assertThat(result.total()).isEqualTo(2L);
        assertThat(result.truncated()).isFalse();
        assertThat(result.items()).containsExactly(
                new FavoriteToolResult.Item(3, "未知咨询师", null, List.of("关注", "咨询"), 2, "2026-12-03 10:00"),
                new FavoriteToolResult.Item(2, "李老师", "情绪调节", List.of("关注"), 1, "2026-12-01 10:00"));

        ArgumentCaptor<Wrapper> favoriteCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(favoriteMapper).selectList(favoriteCaptor.capture());
        LambdaQueryWrapper<?> favoriteWrapper = Step31MockitoSupport.captureQuery(favoriteCaptor.getValue());
        Step31MockitoSupport.assertFiltersBy(favoriteWrapper, "student_id", userId);
        assertThat(favoriteWrapper.getSqlSelect())
                .contains("counselor_id", "favorite_type", "favorited_at")
                .doesNotContain("student_id");

        ArgumentCaptor<Wrapper> counselorCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(counselorMapper).selectList(counselorCaptor.capture());
        LambdaQueryWrapper<?> counselorWrapper = Step31MockitoSupport.captureQuery(counselorCaptor.getValue());
        assertThat(counselorWrapper.getSqlSelect())
                .contains("name", "expertise")
                .doesNotContain("password", "phone", "email", "username", "avatar_url");
        assertThat(counselorWrapper.getSqlSegment()).contains("id");
    }

    @Test
    @DisplayName("T6-getMyFavorites【数据不存在】无收藏返回空结果且不查询咨询师")
    void getMyFavorites_notExist() {
        int userId = 7;
        stubList(favoriteMapper, List.of());

        FavoriteToolResult result = favoriteTools.getMyFavorites(student(userId));

        assertThat(result).isEqualTo(new FavoriteToolResult(List.of(), 0L, false));
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(favoriteMapper).selectList(captor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(captor.getValue()), "student_id", userId);
        verifyNoInteractions(counselorService, counselorMapper);
    }

    @Test
    @DisplayName("T6-getMyFavorites【用户越权】非学生域与非法上下文抛异常且不触达数据层")
    void getMyFavorites_unauthorized() {
        assertIdentityDenied(() -> favoriteTools.getMyFavorites(ctx(1, "counselor")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> favoriteTools.getMyFavorites(ctx(1, "admin_user")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> favoriteTools.getMyFavorites(null),
                "agent identity context invalid");
        assertIdentityDenied(() -> favoriteTools.getMyFavorites(new ToolContext(Map.of())),
                "agent identity context invalid");
        verifyNoInteractions(favoriteService, counselorService, favoriteMapper, counselorMapper);
    }

    @Test
    @DisplayName("T6-getMyFavorites【正常-边界】超过 10 位老师时只返回前 10 位且 truncated=true")
    void getMyFavorites_truncated() {
        List<CounselorFavoriteEntity<Object>> rows = new ArrayList<>();
        for (int id = 1; id <= 11; id++) {
            rows.add(favorite(id, id, 1, Timestamp.valueOf("2026-12-01 10:00:00")));
        }
        when(labels.label("counselor_favorite_type", 1)).thenReturn("收藏");
        stubList(favoriteMapper, rows);
        stubList(counselorMapper, List.of());

        FavoriteToolResult result = favoriteTools.getMyFavorites(student(7));

        assertThat(result.total()).isEqualTo(11L);
        assertThat(result.truncated()).isTrue();
        assertThat(result.items()).hasSize(10);
        assertThat(result.items()).extracting(FavoriteToolResult.Item::counselorId)
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
    }

    // ================== T0 AssessmentTools ==================

    private static AssessmentRecordEntity<Object> record(int id, int paperId, Integer totalScore) {
        AssessmentRecordEntity<Object> e = new AssessmentRecordEntity<>();
        e.setId(id);
        e.setPaperId(paperId);
        e.setTotalScore(totalScore);
        return e;
    }

    @Test
    @DisplayName("T0-getMyAssessmentRecords【正常】视图映射/未知试卷/只查所需列与只按上下文 userId 查询")
    void getMyAssessmentRecords_normal() {
        int userId = 7;
        stubCount(recordMapper, 2L);
        stubList(recordMapper, List.of(record(1, 1, 15), record(2, 99, 8)));
        when(paperService.listByIds(anyCollection()))
                .thenReturn(List.of(paper(1, "考试试卷1", 100)));

        AssessmentRecordToolResult result = assessmentTools.getMyAssessmentRecords(student(userId));

        assertThat(result.total()).isEqualTo(2L);
        assertThat(result.truncated()).isFalse();
        assertThat(result.error()).isNull();
        assertThat(result.records()).containsExactly(
                new AssessmentRecordView("考试试卷1", 15, 100),
                new AssessmentRecordView("未知试卷", 8, null));

        ArgumentCaptor<Wrapper> listCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(recordMapper).selectList(listCaptor.capture());
        LambdaQueryWrapper<?> listWrapper = Step31MockitoSupport.captureQuery(listCaptor.getValue());
        Step31MockitoSupport.assertFiltersBy(listWrapper, "student_id", userId);
        assertThat(listWrapper.getSqlSelect())
                .contains("paper_id", "total_score")
                .doesNotContain("student_id");

        ArgumentCaptor<Wrapper> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(recordMapper).selectCount(countCaptor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(countCaptor.getValue()), "student_id", userId);

        ArgumentCaptor<Collection> idsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(paperService).listByIds(idsCaptor.capture());
        assertThat(idsCaptor.getValue()).containsExactlyInAnyOrder(1, 99);
    }

    @Test
    @DisplayName("T0-getMyAssessmentRecords【数据不存在】无记录返回空结果且不查试卷")
    void getMyAssessmentRecords_notExist() {
        int userId = 7;
        stubCount(recordMapper, 0L);

        AssessmentRecordToolResult result = assessmentTools.getMyAssessmentRecords(student(userId));

        assertThat(result).isEqualTo(new AssessmentRecordToolResult(List.of(), 0L, false, null));
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(recordMapper).selectCount(captor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(captor.getValue()), "student_id", userId);
        verify(recordMapper, never()).selectList(any(Wrapper.class));
        verifyNoInteractions(paperService, paperMapper);
    }

    @Test
    @DisplayName("T0-getMyAssessmentRecords【用户越权】内联身份守卫对非法上下文与非学生域均抛专用异常")
    void getMyAssessmentRecords_unauthorized() {
        assertIdentityDenied(() -> assessmentTools.getMyAssessmentRecords(null),
                "agent identity context invalid");
        assertIdentityDenied(() -> assessmentTools.getMyAssessmentRecords(new ToolContext(Map.of())),
                "agent identity context invalid");
        assertIdentityDenied(() -> assessmentTools.getMyAssessmentRecords(new ToolContext(Map.of(
                        AgentIdentity.CTX_USER_ID, "7", AgentIdentity.CTX_USER_TABLE, "student"))),
                "agent identity context invalid");
        assertIdentityDenied(() -> assessmentTools.getMyAssessmentRecords(new ToolContext(Map.of(
                        AgentIdentity.CTX_USER_ID, 7, AgentIdentity.CTX_USER_TABLE, "   "))),
                "agent identity context invalid");
        assertIdentityDenied(() -> assessmentTools.getMyAssessmentRecords(ctx(7, "counselor")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> assessmentTools.getMyAssessmentRecords(ctx(7, "admin_user")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> assessmentTools.getMyAssessmentRecords(ctx(7, "unknown")),
                "agent identity domain not allowed");

        verifyNoInteractions(recordService, paperService, recordMapper, paperMapper);
    }

    // ================== T5 TrendTools ==================

    private static AssessmentRecordEntity<Object> trendRecord(int id, Integer paperId, Integer score,
                                                               Timestamp submittedAt) {
        AssessmentRecordEntity<Object> e = record(id, paperId, score);
        e.setSubmittedAt(submittedAt);
        return e;
    }

    @Test
    @DisplayName("T5-getMyAssessmentTrend【正常】跨满分归一化/时间升序/UP 结论与查询条件")
    void getMyAssessmentTrend_normal() {
        int userId = 7;
        stubCount(recordMapper, 2L);
        stubList(recordMapper, new ArrayList<>(List.of(
                trendRecord(2, 2, 8, Timestamp.valueOf("2026-12-10 10:00:00")),
                trendRecord(1, 1, 60, Timestamp.valueOf("2026-12-01 10:00:00")))));
        stubList(paperMapper, List.of(
                paper(1, "A卷", 100), paper(2, "B卷", 10)));

        TrendToolResult result = trendTools.getMyAssessmentTrend(student(userId));

        assertThat(result.total()).isEqualTo(2L);
        assertThat(result.truncated()).isFalse();
        assertThat(result.items()).containsExactly(
                new TrendToolResult.TrendPoint("2026-12-01", "A卷", 60, 100, 0.6, false, null),
                new TrendToolResult.TrendPoint("2026-12-10", "B卷", 8, 10, 0.8, false, null));
        assertThat(result.summary()).isEqualTo(new TrendToolResult.TrendSummary(
                2, 2, 0, 0.6, 0.8, 20.0, 0.7, TrendToolResult.TREND_UP));

        ArgumentCaptor<Wrapper> listCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(recordMapper).selectList(listCaptor.capture());
        LambdaQueryWrapper<?> listWrapper = Step31MockitoSupport.captureQuery(listCaptor.getValue());
        Step31MockitoSupport.assertFiltersBy(listWrapper, "student_id", userId);
        assertThat(listWrapper.getSqlSelect())
                .contains("id", "paper_id", "total_score", "submitted_at");

        ArgumentCaptor<Wrapper> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(recordMapper).selectCount(countCaptor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(countCaptor.getValue()), "student_id", userId);

        ArgumentCaptor<Wrapper> paperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(paperMapper).selectList(paperCaptor.capture());
        LambdaQueryWrapper<?> paperWrapper = Step31MockitoSupport.captureQuery(paperCaptor.getValue());
        assertThat(paperWrapper.getSqlSelect()).contains("name", "total_score");
        assertThat(paperWrapper.getSqlSegment()).contains("id");
    }

    @Test
    @DisplayName("T5-getMyAssessmentTrend【数据不存在】无记录返回 INSUFFICIENT 空结果且不查试卷")
    void getMyAssessmentTrend_notExist() {
        int userId = 7;
        stubCount(recordMapper, 0L);

        TrendToolResult result = trendTools.getMyAssessmentTrend(student(userId));

        assertThat(result.total()).isZero();
        assertThat(result.items()).isEmpty();
        assertThat(result.truncated()).isFalse();
        assertThat(result.summary()).isEqualTo(new TrendToolResult.TrendSummary(
                0, 0, 0, null, null, null, null, TrendToolResult.TREND_INSUFFICIENT));
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(recordMapper).selectCount(captor.capture());
        Step31MockitoSupport.assertFiltersBy(
                Step31MockitoSupport.captureQuery(captor.getValue()), "student_id", userId);
        verify(recordMapper, never()).selectList(any(Wrapper.class));
        verifyNoInteractions(paperService, paperMapper);
    }

    @Test
    @DisplayName("T5-getMyAssessmentTrend【用户越权】非学生域与非法上下文抛异常且不触达数据层")
    void getMyAssessmentTrend_unauthorized() {
        assertIdentityDenied(() -> trendTools.getMyAssessmentTrend(ctx(1, "counselor")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> trendTools.getMyAssessmentTrend(ctx(1, "admin_user")),
                "agent identity domain not allowed");
        assertIdentityDenied(() -> trendTools.getMyAssessmentTrend(null),
                "agent identity context invalid");
        assertIdentityDenied(() -> trendTools.getMyAssessmentTrend(new ToolContext(Map.of())),
                "agent identity context invalid");
        verifyNoInteractions(recordService, paperService, recordMapper, paperMapper);
    }
}
