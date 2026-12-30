package com.regression;

import com.agent.AgentIdentity;
import com.agent.AgentModel;
import com.agent.AppointmentBookingTools;
import com.agent.AppointmentConfirmResult;
import com.agent.AppointmentPreviewResult;
import com.agent.PendingAppointmentDraft;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.security.PasswordHasher;
import jakarta.servlet.ServletContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 33：六域（登录认证 / 用户管理 / 测评 / 知识 / 预约 / 管理端）+ Agent 的 API 集成回归（19 项）。
 *
 * <p><b>范围</b>：A1–A3、B1–B2、C1–C4、D1–D2、E1–E3、F1–F3、G1–G2（矩阵共 19 个条目；C5 不纳入，E3 纳入）。
 * 仅改 {@code src/test/}，新建本类；不改生产代码、配置、SQL、文档；不改既有 8 个无事务 MockMvc 测试类。
 *
 * <p><b>隔离与数据</b>：类级 {@code @Transactional} + 真实 MySQL，测试结束回滚；每个测试方法独立准备
 * 自身所需数据（API 新建唯一记录，或由数据库 AUTO_INCREMENT 生成主键的夹具），不依赖其他测试方法的
 * 执行顺序或产物。夹具不显式指定高位主键，避免事务回滚后 MySQL AUTO_INCREMENT 计数器被抬高。
 *
 * <p><b>已知缺陷（本轮不修生产代码，仅登记，非预期业务契约）</b>
 * <ul>
 *   <li><b>C4：{@code /assessmentRecord/deleteAssessmentRecord} 删除不存在 id 返回 HTTP 500</b><br>
 *       {@code assertAdminOnly} 仅判角色 → {@code listByIds} 返回空集合 → {@code joinIds} 为空 →
 *       MyBatis-Plus 3.5.8 的 {@code in("record_no", 空集合)} 生成 {@code record_no IN ()} →
 *       MySQL 语法错误 → 全局异常处理器兜底 <b>HTTP 500 + code=500</b>。
 *       这是真实的异常处理缺陷（预期应由业务层安全处理空集合，避免 SQL 异常），
 *       不是期望行为。本测试暂时断言 500 仅用于记录当前行为并防止回归成 403/200；
 *       后续修复生产代码时应同步更新该断言。</li>
 * </ul>
 *
 * <p><b>编码前修正的落实</b>
 * <ul>
 *   <li><b>E2 不存在记录的真实契约</b>（有明确代码依据）：
 *       管理员 {@code /counselingAppointment/delete} 删除不存在 id →
 *       {@code OwnershipGuard.assertOwnerOrAdmin} 在 {@code target==null} 时 {@code deny()} ⇒
 *       <b>HTTP 403 + code=403</b>；该断言符合当前权限守卫逻辑，保留。</li>
 *   <li><b>F3 字典缓存</b>：{@code /sysDictItem/save} 会重建并写回 {@code ServletContext.dictionaryMap}
 *       （JVM 级副作用，数据库事务回滚无法恢复）。本类在 save 前捕获原引用，finally 中恢复原状，
 *       并在结束后断言恢复为同一引用且不残留本测试新增的 dict_code。</li>
 *   <li><b>数据库隔离（只读审查修正）</b>：E1–E3 预约夹具与 G1/G2 会话夹具均不显式写主键，
 *       使用 {@code GeneratedKeyHolder} 取回数据库生成的自增主键再传给后续请求与断言，
 *       避免事务回滚后 {@code counseling_appointment} / {@code agent_conversation} 的
 *       AUTO_INCREMENT 计数器被高位主键污染。</li>
 *   <li><b>E3 真实 Tool 链路</b>：{@code /agent/chat} → Fake {@link AgentModel} 调用真实
 *       {@link AppointmentBookingTools#previewCancelAppointment} / {@link AppointmentBookingTools#confirmCancelAppointment}
 *       → 真实 Token 验签、Session 草稿、预约服务与数据库删除；Fake 不直接操作数据库。</li>
 *   <li><b>G1 /agent/chat</b>：Fake 直接实现 {@link AgentModel}（不经 Spring AI Advisor），
 *       因此该路径不产生 {@code agent_message} 行仅作为测试前提；本类只断言 HTTP 入口、身份、
 *       Fake 调用与会话创建，不把它写成真实模型运行时的消息持久化契约。</li>
 * </ul>
 *
 * <p><b>生产行为观察项（只登记，不固化为通过条件）</b>
 * <ol>
 *   <li>知识 / 通知 / 配置 / 字典的 {@code save/update} 无管理员守卫：只测管理员正向写入。</li>
 *   <li>测评答案保存无归属校验（{@code "学生id".equals(role)} 恒 false）：只用本人数据正向答题。</li>
 *   <li>Agent 会话接口未校验 {@code TABLE_STUDENT}：只验证学生身份下的归属。</li>
 *   <li>{@code logout} 不吊销 {@code auth_token}：只验证 HTTP Session 失效。</li>
 *   <li>多步写路径非原子（Controller 无 {@code @Transactional}）：保留登记，不改生产代码。</li>
 * </ol>
 */
@SpringBootTest(properties = "spring.ai.deepseek.api-key=test-only")
@AutoConfigureMockMvc
@Transactional
@DisplayName("Step33 六域 + Agent API 集成回归（19 项）")
class Step33ApiIntegrationTest {

    /** 与 AgentController#SESSION_PENDING_APPOINTMENT 一致（package-private，测试用字面量） */
    private static final String SESSION_PENDING_APPOINTMENT = "PENDING_APPOINTMENT_CONFIRMATION";

    /** 负数哨兵：自增主键恒为正数，确保该 id 永不与真实记录冲突 */
    private static final int MISSING_APPOINTMENT_ID = -1;
    private static final int MISSING_ASSESSMENT_RECORD_ID = -1;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private FakeAgentModel fakeAgentModel;
    @Autowired
    private WebApplicationContext webApplicationContext;

    // ================== 替身模型 ==================

    @TestConfiguration
    static class FakeAgentModelConfig {
        @Bean
        @Primary
        FakeAgentModel fakeAgentModel() {
            return new FakeAgentModel();
        }
    }

    /**
     * 直接实现 {@link AgentModel} 的替身：
     * <ul>
     *   <li>{@link Mode#NORMAL}：捕获入参并返回固定 answer（不请求真实 LLM）；</li>
     *   <li>{@link Mode#CANCEL_PREVIEW} / {@link Mode#CANCEL_CONFIRM}：通过 {@code tools} 中的真实
     *       {@link AppointmentBookingTools} 调用取消预览 / 确认，模拟模型的两轮工具选择。</li>
     * </ul>
     */
    static class FakeAgentModel implements AgentModel {

        enum Mode { NORMAL, CANCEL_PREVIEW, CANCEL_CONFIRM }

        Mode mode = Mode.NORMAL;
        Integer cancelAppointmentId;
        int invocations;
        String fixedAnswer = "s33-fake-answer";
        String lastSystemPrompt;
        String lastUserMessage;
        String lastAnswer;
        Object[] lastTools;
        Map<String, Object> lastToolContext;

        @Override
        public String answer(String systemPrompt, String userMessage, Object[] tools, Map<String, Object> toolContext) {
            this.lastSystemPrompt = systemPrompt;
            this.lastUserMessage = userMessage;
            this.lastTools = tools;
            this.lastToolContext = toolContext == null ? null : new LinkedHashMap<>(toolContext);
            this.invocations++;

            if (mode == Mode.NORMAL) {
                this.lastAnswer = fixedAnswer;
                return lastAnswer;
            }

            AppointmentBookingTools booking = null;
            for (Object tool : tools) {
                if (tool instanceof AppointmentBookingTools candidate) {
                    booking = candidate;
                }
            }
            if (booking == null) {
                throw new IllegalStateException("AppointmentBookingTools 未装配");
            }
            ToolContext ctx = new ToolContext(toolContext);
            if (mode == Mode.CANCEL_PREVIEW) {
                AppointmentPreviewResult result = booking.previewCancelAppointment(cancelAppointmentId, ctx);
                this.lastAnswer = result.success()
                        ? "取消预览：" + result.message()
                        : "取消预览失败：" + result.message();
            } else {
                AppointmentConfirmResult result = booking.confirmCancelAppointment(ctx);
                this.lastAnswer = result.success()
                        ? "取消结果：" + result.message()
                        : "取消失败：" + result.message();
            }
            return lastAnswer;
        }

        void reset() {
            mode = Mode.NORMAL;
            cancelAppointmentId = null;
            invocations = 0;
            lastSystemPrompt = null;
            lastUserMessage = null;
            lastAnswer = null;
            lastTools = null;
            lastToolContext = null;
        }
    }

    @BeforeEach
    void setUp() {
        fakeAgentModel.reset();
    }

    // ================== 域 A：登录与认证 ==================

    @Test
    @DisplayName("A1. 学生匿名注册 + 登录：字段落库、BCrypt 密码、auth_token、重复与空密码校验")
    void a1_studentRegisterAndLogin() throws Exception {
        String suffix = suffix();
        String username = "s33a1_" + suffix;
        String password = "pw" + suffix;
        String phone = "sp" + suffix;
        String idCard = "sid" + suffix;
        String email = username + "@test.local";

        Map<String, Object> register = new LinkedHashMap<>();
        register.put("username", username);
        register.put("password", password);
        register.put("name", "S33学生");
        register.put("phone", phone);
        register.put("idCardNo", idCard);
        register.put("gender", 1);
        register.put("email", email);
        register.put("avatarUrl", "avatar.png");

        Resp reg = postJson("/student/register", null, register);
        assertCode(reg, 0, "学生匿名注册");

        Map<String, Object> row = row("SELECT * FROM student WHERE username = ?", username);
        assertThat(row.get("name")).isEqualTo("S33学生");
        assertThat(row.get("phone")).isEqualTo(phone);
        assertThat(row.get("id_card_no")).isEqualTo(idCard);
        assertThat(((Number) row.get("gender")).intValue()).isEqualTo(1);
        assertThat(row.get("email")).isEqualTo(email);
        assertThat(row.get("avatar_url")).isEqualTo("avatar.png");
        String stored = (String) row.get("password");
        assertThat(stored).as("密码不得明文落库").isNotEqualTo(password);
        assertThat(PasswordHasher.matches(password, stored)).as("密码应为可校验的 BCrypt 哈希").isTrue();
        assertThat(row.get("created_at")).isNotNull();
        int newId = ((Number) row.get("id")).intValue();

        Resp login = toResp(mockMvc.perform(post("/student/login")
                        .param("username", username).param("password", password))
                .andReturn());
        assertCode(login, 0, "新注册学生登录");
        assertThat(login.body().path("token").asText()).isNotBlank();
        assertThat(login.body().path("role").asText()).isEqualTo("学生");
        assertThat(login.body().path("tableName").asText()).isEqualTo("student");
        assertThat(login.body().path("userId").asInt()).isEqualTo(newId);
        assertThat(count("SELECT COUNT(*) FROM auth_token WHERE user_id = ? AND user_type = 'student' AND role = '学生'", newId))
                .as("登录应新增/更新 auth_token 行").isEqualTo(1);

        // 重复 username（手机号/身份证号不同，确保只命中 username 唯一性）→ R.error code=500
        Map<String, Object> duplicate = new LinkedHashMap<>(register);
        duplicate.put("phone", "sp2" + suffix);
        duplicate.put("idCardNo", "sid2" + suffix);
        Resp dupResp = postJson("/student/register", null, duplicate);
        assertCode(dupResp, 500, "重复 username 注册");
        assertThat(count("SELECT COUNT(*) FROM student WHERE username = ?", username)).isEqualTo(1);

        // 空密码 → code=511，不落库
        String emptyUsername = "s33a1_empty_" + suffix;
        Map<String, Object> emptyPassword = new LinkedHashMap<>();
        emptyPassword.put("username", emptyUsername);
        emptyPassword.put("password", "");
        emptyPassword.put("name", "空密码");
        emptyPassword.put("phone", "sp3" + suffix);
        emptyPassword.put("idCardNo", "sid3" + suffix);
        Resp emptyResp = postJson("/student/register", null, emptyPassword);
        assertCode(emptyResp, 511, "空密码注册");
        assertThat(count("SELECT COUNT(*) FROM student WHERE username = ?", emptyUsername)).isZero();
    }

    @Test
    @DisplayName("A2. 咨询师匿名注册 + 登录：字段落库、BCrypt 密码、auth_token、重复 username")
    void a2_counselorRegisterAndLogin() throws Exception {
        String suffix = suffix();
        String username = "s33a2_" + suffix;
        String password = "cpw" + suffix;
        String phone = "cp" + suffix;
        String email = username + "@test.local";

        Map<String, Object> register = new LinkedHashMap<>();
        register.put("username", username);
        register.put("password", password);
        register.put("name", "S33咨询师");
        register.put("phone", phone);
        register.put("gender", 2);
        register.put("email", email);
        register.put("expertise", "S33擅长");
        register.put("resume", "S33履历");
        register.put("introduction", "S33介绍");
        register.put("avatarUrl", "cavatar.png");

        Resp reg = postJson("/counselor/register", null, register);
        assertCode(reg, 0, "咨询师匿名注册");

        Map<String, Object> row = row("SELECT * FROM counselor WHERE username = ?", username);
        assertThat(row.get("name")).isEqualTo("S33咨询师");
        assertThat(row.get("phone")).isEqualTo(phone);
        assertThat(((Number) row.get("gender")).intValue()).isEqualTo(2);
        assertThat(row.get("email")).isEqualTo(email);
        assertThat(row.get("expertise")).isEqualTo("S33擅长");
        assertThat(row.get("resume")).isEqualTo("S33履历");
        assertThat(row.get("introduction")).isEqualTo("S33介绍");
        String stored = (String) row.get("password");
        assertThat(stored).as("密码不得明文落库").isNotEqualTo(password);
        assertThat(PasswordHasher.matches(password, stored)).as("密码应为可校验的 BCrypt 哈希").isTrue();
        assertThat(row.get("created_at")).isNotNull();
        int newId = ((Number) row.get("id")).intValue();

        Resp login = toResp(mockMvc.perform(post("/counselor/login")
                        .param("username", username).param("password", password))
                .andReturn());
        assertCode(login, 0, "新注册咨询师登录");
        assertThat(login.body().path("token").asText()).isNotBlank();
        assertThat(login.body().path("role").asText()).isEqualTo("心理老师");
        assertThat(login.body().path("tableName").asText()).isEqualTo("counselor");
        assertThat(login.body().path("userId").asInt()).isEqualTo(newId);
        assertThat(count("SELECT COUNT(*) FROM auth_token WHERE user_id = ? AND user_type = 'counselor' AND role = '心理老师'", newId))
                .as("登录应新增/更新 auth_token 行").isEqualTo(1);

        // 重复 username（手机号不同）→ R.error code=500
        Map<String, Object> duplicate = new LinkedHashMap<>(register);
        duplicate.put("phone", "cp2" + suffix);
        Resp dupResp = postJson("/counselor/register", null, duplicate);
        assertCode(dupResp, 500, "重复 username 注册咨询师");
        assertThat(count("SELECT COUNT(*) FROM counselor WHERE username = ?", username)).isEqualTo(1);
    }

    @Test
    @DisplayName("A3. Session 身份一致性、跨角色 403、匿名 401、登出使 HttpSession 失效")
    void a3_sessionIdentityAndLogoutLifecycle() throws Exception {
        String studentToken = loginStudent("a1", "123456");
        String counselorToken = loginCounselor("a1", "123456");
        String adminToken = loginAdmin("admin", "admin");

        Resp studentSession = getReq("/student/session", studentToken);
        assertCode(studentSession, 0, "学生读取 /student/session");
        assertThat(studentSession.body().path("data").path("id").asInt()).isEqualTo(1);

        Resp counselorSession = getReq("/counselor/session", counselorToken);
        assertCode(counselorSession, 0, "咨询师读取 /counselor/session");
        assertThat(counselorSession.body().path("data").path("id").asInt()).isEqualTo(1);

        Resp adminSession = getReq("/adminUser/session", adminToken);
        assertCode(adminSession, 0, "管理员读取 /adminUser/session");
        // 种子数据 admin_user.id = 6（登录响应 userId 亦应为 6）
        assertThat(adminSession.body().path("data").path("id").asInt()).isEqualTo(6);

        // 跨角色读取另一方 session → 403
        assertForbidden(getReq("/counselor/session", studentToken), "学生读取咨询师 session");
        assertForbidden(getReq("/adminUser/session", studentToken), "学生读取管理员 session");

        // 匿名 → 既有契约 HTTP 200 + body.code=401
        assertUnauthenticated(getReq("/student/session", null), "匿名读取 /student/session");

        int tokenRowsBefore = count("SELECT COUNT(*) FROM auth_token WHERE token = ?", studentToken);
        MockHttpSession session = new MockHttpSession();
        MvcResult logoutResult = mockMvc.perform(get("/student/logout")
                        .header("Token", studentToken)
                        .session(session))
                .andReturn();
        Resp logout = toResp(logoutResult);
        assertCode(logout, 0, "学生登出");
        assertThat(logout.body().path("msg").asText()).isEqualTo("退出成功");
        assertThat(session.isInvalid()).as("登出后 HTTP Session 应失效").isTrue();
        // 观察项 5：logout 只 invalidate Session、不吊销 auth_token。
        // 这里只验证 DB 未被本接口改动，不把「同 token 仍可认证」固化为安全预期。
        assertThat(count("SELECT COUNT(*) FROM auth_token WHERE token = ?", studentToken))
                .as("登出不应改动 auth_token 表").isEqualTo(tokenRowsBefore);
    }

    // ================== 域 B：用户管理 ==================

    @Test
    @DisplayName("B1. 管理员创建学生（密码 BCrypt 123456）+ 重复 511 + 学生/咨询师 403")
    void b1_adminCreatesStudentAndRejectsNonAdmin() throws Exception {
        String adminToken = loginAdmin("admin", "admin");
        String studentToken = loginStudent("a1", "123456");
        String counselorToken = loginCounselor("a1", "123456");
        String suffix = suffix();

        String username = "s33b1_" + suffix;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("name", "S33创建学生");
        body.put("phone", "bp" + suffix);
        body.put("gender", 1);
        body.put("email", username + "@test.local");

        Resp save = postJson("/student/save", adminToken, body);
        assertCode(save, 0, "管理员创建学生");

        Map<String, Object> row = row("SELECT * FROM student WHERE username = ?", username);
        assertThat(row.get("name")).isEqualTo("S33创建学生");
        assertThat(row.get("phone")).isEqualTo("bp" + suffix);
        assertThat(((Number) row.get("gender")).intValue()).isEqualTo(1);
        assertThat(row.get("email")).isEqualTo(username + "@test.local");
        String stored = (String) row.get("password");
        assertThat(stored).as("管理端创建学生的初始密码不得明文").isNotEqualTo("123456");
        assertThat(PasswordHasher.matches("123456", stored)).as("初始密码应为 BCrypt(\"123456\")").isTrue();
        assertThat(row.get("created_at")).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM student WHERE username = ?", username)).isEqualTo(1);

        // 重复 username（手机号不同）→ code=511
        Map<String, Object> duplicate = new LinkedHashMap<>(body);
        duplicate.put("phone", "bp2" + suffix);
        Resp dupResp = postJson("/student/save", adminToken, duplicate);
        assertCode(dupResp, 511, "管理员重复创建学生");
        assertThat(count("SELECT COUNT(*) FROM student WHERE username = ?", username)).isEqualTo(1);

        // 学生 / 咨询师调用 → 403，且不落库
        String deniedByStudent = "s33b1_deny_s_" + suffix;
        Map<String, Object> studentAttempt = new LinkedHashMap<>();
        studentAttempt.put("username", deniedByStudent);
        studentAttempt.put("name", "越权");
        studentAttempt.put("phone", "bsp" + suffix);
        studentAttempt.put("gender", 1);
        studentAttempt.put("email", deniedByStudent + "@test.local");
        assertForbidden(postJson("/student/save", studentToken, studentAttempt), "学生调用 /student/save");
        assertThat(count("SELECT COUNT(*) FROM student WHERE username = ?", deniedByStudent)).isZero();

        String deniedByCounselor = "s33b1_deny_c_" + suffix;
        Map<String, Object> counselorAttempt = new LinkedHashMap<>();
        counselorAttempt.put("username", deniedByCounselor);
        counselorAttempt.put("name", "越权");
        counselorAttempt.put("phone", "bcp" + suffix);
        counselorAttempt.put("gender", 1);
        counselorAttempt.put("email", deniedByCounselor + "@test.local");
        assertForbidden(postJson("/student/save", counselorToken, counselorAttempt), "咨询师调用 /student/save");
        assertThat(count("SELECT COUNT(*) FROM student WHERE username = ?", deniedByCounselor)).isZero();
    }

    @Test
    @DisplayName("B2. 管理员创建/修改管理员账号：role 服务端固定、密码 BCrypt 123456、学生 403")
    void b2_adminUserCreateUpdateServerRestoresRole() throws Exception {
        String adminToken = loginAdmin("admin", "admin");
        String studentToken = loginStudent("a1", "123456");
        String suffix = suffix();

        String username = "s33b2_" + suffix;
        // 客户端伪造 role=学生 → 服务端必须落库为「管理员」
        Resp save = postJson("/adminUser/save", adminToken, Map.of("username", username, "role", "学生"));
        assertCode(save, 0, "管理员创建管理员账号");

        Map<String, Object> row = row("SELECT * FROM admin_user WHERE username = ?", username);
        int adminId = ((Number) row.get("id")).intValue();
        assertThat(row.get("role")).as("role 必须由服务端固定为管理员").isEqualTo("管理员");
        String stored = (String) row.get("password");
        assertThat(stored).as("初始密码不得明文").isNotEqualTo("123456");
        assertThat(PasswordHasher.matches("123456", stored)).as("初始密码应为 BCrypt(\"123456\")").isTrue();
        assertThat(row.get("created_at")).isNotNull();

        // update：伪造 role=学生，同时改 username 以证明更新确实执行；role 必须恢复库中现值
        String newUsername = "s33b2u_" + suffix;
        Resp update = postJson("/adminUser/update", adminToken,
                Map.of("id", adminId, "username", newUsername, "role", "学生"));
        assertCode(update, 0, "管理员修改管理员账号");
        Map<String, Object> afterUpdate = row("SELECT username, role FROM admin_user WHERE id = ?", adminId);
        assertThat(afterUpdate.get("username")).isEqualTo(newUsername);
        assertThat(afterUpdate.get("role")).as("update 必须恢复库中 role，防提权").isEqualTo("管理员");

        // 学生调用 save / update → 403
        String deniedUsername = "s33b2_deny_" + suffix;
        assertForbidden(postJson("/adminUser/save", studentToken,
                Map.of("username", deniedUsername, "role", "管理员")), "学生调用 /adminUser/save");
        assertThat(count("SELECT COUNT(*) FROM admin_user WHERE username = ?", deniedUsername)).isZero();

        String hackedUsername = "s33b2_hacked_" + suffix;
        assertForbidden(postJson("/adminUser/update", studentToken,
                Map.of("id", adminId, "username", hackedUsername, "role", "管理员")), "学生调用 /adminUser/update");
        Map<String, Object> afterDenied = row("SELECT username, role FROM admin_user WHERE id = ?", adminId);
        assertThat(afterDenied.get("username")).isEqualTo(newUsername);
        assertThat(afterDenied.get("role")).isEqualTo("管理员");
    }

    // ================== 域 C：测评 ==================

    @Test
    @DisplayName("C1. 学生创建测评记录：返回 id/uuid、字段落库、匿名 401 不落库")
    void c1_studentCreatesAssessmentRecord() throws Exception {
        String studentToken = loginStudent("a1", "123456");
        int before = count("SELECT COUNT(*) FROM assessment_record");

        assertUnauthenticated(postParams("/assessmentRecord/saveAssessmentRecord", null, Map.of("paperId", "1")),
                "匿名创建测评记录");
        assertThat(count("SELECT COUNT(*) FROM assessment_record")).as("匿名请求不得落库").isEqualTo(before);

        Resp create = postParams("/assessmentRecord/saveAssessmentRecord", studentToken, Map.of("paperId", "1"));
        assertCode(create, 0, "学生创建测评记录");
        // 控制器用 R.ok(map)，id/uuid 位于响应体根部（不是 data 下）
        int recordId = create.body().path("id").asInt();
        String uuid = create.body().path("uuid").asText();
        assertThat(recordId).isPositive();
        assertThat(uuid).isNotBlank();

        Map<String, Object> row = row("SELECT * FROM assessment_record WHERE id = ?", recordId);
        assertThat(((Number) row.get("student_id")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("paper_id")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("total_score")).intValue()).isZero();
        assertThat(row.get("record_no")).isEqualTo(uuid);
        assertThat(row.get("submitted_at")).isNotNull();
        assertThat(row.get("created_at")).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM assessment_record")).isEqualTo(before + 1);
    }

    @Test
    @DisplayName("C2. 保存测评答案：答对累加总分、答错写入错题表（本人数据正向链路）")
    void c2_assessmentAnswersUpdateScoreAndWrongQuestions() throws Exception {
        String studentToken = loginStudent("a1", "123456");

        // 独立准备：本测试自建测评记录，不依赖 C1
        Resp create = postParams("/assessmentRecord/saveAssessmentRecord", studentToken, Map.of("paperId", "1"));
        assertCode(create, 0, "C2 准备测评记录");
        int recordId = create.body().path("id").asInt();
        String recordNo = create.body().path("uuid").asText();

        int wrongTotalBefore = count("SELECT COUNT(*) FROM assessment_wrong_question WHERE student_id = 1");
        int wrongQ4Before = count("SELECT COUNT(*) FROM assessment_wrong_question "
                + "WHERE student_id = 1 AND paper_id = 1 AND question_id = 4 AND student_answer = 'A'");

        // ① 答对：question 4 正确答案 A，提交 A，score=5
        Map<String, Object> correctAnswer = new LinkedHashMap<>();
        correctAnswer.put("recordNo", recordNo);
        correctAnswer.put("studentId", 1);
        correctAnswer.put("questionId", 4);
        correctAnswer.put("studentAnswer", "A");
        correctAnswer.put("score", 5);
        Resp correct = postJsonWithParams("/assessmentAnswer/saveAssessmentAnswer", studentToken,
                Map.of("examrecordId", String.valueOf(recordId)), correctAnswer);
        assertCode(correct, 0, "保存正确答案");

        Map<String, Object> answer4 = row("SELECT * FROM assessment_answer "
                + "WHERE record_no = ? AND question_id = 4 ORDER BY id DESC LIMIT 1", recordNo);
        assertThat(((Number) answer4.get("student_id")).intValue()).isEqualTo(1);
        assertThat(answer4.get("student_answer")).isEqualTo("A");
        assertThat(((Number) answer4.get("score")).intValue()).isEqualTo(5);
        assertThat(answer4.get("created_at")).isNotNull();
        assertThat(count("SELECT total_score FROM assessment_record WHERE id = ?", recordId)).isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM assessment_wrong_question WHERE student_id = 1")).isEqualTo(wrongTotalBefore);
        assertThat(count("SELECT COUNT(*) FROM assessment_wrong_question "
                + "WHERE student_id = 1 AND paper_id = 1 AND question_id = 4 AND student_answer = 'A'")).isEqualTo(wrongQ4Before);

        // ② 答错：question 5 正确答案 B，提交 A，score=0 → 写错题表、总分保持 5
        int wrongQ5Before = count("SELECT COUNT(*) FROM assessment_wrong_question "
                + "WHERE student_id = 1 AND paper_id = 1 AND question_id = 5 AND student_answer = 'A'");
        Map<String, Object> wrongAnswer = new LinkedHashMap<>();
        wrongAnswer.put("recordNo", recordNo);
        wrongAnswer.put("studentId", 1);
        wrongAnswer.put("questionId", 5);
        wrongAnswer.put("studentAnswer", "A");
        wrongAnswer.put("score", 0);
        Resp wrong = postJsonWithParams("/assessmentAnswer/saveAssessmentAnswer", studentToken,
                Map.of("examrecordId", String.valueOf(recordId)), wrongAnswer);
        assertCode(wrong, 0, "保存错误答案");

        Map<String, Object> answer5 = row("SELECT * FROM assessment_answer "
                + "WHERE record_no = ? AND question_id = 5 ORDER BY id DESC LIMIT 1", recordNo);
        assertThat(((Number) answer5.get("student_id")).intValue()).isEqualTo(1);
        assertThat(answer5.get("student_answer")).isEqualTo("A");
        assertThat(((Number) answer5.get("score")).intValue()).isZero();
        assertThat(answer5.get("created_at")).isNotNull();

        assertThat(count("SELECT COUNT(*) FROM assessment_wrong_question "
                + "WHERE student_id = 1 AND paper_id = 1 AND question_id = 5 AND student_answer = 'A'"))
                .as("答错应新增 1 条错题").isEqualTo(wrongQ5Before + 1);
        assertThat(count("SELECT COUNT(*) FROM assessment_wrong_question WHERE student_id = 1"))
                .isEqualTo(wrongTotalBefore + 1);
        assertThat(count("SELECT total_score FROM assessment_record WHERE id = ?", recordId)).isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM assessment_answer WHERE record_no = ?", recordNo)).isEqualTo(2);
    }

    @Test
    @DisplayName("C3. addUnsaved：为未作答题目补齐 5 条答案 + 5 条错题，二次调用幂等")
    void c3_addUnsavedCompletesMissingQuestionsIdempotently() throws Exception {
        String studentToken = loginStudent("a1", "123456");

        // 独立准备：本测试自建空记录
        Resp create = postParams("/assessmentRecord/saveAssessmentRecord", studentToken, Map.of("paperId", "1"));
        assertCode(create, 0, "C3 准备测评记录");
        String recordNo = create.body().path("uuid").asText();
        assertThat(count("SELECT COUNT(*) FROM assessment_answer WHERE record_no = ?", recordNo)).isZero();

        int wrongTotalBefore = count("SELECT COUNT(*) FROM assessment_wrong_question WHERE student_id = 1");
        Integer maxWrongId = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(id), 0) FROM assessment_wrong_question", Integer.class);
        int maxWrongIdBefore = maxWrongId == null ? 0 : maxWrongId;

        Map<String, String> params = Map.of("paperId", "1", "recordNo", recordNo);
        Resp first = postParams("/assessmentAnswer/addUnsaved", studentToken, params);
        assertCode(first, 0, "addUnsaved 首次调用");

        // 5 条答案：全部为当前学生、未作答、0 分
        assertThat(count("SELECT COUNT(*) FROM assessment_answer WHERE record_no = ?", recordNo)).isEqualTo(5);
        List<Map<String, Object>> answers = jdbcTemplate.queryForList(
                "SELECT * FROM assessment_answer WHERE record_no = ? ORDER BY question_id", recordNo);
        assertThat(answers).hasSize(5);
        for (Map<String, Object> answer : answers) {
            assertThat(((Number) answer.get("student_id")).intValue()).isEqualTo(1);
            assertThat(answer.get("student_answer")).isEqualTo("未作答");
            assertThat(((Number) answer.get("score")).intValue()).isZero();
            assertThat(answer.get("created_at")).isNotNull();
        }
        assertThat(answers.stream().map(a -> ((Number) a.get("question_id")).intValue()).toList())
                .containsExactly(1, 2, 3, 4, 5);

        // 5 条错题：paper_id=1、未作答（按 student_id/paper_id 收窄范围，降低并发写入干扰）
        List<Map<String, Object>> wrongRows = jdbcTemplate.queryForList(
                "SELECT * FROM assessment_wrong_question WHERE id > ? AND student_id = 1 AND paper_id = 1 "
                        + "ORDER BY question_id", maxWrongIdBefore);
        assertThat(wrongRows).hasSize(5);
        for (Map<String, Object> w : wrongRows) {
            assertThat(((Number) w.get("student_id")).intValue()).isEqualTo(1);
            assertThat(((Number) w.get("paper_id")).intValue()).isEqualTo(1);
            assertThat(w.get("student_answer")).isEqualTo("未作答");
            assertThat(w.get("answered_at")).isNotNull();
            assertThat(w.get("created_at")).isNotNull();
        }
        assertThat(wrongRows.stream().map(w -> ((Number) w.get("question_id")).intValue()).toList())
                .containsExactly(1, 2, 3, 4, 5);
        assertThat(count("SELECT COUNT(*) FROM assessment_wrong_question WHERE student_id = 1"))
                .isEqualTo(wrongTotalBefore + 5);

        // 二次调用幂等：两表均不再新增
        Resp second = postParams("/assessmentAnswer/addUnsaved", studentToken, params);
        assertCode(second, 0, "addUnsaved 二次调用");
        assertThat(count("SELECT COUNT(*) FROM assessment_answer WHERE record_no = ?", recordNo)).isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM assessment_wrong_question WHERE id > ? AND student_id = 1 AND paper_id = 1",
                maxWrongIdBefore)).isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM assessment_wrong_question WHERE student_id = 1"))
                .isEqualTo(wrongTotalBefore + 5);
    }

    @Test
    @DisplayName("C4. 管理员删除测评记录：学生 403、管理员级联删 answer+record、不存在 id（已知缺陷：当前返回 500）")
    void c4_adminDeleteAssessmentRecordCascadeAndNonExistentContract() throws Exception {
        String adminToken = loginAdmin("admin", "admin");
        String studentToken = loginStudent("a1", "123456");

        // 独立准备：API 自建记录 + 1 条答案
        Resp create = postParams("/assessmentRecord/saveAssessmentRecord", studentToken, Map.of("paperId", "1"));
        assertCode(create, 0, "C4 准备测评记录");
        int recordId = create.body().path("id").asInt();
        String recordNo = create.body().path("uuid").asText();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("recordNo", recordNo);
        answer.put("studentId", 1);
        answer.put("questionId", 4);
        answer.put("studentAnswer", "A");
        answer.put("score", 5);
        assertCode(postJsonWithParams("/assessmentAnswer/saveAssessmentAnswer", studentToken,
                Map.of("examrecordId", String.valueOf(recordId)), answer), 0, "C4 准备答案");
        assertThat(count("SELECT COUNT(*) FROM assessment_record WHERE id = ?", recordId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM assessment_answer WHERE record_no = ?", recordNo)).isEqualTo(1);

        // ① 学生删除 → 403，记录与答案均保留
        assertForbidden(postJson("/assessmentRecord/deleteAssessmentRecord", studentToken, List.of(recordId)),
                "学生删除测评记录");
        assertThat(count("SELECT COUNT(*) FROM assessment_record WHERE id = ?", recordId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM assessment_answer WHERE record_no = ?", recordNo)).isEqualTo(1);

        // ② 管理员删除 → 200 + code=0，先删 answer（按 record_no）再删 record
        assertCode(postJson("/assessmentRecord/deleteAssessmentRecord", adminToken, List.of(recordId)),
                0, "管理员删除测评记录");
        assertThat(count("SELECT COUNT(*) FROM assessment_record WHERE id = ?", recordId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM assessment_answer WHERE record_no = ?", recordNo)).isZero();

        // ③ 管理员删除不存在 id → 已知缺陷（非预期业务契约）：当前返回 HTTP 500 + code=500。
        // 依据：assertAdminOnly 仅判角色；listByIds 为空 → joinIds 为空 →
        // MyBatis-Plus 3.5.8 的 in("record_no", 空集合) 生成 record_no IN () → MySQL 语法错误 → 全局处理器兜底 500。
        // 预期应由业务层安全处理空集合、避免 SQL 异常；本轮不修生产代码，
        // 此断言仅记录当前缺陷行为并防止回归成 403/200，后续修复后需同步更新本断言。
        int recordsBefore = count("SELECT COUNT(*) FROM assessment_record");
        int answersBefore = count("SELECT COUNT(*) FROM assessment_answer");
        assertThat(count("SELECT COUNT(*) FROM assessment_record WHERE id = ?", MISSING_ASSESSMENT_RECORD_ID)).isZero();

        Resp missing = postJson("/assessmentRecord/deleteAssessmentRecord", adminToken, List.of(MISSING_ASSESSMENT_RECORD_ID));
        assertThat(missing.status()).as("已知缺陷（C4 空集合 SQL 异常）：当前实际返回 HTTP 500，非预期业务契约").isEqualTo(500);
        assertThat(missing.body().path("code").asInt()).as("已知缺陷（C4 空集合 SQL 异常）：当前 body.code=500").isEqualTo(500);
        assertThat(count("SELECT COUNT(*) FROM assessment_record")).isEqualTo(recordsBefore);
        assertThat(count("SELECT COUNT(*) FROM assessment_answer")).isEqualTo(answersBefore);
        assertThat(count("SELECT COUNT(*) FROM assessment_record WHERE id = ?", MISSING_ASSESSMENT_RECORD_ID)).isZero();
    }

    // ================== 域 D：知识 ==================

    @Test
    @DisplayName("D1. 知识文章保存/更新/公开列表：字段落库、重复 511、仅 id 更新 400")
    void d1_knowledgeArticleSaveUpdateListVisibility() throws Exception {
        String adminToken = loginAdmin("admin", "admin");
        String suffix = suffix();
        String title = "S33知识_" + suffix;
        int before = count("SELECT COUNT(*) FROM knowledge_article");

        Resp save = postJson("/knowledgeArticle/save", adminToken,
                Map.of("title", title, "category", 1, "content", "v1"));
        assertCode(save, 0, "管理员保存知识文章");
        assertThat(count("SELECT COUNT(*) FROM knowledge_article")).isEqualTo(before + 1);

        Map<String, Object> row = row("SELECT * FROM knowledge_article WHERE title = ? AND category = 1 "
                + "ORDER BY id DESC LIMIT 1", title);
        int articleId = ((Number) row.get("id")).intValue();
        assertThat(row.get("content")).isEqualTo("v1");
        assertThat(row.get("published_at")).isNotNull();
        assertThat(row.get("created_at")).isNotNull();

        // 匿名公开列表可见新文章
        Resp publicList = getReq("/knowledgeArticle/list?page=1&limit=100", null);
        assertCode(publicList, 0, "匿名查询知识列表");
        assertThat(containsNodeId(publicList.body().path("data").path("list"), articleId))
                .as("匿名 /knowledgeArticle/list 应包含新文章").isTrue();

        // 更新 content（同 title+category + 自身 id，不判重）
        Resp update = postJson("/knowledgeArticle/update", adminToken,
                Map.of("id", articleId, "title", title, "category", 1, "content", "v2"));
        assertCode(update, 0, "管理员更新知识文章");
        assertThat(row("SELECT content FROM knowledge_article WHERE id = ?", articleId).get("content"))
                .isEqualTo("v2");
        assertThat(count("SELECT COUNT(*) FROM knowledge_article")).isEqualTo(before + 1);

        // 同 title+category 再 save → 511，不新增
        Resp duplicate = postJson("/knowledgeArticle/save", adminToken,
                Map.of("title", title, "category", 1, "content", "v3"));
        assertCode(duplicate, 511, "同 title+category 重复保存");
        assertThat(count("SELECT COUNT(*) FROM knowledge_article")).isEqualTo(before + 1);

        // 仅传 id 的 update → UpdateGuard 空更新 400，内容不变
        Resp emptyUpdate = postJson("/knowledgeArticle/update", adminToken, Map.of("id", articleId));
        assertThat(emptyUpdate.status()).as("仅 id 更新：HTTP 400").isEqualTo(400);
        assertThat(emptyUpdate.body().path("code").asInt()).isEqualTo(400);
        assertThat(row("SELECT content FROM knowledge_article WHERE id = ?", articleId).get("content"))
                .isEqualTo("v2");
    }

    @Test
    @DisplayName("D2. 知识文章删除权限：学生 403、匿名 401、管理员 200 删除")
    void d2_knowledgeArticleDeleteAdminOnly() throws Exception {
        String adminToken = loginAdmin("admin", "admin");
        String studentToken = loginStudent("a1", "123456");
        String suffix = suffix();
        String title = "S33知识D2_" + suffix;

        // 独立准备：本测试自建文章
        assertCode(postJson("/knowledgeArticle/save", adminToken,
                Map.of("title", title, "category", 1, "content", "d2")), 0, "D2 准备知识文章");
        int articleId = ((Number) row("SELECT id FROM knowledge_article WHERE title = ? AND category = 1 "
                + "ORDER BY id DESC LIMIT 1", title).get("id")).intValue();

        assertForbidden(postJson("/knowledgeArticle/delete", studentToken, List.of(articleId)),
                "学生删除知识文章");
        assertThat(count("SELECT COUNT(*) FROM knowledge_article WHERE id = ?", articleId)).isEqualTo(1);

        assertUnauthenticated(postJson("/knowledgeArticle/delete", null, List.of(articleId)),
                "匿名删除知识文章");
        assertThat(count("SELECT COUNT(*) FROM knowledge_article WHERE id = ?", articleId)).isEqualTo(1);

        assertCode(postJson("/knowledgeArticle/delete", adminToken, List.of(articleId)),
                0, "管理员删除知识文章");
        assertThat(count("SELECT COUNT(*) FROM knowledge_article WHERE id = ?", articleId)).isZero();
    }

    // ================== 域 E：预约 ==================

    @Test
    @DisplayName("E1. 学生 2 修改学生 1 的预约 → 403，记录无变化")
    void e1_studentCannotUpdateOthersAppointment() throws Exception {
        String student2Token = loginStudent("a2", "123456");
        int appointmentId = insertAppointment(1, 1, LocalDate.of(2099, 1, 1), 1);
        Map<String, Object> before = row("SELECT * FROM counseling_appointment WHERE id = ?", appointmentId);

        Resp resp = postJson("/counselingAppointment/update", student2Token,
                Map.of("id", appointmentId, "status", 2));
        assertForbidden(resp, "学2 越权修改学1 预约");

        Map<String, Object> after = row("SELECT * FROM counseling_appointment WHERE id = ?", appointmentId);
        assertThat(after).as("越权请求不得改动任何字段").isEqualTo(before);
        assertThat(((Number) after.get("status")).intValue()).isEqualTo(1);
        assertThat(((Number) after.get("student_id")).intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("E2. 预约删除：学2 删学1 → 403、管理员删不存在 → 403、本人/管理员删除 → 200")
    void e2_appointmentDeleteOwnershipAndMissingRecordContract() throws Exception {
        String student1Token = loginStudent("a1", "123456");
        String student2Token = loginStudent("a2", "123456");
        String adminToken = loginAdmin("admin", "admin");

        int appointmentA = insertAppointment(1, 1, LocalDate.of(2099, 1, 2), 2);
        int appointmentB = insertAppointment(1, 1, LocalDate.of(2099, 1, 2), 3);
        assertThat(appointmentCount(appointmentA)).isEqualTo(1);
        assertThat(appointmentCount(appointmentB)).isEqualTo(1);
        assertThat(appointmentCount(MISSING_APPOINTMENT_ID)).isZero();

        // ① 学2 删除学1 的预约 → 403，记录保留
        assertForbidden(postJson("/counselingAppointment/delete", student2Token, List.of(appointmentA)),
                "学2 删除学1 预约");
        assertThat(appointmentCount(appointmentA)).isEqualTo(1);

        // ② 管理员删除不存在 id → OwnershipGuard.assertOwnerOrAdmin(target==null) → 403
        assertForbidden(postJson("/counselingAppointment/delete", adminToken, List.of(MISSING_APPOINTMENT_ID)),
                "管理员删除不存在预约");
        assertThat(appointmentCount(MISSING_APPOINTMENT_ID)).isZero();
        assertThat(appointmentCount(appointmentA)).isEqualTo(1);
        assertThat(appointmentCount(appointmentB)).isEqualTo(1);

        // ③ 学1 删除本人预约 → 200
        assertCode(postJson("/counselingAppointment/delete", student1Token, List.of(appointmentA)),
                0, "学1 删除本人预约");
        assertThat(appointmentCount(appointmentA)).isZero();

        // ④ 管理员删除预约 → 200
        assertCode(postJson("/counselingAppointment/delete", adminToken, List.of(appointmentB)),
                0, "管理员删除预约");
        assertThat(appointmentCount(appointmentB)).isZero();
    }

    @Test
    @DisplayName("E3. 取消预约 HTTP 闭环：/agent/chat → Fake → 真实 previewCancel/confirmCancel → 删库")
    void e3_cancelAppointmentEndToEndViaAgentChatTools() throws Exception {
        String student1Token = loginStudent("a1", "123456");
        int appointmentId = insertAppointment(1, 1, LocalDate.of(2099, 2, 1), 4);
        assertThat(appointmentCount(appointmentId)).isEqualTo(1);

        // 第 1 轮：Fake 调用真实 previewCancelAppointment（只写 Session 草稿，不删库）
        fakeAgentModel.reset();
        fakeAgentModel.mode = FakeAgentModel.Mode.CANCEL_PREVIEW;
        fakeAgentModel.cancelAppointmentId = appointmentId;
        MockHttpSession session = new MockHttpSession();

        Resp first = postJsonSession("/agent/chat", student1Token, session, Map.of("message", "帮我取消我的预约"));
        assertCode(first, 0, "E3 第 1 轮 /agent/chat");
        assertThat(first.body().path("answer").asText()).contains("取消预约预览").contains("尚未删除");
        assertThat(first.body().path("conversationId").asLong()).isPositive();
        assertThat(fakeAgentModel.invocations).isEqualTo(1);
        assertThat(appointmentCount(appointmentId)).as("预览不得删库").isEqualTo(1);

        Object rawDraft = session.getAttribute(SESSION_PENDING_APPOINTMENT);
        assertThat(rawDraft).as("预览后 Session 应写入待确认取消草稿").isInstanceOf(PendingAppointmentDraft.class);
        PendingAppointmentDraft draft = (PendingAppointmentDraft) rawDraft;
        assertThat(draft.issuedToken()).isNotBlank();
        assertThat(draft.sessionToken()).isNotBlank();
        assertThat(draft.consumed()).isFalse();

        // 第 2 轮：Fake 调用真实 confirmCancelAppointment（验签 → 原子消费草稿 → 条件删除 → 删 1 行）
        fakeAgentModel.mode = FakeAgentModel.Mode.CANCEL_CONFIRM;
        Resp second = postJsonSession("/agent/chat", student1Token, session, Map.of("message", "确认取消"));
        assertCode(second, 0, "E3 第 2 轮 /agent/chat");
        assertThat(second.body().path("answer").asText()).contains("预约已取消");
        assertThat(fakeAgentModel.invocations).isEqualTo(2);
        assertThat(appointmentCount(appointmentId)).as("确认后应物理删除预约").isZero();
        assertThat(session.getAttribute(SESSION_PENDING_APPOINTMENT)).as("确认成功后必须清理草稿").isNull();
        assertThat(draft.consumed()).as("真实 Tool 应原子消费共享草稿").isTrue();
    }

    // ================== 域 F：管理端（通知 / 配置 / 字典） ==================

    @Test
    @DisplayName("F1. 通知保存/公开列表/删除权限：管理员写入、匿名可见、学生删 403、管理员删 200")
    void f1_notificationSaveListDeleteAndAdminOnlyDelete() throws Exception {
        String adminToken = loginAdmin("admin", "admin");
        String studentToken = loginStudent("a1", "123456");
        String suffix = suffix();
        String title = "S33通知_" + suffix;
        int before = count("SELECT COUNT(*) FROM notification");

        assertCode(postJson("/notification/save", adminToken,
                Map.of("title", title, "category", 1, "content", "notice-v1")), 0, "管理员保存通知");
        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(before + 1);

        Map<String, Object> row = row("SELECT * FROM notification WHERE title = ? AND category = 1 "
                + "ORDER BY id DESC LIMIT 1", title);
        int notificationId = ((Number) row.get("id")).intValue();
        assertThat(row.get("content")).isEqualTo("notice-v1");
        assertThat(row.get("published_at")).isNotNull();
        assertThat(row.get("created_at")).isNotNull();

        Resp publicList = getReq("/notification/list?page=1&limit=100", null);
        assertCode(publicList, 0, "匿名查询通知列表");
        assertThat(containsNodeId(publicList.body().path("data").path("list"), notificationId))
                .as("匿名 /notification/list 应包含新通知").isTrue();

        assertForbidden(postJson("/notification/delete", studentToken, List.of(notificationId)),
                "学生删除通知");
        assertThat(count("SELECT COUNT(*) FROM notification WHERE id = ?", notificationId)).isEqualTo(1);

        assertCode(postJson("/notification/delete", adminToken, List.of(notificationId)),
                0, "管理员删除通知");
        assertThat(count("SELECT COUNT(*) FROM notification WHERE id = ?", notificationId)).isZero();
    }

    @Test
    @DisplayName("F2. 配置保存/更新/公开列表/删除：v1→v2、仅 id 更新 400、学生删 403、管理员删 200")
    void f2_configSaveUpdateDeleteAndPublicList() throws Exception {
        String adminToken = loginAdmin("admin", "admin");
        String studentToken = loginStudent("a1", "123456");
        String suffix = suffix();
        String key = "s33_cfg_" + suffix;

        assertCode(postJson("/config/save", adminToken, Map.of("configKey", key, "configValue", "v1")),
                0, "管理员保存配置");
        Map<String, Object> row = row("SELECT id, config_value FROM sys_config WHERE config_key = ?", key);
        long configId = ((Number) row.get("id")).longValue();
        assertThat(row.get("config_value")).isEqualTo("v1");

        Resp publicList = getReq("/config/list?page=1&limit=100", null);
        assertCode(publicList, 0, "匿名查询配置列表");
        assertThat(containsNodeText(publicList.body().path("data").path("list"), "configKey", key))
                .as("匿名 /config/list 应包含新配置").isTrue();

        assertCode(postJson("/config/update", adminToken,
                Map.of("id", configId, "configKey", key, "configValue", "v2")), 0, "管理员更新配置");
        assertThat(row("SELECT config_value FROM sys_config WHERE id = ?", configId).get("config_value"))
                .isEqualTo("v2");

        Resp emptyUpdate = postJson("/config/update", adminToken, Map.of("id", configId));
        assertThat(emptyUpdate.status()).as("仅 id 更新配置：HTTP 400").isEqualTo(400);
        assertThat(emptyUpdate.body().path("code").asInt()).isEqualTo(400);
        assertThat(row("SELECT config_value FROM sys_config WHERE id = ?", configId).get("config_value"))
                .isEqualTo("v2");

        assertForbidden(postJson("/config/delete", studentToken, List.of(configId)), "学生删除配置");
        assertThat(count("SELECT COUNT(*) FROM sys_config WHERE id = ?", configId)).isEqualTo(1);

        assertCode(postJson("/config/delete", adminToken, List.of(configId)), 0, "管理员删除配置");
        assertThat(count("SELECT COUNT(*) FROM sys_config WHERE id = ?", configId)).isZero();
    }

    @Test
    @DisplayName("F3. 字典项保存/删除：缓存刷新可观测、学生删 403、管理员删 200；结束恢复字典缓存")
    void f3_dictItemSaveDeleteAndRestoreCache() throws Exception {
        String adminToken = loginAdmin("admin", "admin");
        String studentToken = loginStudent("a1", "123456");
        String suffix = suffix();
        String dictCode = "s33dict_" + suffix;
        String itemName = "S33项_" + suffix;

        ServletContext servletContext = webApplicationContext.getServletContext();
        Object originalCache = servletContext.getAttribute("dictionaryMap");

        try {
            Map<String, Object> dictBody = new LinkedHashMap<>();
            dictBody.put("dictCode", dictCode);
            dictBody.put("dictName", "S33字典");
            dictBody.put("itemCode", 90);
            dictBody.put("itemName", itemName);
            dictBody.put("parentId", 0);
            dictBody.put("remark", "s33");
            Resp save = postJson("/sysDictItem/save", adminToken, dictBody);
            assertCode(save, 0, "管理员保存字典项");

            Map<String, Object> row = row("SELECT * FROM sys_dict_item WHERE dict_code = ? AND item_name = ?",
                    dictCode, itemName);
            long dictId = ((Number) row.get("id")).longValue();
            assertThat(row.get("created_at")).isNotNull();
            assertThat(count("SELECT COUNT(*) FROM sys_dict_item WHERE id = ?", dictId)).isEqualTo(1);

            // save 会重建并写回 ServletContext.dictionaryMap（JVM 级副作用）
            Object cacheObj = servletContext.getAttribute("dictionaryMap");
            assertThat(cacheObj).as("save 后应刷新并写回 dictionaryMap").isInstanceOf(Map.class);
            Object perDict = ((Map<?, ?>) cacheObj).get(dictCode);
            assertThat(perDict).isInstanceOf(Map.class);
            assertThat(((Map<?, ?>) perDict).get(90)).as("缓存内应包含新增字典项").isEqualTo(itemName);

            assertForbidden(postJson("/sysDictItem/delete", studentToken, List.of(dictId)),
                    "学生删除字典项");
            assertThat(count("SELECT COUNT(*) FROM sys_dict_item WHERE id = ?", dictId)).isEqualTo(1);

            assertCode(postJson("/sysDictItem/delete", adminToken, List.of(dictId)),
                    0, "管理员删除字典项");
            assertThat(count("SELECT COUNT(*) FROM sys_dict_item WHERE id = ?", dictId)).isZero();
        } finally {
            // 事务回滚无法恢复 ServletContext 缓存 → 主动恢复测试前原状（null 则移除属性）
            if (originalCache == null) {
                servletContext.removeAttribute("dictionaryMap");
            } else {
                servletContext.setAttribute("dictionaryMap", originalCache);
            }
        }

        assertThat(servletContext.getAttribute("dictionaryMap"))
                .as("F3 结束必须恢复字典缓存为测试前原引用")
                .isSameAs(originalCache);
        if (originalCache instanceof Map<?, ?> originalMap) {
            assertThat(originalMap.containsKey(dictCode))
                    .as("恢复后的缓存不得残留本测试新增的 dict_code")
                    .isFalse();
        }
    }

    // ================== 域 G：Agent 会话 ==================

    @Test
    @DisplayName("G1. 会话消息查询与归属隔离（本人 200/他人 403/不存在 403/匿名 401）+ Fake /agent/chat 入口")
    void g1_agentConversationMessagesOwnershipAndChatEntry() throws Exception {
        String student1Token = loginStudent("a1", "123456");
        String student2Token = loginStudent("a2", "123456");

        // 独立夹具：student 1 的会话（主键由数据库生成）+ 2 条消息
        long conversationG1 = insertConversation(1, "s33-g1-fixture-" + suffix());
        insertMessage(conversationG1, "user", "fixture-user-content");
        insertMessage(conversationG1, "assistant", "fixture-assistant-content");
        int convCountBefore = count("SELECT COUNT(*) FROM agent_conversation WHERE id = ?", conversationG1);
        int msgCountBefore = count("SELECT COUNT(*) FROM agent_message WHERE conversation_id = ?", conversationG1);

        // ① 学1 查询本人会话消息 → 200，按 id 升序返回 {id, role, content, createdAt}
        Resp own = getReq("/agent/conversations/" + conversationG1 + "/messages", student1Token);
        assertCode(own, 0, "学1 查询本人会话消息");
        assertThat(own.body().path("conversationId").asLong()).isEqualTo(conversationG1);
        JsonNode data = own.body().path("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isEqualTo(2);
        JsonNode first = data.get(0);
        JsonNode second = data.get(1);
        assertThat(first.path("role").asText()).isEqualTo("user");
        assertThat(first.path("content").asText()).isEqualTo("fixture-user-content");
        assertThat(second.path("role").asText()).isEqualTo("assistant");
        assertThat(second.path("content").asText()).isEqualTo("fixture-assistant-content");
        assertThat(first.path("id").asLong()).isLessThan(second.path("id").asLong());
        assertThat(first.has("id") && first.has("role") && first.has("content") && first.has("createdAt")).isTrue();
        assertThat(second.has("id") && second.has("role") && second.has("content") && second.has("createdAt")).isTrue();

        // ② 学2 查询学1 会话 → 403
        assertForbidden(getReq("/agent/conversations/" + conversationG1 + "/messages", student2Token),
                "学2 查询学1 会话消息");

        // ③ 不存在会话 → 403（防存在性预言机）；负数哨兵不依赖并发时序，始终落在自增区间外
        long missingConversationId = -1L;
        assertThat(count("SELECT COUNT(*) FROM agent_conversation WHERE id = ?", missingConversationId)).isZero();
        assertForbidden(getReq("/agent/conversations/" + missingConversationId + "/messages", student1Token),
                "查询不存在会话消息");

        // ④ 匿名 → 401
        assertUnauthenticated(getReq("/agent/conversations/" + conversationG1 + "/messages", null),
                "匿名查询会话消息");

        // 查询不得写库
        assertThat(count("SELECT COUNT(*) FROM agent_conversation WHERE id = ?", conversationG1)).isEqualTo(convCountBefore);
        assertThat(count("SELECT COUNT(*) FROM agent_message WHERE conversation_id = ?", conversationG1)).isEqualTo(msgCountBefore);

        // ⑤ Fake /agent/chat：HTTP 入口、身份、Fake 调用与会话创建
        fakeAgentModel.reset();
        String chatMessage = "s33g1_chat_" + suffix();
        MockHttpSession session = new MockHttpSession();
        int conversationsBefore = count("SELECT COUNT(*) FROM agent_conversation");

        Resp chat = postJsonSession("/agent/chat", student1Token, session, Map.of("message", chatMessage));
        assertCode(chat, 0, "Fake 模型 /agent/chat");
        assertThat(chat.body().path("answer").asText()).isEqualTo(fakeAgentModel.fixedAnswer);
        assertThat(fakeAgentModel.invocations).isEqualTo(1);
        assertThat(fakeAgentModel.lastUserMessage).as("AgentService 拼接的输入应包含用户原消息").contains(chatMessage);
        assertThat(fakeAgentModel.lastSystemPrompt).isNotBlank();
        assertThat(fakeAgentModel.lastToolContext).isNotNull();
        assertThat(((Number) fakeAgentModel.lastToolContext.get(AgentIdentity.CTX_USER_ID)).intValue())
                .as("ToolContext 身份 userId 应来自登录态")
                .isEqualTo(1);
        assertThat(fakeAgentModel.lastToolContext.get(AgentIdentity.CTX_USER_TABLE))
                .as("ToolContext 身份域应为 student")
                .isEqualTo(AgentIdentity.TABLE_STUDENT);

        long conversationId = chat.body().path("conversationId").asLong();
        assertThat(conversationId).isPositive();
        assertThat(count("SELECT COUNT(*) FROM agent_conversation")).isEqualTo(conversationsBefore + 1);
        Map<String, Object> conversation = row("SELECT student_id, title FROM agent_conversation WHERE id = ?",
                conversationId);
        assertThat(((Number) conversation.get("student_id")).intValue()).isEqualTo(1);
        assertThat(conversation.get("title"))
                .isEqualTo(chatMessage.substring(0, Math.min(20, chatMessage.length())));
        // 测试前提（非持久化契约）：本类 FakeAgentModel 直接实现 AgentModel、不经过 Spring AI Advisor，
        // 因此该 Fake 路径不会产生 agent_message 行；真实模型运行时经 SpringAiAgentModel + Advisor 持久化。
    }

    @Test
    @DisplayName("G2. 会话删除：本人删除级联清消息（不影响其他会话），删除后查询消息 403")
    void g2_agentConversationDeleteCascadesAndRevokesAccess() throws Exception {
        String student1Token = loginStudent("a1", "123456");

        // 独立夹具：待删除会话 + 对照会话（主键均由数据库生成），同属 student 1
        long conversationG2 = insertConversation(1, "s33-g2-fixture-" + suffix());
        insertMessage(conversationG2, "user", "g2-user-content");
        insertMessage(conversationG2, "assistant", "g2-assistant-content");
        long conversationControl = insertConversation(1, "s33-g2-control-" + suffix());
        insertMessage(conversationControl, "user", "control-content");

        assertThat(count("SELECT COUNT(*) FROM agent_message WHERE conversation_id = ?", conversationG2)).isEqualTo(2);
        Resp beforeDelete = getReq("/agent/conversations/" + conversationG2 + "/messages", student1Token);
        assertCode(beforeDelete, 0, "删除前查询本人会话消息");
        assertThat(beforeDelete.body().path("data").size()).isEqualTo(2);

        // ① 学1 删除本人会话 → 200，消息与会话物理删除；对照会话不受影响
        assertCode(deleteReq("/agent/conversations/" + conversationG2, student1Token), 0, "学1 删除本人会话");
        assertThat(count("SELECT COUNT(*) FROM agent_conversation WHERE id = ?", conversationG2)).isZero();
        assertThat(count("SELECT COUNT(*) FROM agent_message WHERE conversation_id = ?", conversationG2)).isZero();
        assertThat(count("SELECT COUNT(*) FROM agent_conversation WHERE id = ?", conversationControl)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM agent_message WHERE conversation_id = ?", conversationControl)).isEqualTo(1);

        // ② 删除后访问该会话消息 → 403（不存在与无权统一 403）
        assertForbidden(getReq("/agent/conversations/" + conversationG2 + "/messages", student1Token),
                "删除后查询会话消息");
        // 对照会话仍可正常访问
        assertCode(getReq("/agent/conversations/" + conversationControl + "/messages", student1Token),
                0, "对照会话仍可访问");
    }

    // ================== helpers ==================

    private record Resp(int status, JsonNode body) {
    }

    private Resp toResp(MvcResult result) throws Exception {
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode body = raw.isBlank() ? objectMapper.nullNode() : objectMapper.readTree(raw);
        return new Resp(result.getResponse().getStatus(), body);
    }

    private Resp postJson(String path, String token, Object body) throws Exception {
        MockHttpServletRequestBuilder builder = post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (token != null) {
            builder.header("Token", token);
        }
        return toResp(mockMvc.perform(builder).andReturn());
    }

    private Resp postJsonSession(String path, String token, MockHttpSession session, Object body) throws Exception {
        MockHttpServletRequestBuilder builder = post(path)
                .session(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (token != null) {
            builder.header("Token", token);
        }
        return toResp(mockMvc.perform(builder).andReturn());
    }

    private Resp postJsonWithParams(String path, String token, Map<String, String> params, Object body) throws Exception {
        MockHttpServletRequestBuilder builder = post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (token != null) {
            builder.header("Token", token);
        }
        if (params != null) {
            params.forEach(builder::param);
        }
        return toResp(mockMvc.perform(builder).andReturn());
    }

    private Resp postParams(String path, String token, Map<String, String> params) throws Exception {
        MockHttpServletRequestBuilder builder = post(path);
        if (token != null) {
            builder.header("Token", token);
        }
        if (params != null) {
            params.forEach(builder::param);
        }
        return toResp(mockMvc.perform(builder).andReturn());
    }

    private Resp getReq(String path, String token) throws Exception {
        MockHttpServletRequestBuilder builder = get(path);
        if (token != null) {
            builder.header("Token", token);
        }
        return toResp(mockMvc.perform(builder).andReturn());
    }

    private Resp deleteReq(String path, String token) throws Exception {
        MockHttpServletRequestBuilder builder = delete(path);
        if (token != null) {
            builder.header("Token", token);
        }
        return toResp(mockMvc.perform(builder).andReturn());
    }

    private String loginStudent(String username, String password) throws Exception {
        Resp resp = toResp(mockMvc.perform(post("/student/login")
                .param("username", username).param("password", password)).andReturn());
        assertCode(resp, 0, "学生登录 " + username);
        return resp.body().path("token").asText();
    }

    private String loginCounselor(String username, String password) throws Exception {
        Resp resp = toResp(mockMvc.perform(post("/counselor/login")
                .param("username", username).param("password", password)).andReturn());
        assertCode(resp, 0, "咨询师登录 " + username);
        return resp.body().path("token").asText();
    }

    private String loginAdmin(String username, String password) throws Exception {
        Resp resp = toResp(mockMvc.perform(post("/adminUser/login")
                .param("username", username).param("password", password)).andReturn());
        assertCode(resp, 0, "管理员登录 " + username);
        return resp.body().path("token").asText();
    }

    private void assertCode(Resp resp, int expectedCode, String what) {
        assertThat(resp.status()).as("%s HTTP 状态", what).isEqualTo(200);
        assertThat(resp.body().path("code").asInt()).as("%s body.code", what).isEqualTo(expectedCode);
    }

    private void assertForbidden(Resp resp, String what) {
        assertThat(resp.status()).as("%s HTTP 状态", what).isEqualTo(403);
        assertThat(resp.body().path("code").asInt()).as("%s body.code", what).isEqualTo(403);
        assertThat(resp.body().path("msg").asText()).as("%s msg", what).isEqualTo("无权访问");
    }

    private void assertUnauthenticated(Resp resp, String what) {
        assertThat(resp.status()).as("%s HTTP 状态（未认证既有契约）", what).isEqualTo(200);
        assertThat(resp.body().path("code").asInt()).as("%s body.code", what).isEqualTo(401);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private Map<String, Object> row(String sql, Object... args) {
        return jdbcTemplate.queryForMap(sql, args);
    }

    /** 插入预约夹具，主键由数据库 AUTO_INCREMENT 生成（不显式指定高位 id，避免污染自增计数器） */
    private int insertAppointment(int studentId, int status, LocalDate date, int slot) {
        String appointmentNo = "s33-" + suffix();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO counseling_appointment "
                            + "(appointment_no, counselor_id, student_id, appointment_date, time_slot, status, applied_at, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, NOW(), NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, appointmentNo);
            ps.setInt(2, 2);
            ps.setInt(3, studentId);
            ps.setDate(4, Date.valueOf(date));
            ps.setInt(5, slot);
            ps.setInt(6, status);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        assertThat(key).as("counseling_appointment 应返回自增主键").isNotNull();
        return key.intValue();
    }

    /** 插入会话夹具，主键由数据库 AUTO_INCREMENT 生成 */
    private long insertConversation(int studentId, String title) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO agent_conversation (student_id, title, created_at) VALUES (?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setInt(1, studentId);
            ps.setString(2, title);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        assertThat(key).as("agent_conversation 应返回自增主键").isNotNull();
        return key.longValue();
    }

    private void insertMessage(long conversationId, String role, String content) {
        jdbcTemplate.update("INSERT INTO agent_message (conversation_id, role, content, created_at) "
                + "VALUES (?, ?, ?, NOW())", conversationId, role, content);
    }

    private int appointmentCount(int id) {
        return count("SELECT COUNT(*) FROM counseling_appointment WHERE id = ?", id);
    }

    private static boolean containsNodeId(JsonNode list, long id) {
        if (list == null || !list.isArray()) {
            return false;
        }
        for (JsonNode node : list) {
            if (node.path("id").asLong() == id) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsNodeText(JsonNode list, String field, String value) {
        if (list == null || !list.isArray()) {
            return false;
        }
        for (JsonNode node : list) {
            if (value.equals(node.path(field).asText())) {
                return true;
            }
        }
        return false;
    }

    private static String suffix() {
        return Long.toString(System.nanoTime(), 36);
    }
}
