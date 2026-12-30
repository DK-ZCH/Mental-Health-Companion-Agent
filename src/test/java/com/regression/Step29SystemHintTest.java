package com.regression;

import com.agent.AgentModel;
import com.agent.AgentPrompts;
import com.agent.AppointmentConfirmToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 29：Controller System Hint 按服务端有效凭证动作分流（模型不参与动作选择）。
 */
@SpringBootTest(properties = "spring.ai.deepseek.api-key=test-only")
@AutoConfigureMockMvc
@DisplayName("Step 29 / System Hint 动作分流")
class Step29SystemHintTest {

    private static final int STUDENT_1 = 1;
    private static final String SESSION_KEY = "PENDING_APPOINTMENT_CONFIRMATION";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AppointmentConfirmToken tokenService;
    @Autowired
    private HintProbeModel model;

    @TestConfiguration
    static class HintConfig {
        @Bean
        @Primary
        HintProbeModel hintProbeModel() {
            return new HintProbeModel();
        }
    }

    static class HintProbeModel implements AgentModel {
        String lastSystemPrompt;
        @Override
        public String answer(String systemPrompt, String userMessage, Object[] tools,
                             Map<String, Object> toolContext) {
            this.lastSystemPrompt = systemPrompt;
            return "已收到（仅探测 System Hint）";
        }
    }

    /** 只取 System Hint 追加段（去掉 AgentPrompts.SYSTEM 基础常量），避免第 18 条文本干扰断言 */
    private String hintSuffix() {
        assertThat(model.lastSystemPrompt).startsWith(AgentPrompts.SYSTEM);
        return model.lastSystemPrompt.substring(AgentPrompts.SYSTEM.length());
    }

    @Test
    @DisplayName("H1. 🔴 取消凭证 → 提示 confirmCancelAppointment，不提示创建确认")
    void cancelHint() throws Exception {
        String token = tokenService.issueCancel(STUDENT_1, 42);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SESSION_KEY, token);

        chat(session, "确认取消");

        String hint = hintSuffix();
        assertThat(hint).contains("confirmCancelAppointment")
                .contains("待确认的预约取消草稿")
                .doesNotContain("confirmAppointment（无需任何参数）");
    }

    @Test
    @DisplayName("H2. 🔴 创建凭证 → 提示 confirmAppointment，不提示取消确认")
    void createHint() throws Exception {
        String token = tokenService.issue(STUDENT_1, 2, LocalDate.now().plusDays(5), 1);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SESSION_KEY, token);

        chat(session, "确认");

        String hint = hintSuffix();
        assertThat(hint).contains("confirmAppointment（无需任何参数）")
                .contains("待确认的预约草稿")
                .doesNotContain("confirmCancelAppointment");
    }

    @Test
    @DisplayName("H3. 🔴 过期/篡改/他人凭证 → 不注入任何待确认提示")
    void invalidTokenNoHint() throws Exception {
        String expired = new AppointmentConfirmToken("step29-hint-secret", new ObjectMapper(), 0)
                .issueCancel(STUDENT_1, 42);
        MockHttpSession expiredSession = new MockHttpSession();
        expiredSession.setAttribute(SESSION_KEY, expired);
        chat(expiredSession, "确认");
        assertThat(hintSuffix()).isEmpty();

        String tampered = tokenService.issueCancel(STUDENT_1, 42) + "x";
        MockHttpSession tamperedSession = new MockHttpSession();
        tamperedSession.setAttribute(SESSION_KEY, tampered);
        chat(tamperedSession, "确认");
        assertThat(hintSuffix()).isEmpty();

        String otherUser = tokenService.issueCancel(999, 42);
        MockHttpSession otherSession = new MockHttpSession();
        otherSession.setAttribute(SESSION_KEY, otherUser);
        chat(otherSession, "确认");
        assertThat(hintSuffix()).isEmpty();
    }

    private JsonNode chat(MockHttpSession session, String message) throws Exception {
        String login = mockMvc.perform(post("/student/login")
                        .param("username", "a1").param("password", "123456"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String token = objectMapper.readTree(login).path("token").asText();
        String body = mockMvc.perform(post("/agent/chat")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", message)))
                        .header("Token", token))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }
}
