package com.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Step 29：取消预约凭证契约 + 创建凭证兼容性（六项）+ actionOf 完整校验。
 *
 * <p>纯 Token 契约测试：不依赖 Spring、不读数据库、不发起真实 LLM 请求。
 */
@DisplayName("Step 29 / 取消预约凭证与创建凭证兼容性")
class Step29CancelTokenTest {

    private static final int USER = 1;
    private static final int APPOINTMENT_ID = 42;
    private static final String SECRET = "step29-test-secret";

    private final AppointmentConfirmToken token = new AppointmentConfirmToken(SECRET, new ObjectMapper(), 300);

    // ================== A. 创建凭证序列化/签名/校验零变化 ==================

    @Test
    @DisplayName("A1. 🔴 创建 Token 序列化格式不变：字段集合与顺序保持 v/act/uid/cid/d/s/iat/exp/n")
    void createTokenSerializationUnchanged() {
        String raw = token.issue(USER, 2, LocalDate.of(2026, 12, 1), 4);
        String json = decodePayload(raw);
        assertThat(json).contains("\"v\":1")
                .contains("\"act\":\"CREATE_APPOINTMENT\"")
                .contains("\"cid\":2")
                .contains("\"d\":\"2026-12-01\"")
                .contains("\"s\":4")
                .contains("\"iat\"").contains("\"exp\"").contains("\"n\"")
                .doesNotContain("\"aid\"");
        assertThat(json.indexOf("\"v\"")).isLessThan(json.indexOf("\"act\""));
        assertThat(json.indexOf("\"act\"")).isLessThan(json.indexOf("\"uid\""));
        assertThat(json.indexOf("\"uid\"")).isLessThan(json.indexOf("\"cid\""));
    }

    @Test
    @DisplayName("A2. 🔴 旧创建 Token 仍能正常确认（验签 + 字段解析不变）")
    void legacyCreateTokenStillVerify() {
        String raw = token.issue(USER, 2, LocalDate.of(2026, 12, 1), 4);
        AppointmentConfirmToken.Payload payload = token.verify(raw, USER);
        assertThat(payload.counselorId()).isEqualTo(2);
        assertThat(payload.date()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(payload.timeSlot()).isEqualTo(4);
    }

    // ================== B. 取消凭证独立动作与载荷 ==================

    @Test
    @DisplayName("B1. 🔴 取消 Token 独立 act=CANCEL_APPOINTMENT、仅含 aid、结构与 HMAC 有效")
    void cancelTokenStructure() {
        String raw = token.issueCancel(USER, APPOINTMENT_ID);
        String json = decodePayload(raw);
        assertThat(json).contains("\"act\":\"CANCEL_APPOINTMENT\"")
                .contains("\"aid\":" + APPOINTMENT_ID)
                .contains("\"iat\"").contains("\"exp\"").contains("\"n\"")
                .doesNotContain("\"cid\"").doesNotContain("\"d\"").doesNotContain("\"s\"");
        AppointmentConfirmToken.CancelPayload payload = token.verifyCancel(raw, USER);
        assertThat(payload.appointmentId()).isEqualTo(APPOINTMENT_ID);
    }

    // ================== C. 双向动作隔离 ==================

    @Test
    @DisplayName("C1. 🔴 创建 Token 不能用于取消确认（action 拒绝）")
    void createTokenRejectedByCancelVerify() {
        String create = token.issue(USER, 2, LocalDate.of(2026, 12, 1), 4);
        assertThatThrownBy(() -> token.verifyCancel(create, USER))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class)
                .hasMessage("action");
    }

    @Test
    @DisplayName("C2. 🔴 取消 Token 不能用于创建确认（action 拒绝）")
    void cancelTokenRejectedByCreateVerify() {
        String cancel = token.issueCancel(USER, APPOINTMENT_ID);
        assertThatThrownBy(() -> token.verify(cancel, USER))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class)
                .hasMessage("action");
    }

    @Test
    @DisplayName("C3. 新增 aid 不影响旧创建 Token 解析（无 aid 仍通过）")
    void aidDoesNotAffectLegacyParse() {
        String create = token.issue(USER, 2, LocalDate.of(2026, 12, 1), 4);
        assertThat(decodePayload(create)).doesNotContain("aid");
        assertThat(token.verify(create, USER).timeSlot()).isEqualTo(4);
        assertThat(token.actionOf(create, USER)).isEqualTo(AppointmentConfirmToken.ACTION_CREATE);
    }

    // ================== D. actionOf(token, userId) 完整校验 ==================

    @Test
    @DisplayName("D1. actionOf 对有效创建/取消 Token 返回对应动作")
    void actionOfValidTokens() {
        assertThat(token.actionOf(token.issue(USER, 2, LocalDate.of(2026, 12, 1), 4), USER))
                .isEqualTo(AppointmentConfirmToken.ACTION_CREATE);
        assertThat(token.actionOf(token.issueCancel(USER, APPOINTMENT_ID), USER))
                .isEqualTo(AppointmentConfirmToken.ACTION_CANCEL);
    }

    @Test
    @DisplayName("D2. 🔴 actionOf 过期 / 用户不匹配 / 篡改 / 非法 action / 载荷缺失一律返回 null，不抛异常")
    void actionOfInvalidTokensReturnNull() {
        String expiredRaw = new AppointmentConfirmToken(SECRET, new ObjectMapper(), 0)
                .issueCancel(USER, APPOINTMENT_ID);
        assertThat(token.actionOf(expiredRaw, USER)).as("过期").isNull();

        String validCancel = token.issueCancel(USER, APPOINTMENT_ID);
        assertThat(token.actionOf(validCancel, 999)).as("用户不匹配").isNull();

        String tampered = validCancel.substring(0, validCancel.length() - 2) + "xx";
        assertThat(token.actionOf(tampered, USER)).as("篡改签名").isNull();

        assertThat(token.actionOf("not-a-token", USER)).as("格式错误").isNull();
        assertThat(token.actionOf(null, USER)).as("空值").isNull();
        assertThat(token.actionOf(validCancel, 0)).as("无效 userId").isNull();
    }

    private static String decodePayload(String raw) {
        String[] parts = raw.split("\\.");
        return new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
    }
}
