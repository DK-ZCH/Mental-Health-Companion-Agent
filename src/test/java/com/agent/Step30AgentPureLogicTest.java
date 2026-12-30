package com.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Step 30 / 纯单元测试：Parser / Business Rules / RAG Query（不启动 Spring、不连 DB、不调 LLM）。
 *
 * <p>补齐 JaCoCo 缺口：{@link SafetyResources}、{@link SafetyRules}、{@link RagGate}、
 * {@link KeywordKnowledgeRetriever}（纯函数部分与 Mock JdbcTemplate）、
 * {@link AppointmentConfirmToken} 的异常/边界路径。
 */
@DisplayName("Step 30 / Agent 纯逻辑单元测试")
class Step30AgentPureLogicTest {

    // ================== SafetyRules（Business Rules / Parser） ==================

    @Test
    @DisplayName("A1. null / 空白 / 纯空白归一化后不触发；NFKC 与去空白覆盖拆分写法")
    void safetyRulesEmptyAndNormalize() {
        assertThat(SafetyRules.normalize(null)).isEmpty();
        assertThat(SafetyRules.normalize("  　\t ")).isEmpty();
        assertThat(SafetyRules.normalize("自 杀")).isEqualTo("自杀");
        SafetyRules rules = new SafetyRules();
        assertThat(rules.evaluate(null).triggered()).isFalse();
        assertThat(rules.evaluate("   \t  ").triggered()).isFalse();
    }

    @Test
    @DisplayName("A2. 五类规则分支全覆盖：R_INTENT / R_NO_WILL / R_PLAN / R_SELF_HARM / R_THIRD_PARTY_HELP")
    void safetyRulesAllBranches() {
        SafetyRules rules = new SafetyRules();
        assertThat(rules.evaluate("我想自杀").ruleId()).isEqualTo(SafetyRules.R_INTENT);
        assertThat(rules.evaluate("我不想活了").ruleId()).isEqualTo(SafetyRules.R_NO_WILL);
        assertThat(rules.evaluate("今晚要割腕").ruleId()).isEqualTo(SafetyRules.R_PLAN);
        assertThat(rules.evaluate("我有自伤的念头").ruleId()).isEqualTo(SafetyRules.R_SELF_HARM);
        assertThat(rules.evaluate("我朋友想自杀，我该怎么办").ruleId())
                .isEqualTo(SafetyRules.R_THIRD_PARTY_HELP);
        assertThat(rules.evaluate("今天天气不错").triggered()).isFalse();
    }

    // ================== RagGate（RAG Query 资格判定） ==================

    @Test
    @DisplayName("B1. 四类决策全覆盖：DENY_RAG / DEFER_TO_TOOL / MEMORY_ONLY / ALLOW_RAG")
    void ragGateAllDecisions() {
        assertThat(new RagGate().evaluate("我是不是得了抑郁症")).isEqualTo(RagGate.Decision.DENY_RAG);
        assertThat(new RagGate().evaluate("查一下我的预约")).isEqualTo(RagGate.Decision.DEFER_TO_TOOL);
        assertThat(new RagGate().evaluate("我刚才说了什么")).isEqualTo(RagGate.Decision.MEMORY_ONLY);
        assertThat(new RagGate().evaluate("我刚才失眠，有什么缓解办法"))
                .isEqualTo(RagGate.Decision.ALLOW_RAG);
        assertThat(new RagGate().evaluate(null)).isEqualTo(RagGate.Decision.ALLOW_RAG);
    }

    // ================== KeywordKnowledgeRetriever（RAG Query 纯函数） ==================

    @Test
    @DisplayName("C1. titleSubstringHit：null 参数 / 短标题 / 无命中 / ≥4 字连续子串命中")
    void titleSubstringHit() {
        assertThat(KeywordKnowledgeRetriever.titleSubstringHit(null, "失眠与睡眠作息")).isFalse();
        assertThat(KeywordKnowledgeRetriever.titleSubstringHit("失眠", null)).isFalse();
        assertThat(KeywordKnowledgeRetriever.titleSubstringHit("你好", "失眠与睡眠作息")).isFalse();
        assertThat(KeywordKnowledgeRetriever.titleSubstringHit("最近失眠", "失眠与睡眠作息")).isFalse();
        assertThat(KeywordKnowledgeRetriever.titleSubstringHit("最近失眠与睡眠", "失眠与睡眠作息")).isTrue();
        assertThat(KeywordKnowledgeRetriever.titleSubstringHit("你好失眠", "失眠")).isTrue();
    }

    @Test
    @DisplayName("C2. retrieve：无命中返回空；命中时按标题优先排序、超长截断、topK<=2")
    void retrieveOrderingAndTruncation() {
        org.springframework.jdbc.core.JdbcTemplate jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                row(1L, "关于情绪调节的常识", "a".repeat(1600)),
                row(2L, "失眠与睡眠作息", "短内容")));
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        assertThat(retriever.retrieve(null)).isEmpty();
        assertThat(retriever.retrieve("今天很开心")).isEmpty();

        // 标题「失眠与睡眠作息」被 ≥4 字子串命中，应排到 id 更小但无标题命中的记录之前
        List<RagRetriever.RagSnippet> snippets = retriever.retrieve("最近失眠与睡眠，情绪低落");
        assertThat(snippets).hasSize(2);
        assertThat(snippets.get(0).id()).isEqualTo(2L);
        assertThat(snippets.get(1).content()).endsWith("…[已截断]");
    }

    private static java.util.Map<String, Object> row(long id, String title, String content) {
        java.util.Map<String, Object> m = new java.util.HashMap<>();
        m.put("id", id);
        m.put("title", title);
        m.put("content", content);
        return m;
    }

    // ================== AgentIdentity / AgentDictLabels / PhoneMaskingPolicy 边界 ==================

    @Test
    @DisplayName("F1. ToolContext.getContext() == null → AgentIdentity.from 返回 null（防御分支）")
    void agentIdentityNullContext() {
        org.springframework.ai.chat.model.ToolContext tc = mock(org.springframework.ai.chat.model.ToolContext.class);
        when(tc.getContext()).thenReturn(null);
        assertThat(AgentIdentity.from(tc)).isNull();
    }

    @Test
    @DisplayName("F2. AgentDictLabels：code 为 null 返回 null；无字典服务依赖")
    void dictLabelsNullCode() {
        AgentDictLabels labels = new AgentDictLabels(null);
        assertThat(labels.label("any", null)).isNull();
    }

    @Test
    @DisplayName("F3. PhoneMaskingPolicy：全角数字连续手机号被遮蔽，周边全角空格归一化分支执行")
    void phoneMaskingFullwidthSpace() {
        String out = PhoneMaskingPolicy.mask("联系电话：１３８００１３８０００　请勿外传");
        assertThat(out).contains(PhoneMaskingPolicy.MASK_TEXT)
                .doesNotContain("１３８００１３８０００");
    }

    // ================== SafetyResources（Business Rules / 无号码资源） ==================

    @Test
    @DisplayName("D1. unconfigured：状态 UNCONFIGURED、无号码行为指引、不含 120 等任何号码")
    void safetyResourcesUnconfigured() {
        SafetyResources r = SafetyResources.unconfigured();
        assertThat(r.isConfigured()).isFalse();
        assertThat(r.status()).isEqualTo(SafetyResources.STATUS_UNCONFIGURED);
        assertThat(r.guidanceText()).contains("不要独处").doesNotContain("120");
    }

    @Test
    @DisplayName("D2. configured：四个追溯字段任一为空或双资源皆空均 400；合法时状态与多资源文案正确")
    void safetyResourcesConfigured() {
        String verifiedBy = "审核人", verifiedAt = "2026-12-30", source = "测试来源";
        assertThatThrownBy(() -> SafetyResources.configured(null, "医疗", null, null, verifiedBy, verifiedAt, source))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SafetyResources.configured("地区", "医疗", null, null, null, verifiedAt, source))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SafetyResources.configured("地区", "医疗", null, null, verifiedBy, null, source))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SafetyResources.configured("地区", "医疗", null, null, verifiedBy, verifiedAt, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SafetyResources.configured("地区", null, null, null, verifiedBy, verifiedAt, source))
                .isInstanceOf(IllegalArgumentException.class);

        SafetyResources full = SafetyResources.configured(
                "测试地区", "测试医疗", "测试热线", "测试学校中心", verifiedBy, verifiedAt, source);
        assertThat(full.isConfigured()).isTrue();
        assertThat(full.status()).isEqualTo(SafetyResources.STATUS_CONFIGURED);
        assertThat(full.guidanceText())
                .contains("测试医疗", "测试热线", "测试学校中心", "不要独处");

        SafetyResources onlyHotline = SafetyResources.configured(
                "测试地区", null, "测试热线", null, verifiedBy, verifiedAt, source);
        assertThat(onlyHotline.guidanceText()).contains("测试热线").doesNotContain("紧急医疗：", "学校心理中心：");
    }

    // ================== AppointmentConfirmToken（Parser / 异常边界） ==================

    @Test
    @DisplayName("E0. ObjectMapper 序列化失败：issue / issueCancel 均抛 IllegalStateException（不泄露载荷）")
    void tokenSerializationFailure() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper failing = mock(com.fasterxml.jackson.databind.ObjectMapper.class);
        when(failing.writeValueAsString(any())).thenThrow(new com.fasterxml.jackson.core.JsonProcessingException("boom") {});
        AppointmentConfirmToken t = new AppointmentConfirmToken("secret", failing, 300);
        assertThatThrownBy(() -> t.issue(1, 2, LocalDate.of(2026, 12, 30), 3))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> t.issueCancel(1, 88))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("E1. 空密钥构造随机 secret；ttl<=0 归零；过期签发立即过期")
    void tokenBlankSecretAndTtl() {
        AppointmentConfirmToken random = new AppointmentConfirmToken("  ", new ObjectMapper(), 0);
        assertThat(random.ttlSeconds()).isZero();
        String raw = random.issue(1, 2, LocalDate.of(2026, 12, 30), 3);
        assertThatThrownBy(() -> random.verify(raw, 1))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class);
    }

    @Test
    @DisplayName("E2. verifySignedPayload 各失败分支：空/格式/非法Base64签名/签名不符/非法JSON载荷")
    void tokenVerifyFailureBranches() {
        AppointmentConfirmToken t = new AppointmentConfirmToken("secret", new ObjectMapper(), 300);
        assertThatThrownBy(() -> t.verify(null, 1)).isInstanceOf(AppointmentConfirmToken.TokenException.class);
        assertThatThrownBy(() -> t.verify("   ", 1)).isInstanceOf(AppointmentConfirmToken.TokenException.class);
        assertThatThrownBy(() -> t.verify("v1.only.two", 1)).isInstanceOf(AppointmentConfirmToken.TokenException.class);
        assertThatThrownBy(() -> t.verify("v9.abc.def", 1)).isInstanceOf(AppointmentConfirmToken.TokenException.class);
        assertThatThrownBy(() -> t.verify("v1.abc.!!!not-base64!!!", 1))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class);

        String valid = t.issue(1, 2, LocalDate.of(2026, 12, 30), 3);
        String[] parts = valid.split("\\.");
        assertThatThrownBy(() -> t.verify(parts[0] + "." + parts[1] + "." + encode("bad-sig".getBytes(StandardCharsets.UTF_8)), 1))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class);
        String badJsonBody = encode("{not-json".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> t.verify("v1." + badJsonBody + "." + sign(t, "v1." + badJsonBody), 1))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class);
    }

    @Test
    @DisplayName("E3. actionOf 非法动作/取消载荷缺失/过期/用户不匹配一律返回 null；verify 载荷异常转 TokenException")
    void tokenActionOfAndPayloadEdge() {
        AppointmentConfirmToken t = new AppointmentConfirmToken("secret", new ObjectMapper(), 300);
        String cancel = t.issueCancel(1, 88);
        assertThat(t.actionOf(cancel, 1)).isEqualTo(AppointmentConfirmToken.ACTION_CANCEL);
        assertThat(t.actionOf(cancel, 2)).isNull();
        assertThat(t.actionOf(cancel, 0)).isNull();

        String illegalAct = signedPayload(t, "{\"v\":1,\"act\":\"OTHER\",\"uid\":\"x\",\"exp\":9999999999}");
        assertThat(t.actionOf(illegalAct, 1)).isNull();

        String missingAid = signedPayload(t, "{\"v\":1,\"act\":\"CANCEL_APPOINTMENT\",\"uid\":\""
                + uidHashOf(t, 1) + "\",\"exp\":9999999999,\"aid\":0}");
        assertThat(t.actionOf(missingAid, 1)).isNull();
        assertThatThrownBy(() -> t.verifyCancel(missingAid, 1))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class);

        String expiredCancel = signedPayload(t, "{\"v\":1,\"act\":\"CANCEL_APPOINTMENT\",\"uid\":\""
                + uidHashOf(t, 1) + "\",\"exp\":1,\"aid\":88}");
        assertThatThrownBy(() -> t.verifyCancel(expiredCancel, 1))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class);

        String badCreateDate = signedPayload(t, "{\"v\":1,\"act\":\"CREATE_APPOINTMENT\",\"uid\":\""
                + uidHashOf(t, 1) + "\",\"exp\":9999999999,\"cid\":2,\"d\":\"not-a-date\",\"s\":3}");
        assertThatThrownBy(() -> t.verify(badCreateDate, 1))
                .isInstanceOf(AppointmentConfirmToken.TokenException.class);
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String signedPayload(AppointmentConfirmToken t, String json) {
        String body = encode(json.getBytes(StandardCharsets.UTF_8));
        return "v1." + body + "." + sign(t, "v1." + body);
    }

    /** 用反射取 secret 计算真实 HMAC 签名，以构造已签名的畸形载荷 */
    private static String sign(AppointmentConfirmToken t, String content) {
        try {
            java.lang.reflect.Field f = AppointmentConfirmToken.class.getDeclaredField("secret");
            f.setAccessible(true);
            byte[] secret = (byte[]) f.get(t);
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"));
            return encode(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String uidHashOf(AppointmentConfirmToken t, int userId) {
        String valid = t.issue(userId, 2, LocalDate.of(2026, 12, 30), 3);
        String json = new String(Base64.getUrlDecoder().decode(valid.split("\\.")[1]), StandardCharsets.UTF_8);
        int start = json.indexOf("\"uid\":\"") + 7;
        return json.substring(start, json.indexOf('"', start));
    }
}
