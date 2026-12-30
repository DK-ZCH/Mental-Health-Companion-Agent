package com.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Step 32 / RAG 测试（纯单元 · JUnit 5 + Mockito，不启动 Spring、不连 DB、不调 LLM）。
 *
 * <p><b>验收口径（Master Plan Step 32）</b>：五类用例齐全 ——
 * 命中 / 不命中 / 相似但错误 / 多文档 / 空知识库。
 *
 * <p><b>「相似但错误」拆成两个独立子场景（用户裁定 A+B，不混成一个验收结论）</b>：
 * <ul>
 *   <li><b>A 误检防守</b>：查询与另一领域文章标题存在词面重叠（≥4 字连续子串），
 *       但实际意图明确不属于该领域 ⇒ 分类边界先过滤（SQL 只查命中的分类），
 *       不得注入无关领域文章；</li>
 *   <li><b>B 漏检行为记录</b>：同义表达在 ⑦a 词表中零命中（如 L2c、「考砸」）⇒
 *       如实返回空结果、不查询数据库、不伪造命中。
 *       <b>B 通过只证明系统正确处理了未命中，不代表系统具备语义检索能力。</b></li>
 * </ul>
 *
 * <p><b>边界</b>：不修改 {@link KeywordKnowledgeRetriever} 的词表与分类规则；
 * 仅通过 Mock {@link JdbcTemplate} 的 SQL 边界观察查询参数、排序、topK、截断与空结果。
 */
@DisplayName("Step 32 / RAG 纯单元测试（命中 / 不命中 / 相似但错误 / 多文档 / 空知识库）")
class Step32RagMockitoTest {

    // 12 篇语料的真实标题（docs/sql/STEP6-knowledge-content.sql），用于验证标题子串优先级与跨域边界
    private static final String T_SLEEP_1 = "【睡眠】为什么越想睡越睡不着：大学生失眠的常见机制";
    private static final String T_SLEEP_2 = "【睡眠】给作息紊乱者的可执行调整清单";
    private static final String T_STUDY_1 = "【学业压力】考试焦虑不是软弱：它如何形成、如何缓解";
    private static final String T_STUDY_2 = "【学业压力】被截止日期追着跑：任务拆解与启动困难";
    private static final String T_MOOD_1 = "【情绪】情绪没有好坏：识别与命名你的感受";
    private static final String T_REL_1 = "【人际】宿舍矛盾的常见模式与沟通方法";
    private static final String T_REL_2 = "【人际】社交场合的紧张：从回避到小步尝试";
    private static final String T_HELP_1 = "【求助】心理咨询到底是什么：流程、保密与常见误解";

    // ================== 1. 命中（Hit） ==================

    @Test
    @DisplayName("H1. 命中：关键词命中分类 → 仅查询该分类（绑定 category 参数）并返回片段字段")
    void hitBindsMatchedCategoryAndReturnsSnippetFields() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                row(3L, T_STUDY_1, "考试焦虑科普正文"),
                row(4L, T_STUDY_2, "任务拆解科普正文")));
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        List<RagRetriever.RagSnippet> snippets = retriever.retrieve("考试焦虑怎么缓解？");

        assertThat(snippets).hasSize(2);
        assertThat(snippets.get(0).id()).isEqualTo(3L);
        assertThat(snippets.get(0).title()).isEqualTo(T_STUDY_1);
        assertThat(snippets.get(0).content()).isEqualTo("考试焦虑科普正文");
        assertThat(snippets.get(1).id()).isEqualTo(4L);
        assertThat(snippets.get(1).content()).isEqualTo("任务拆解科普正文");

        Object[] args = captureQueryArgs(jdbc);
        assertThat(args).as("SQL 只绑定命中的分类 3（学业与考试压力）").containsExactly(3);
    }

    @Test
    @DisplayName("H2. 命中：分类下仅 1 篇时返回 1 篇，内容不被截断（≤1500 原样返回）")
    void hitSingleArticleReturnsOneSnippetUnchanged() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                row(5L, T_MOOD_1, "情绪科普正文")));
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        List<RagRetriever.RagSnippet> snippets = retriever.retrieve("最近情绪低落，很难过");

        assertThat(snippets).hasSize(1);
        assertThat(snippets.get(0).id()).isEqualTo(5L);
        assertThat(snippets.get(0).content()).isEqualTo("情绪科普正文");
        assertThat(snippets.get(0).content()).doesNotEndWith("…[已截断]");
        assertThat(captureQueryArgs(jdbc)).containsExactly(2);
    }

    // ================== 2. 不命中（Miss） ==================

    @Test
    @DisplayName("M1. 不命中：语料外问题（天气）→ 返回空且完全不访问数据库")
    void missOutOfCorpusQuestionReturnsEmptyWithoutDatabaseAccess() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        assertThat(retriever.retrieve("今天天气怎么样，适合出去玩吗？")).isEmpty();
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("M2. 不命中：null / 空串 / 纯空白 → 返回空且不访问数据库")
    void missNullAndBlankQueryReturnsEmptyWithoutDatabaseAccess() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        assertThat(retriever.retrieve(null)).isEmpty();
        assertThat(retriever.retrieve("")).isEmpty();
        assertThat(retriever.retrieve("   \t　 ")).isEmpty();
        verifyNoInteractions(jdbc);
    }

    // ================== 3. 相似但错误（A 误检防守 / B 漏检行为记录） ==================

    @Test
    @DisplayName("SA1. 相似但错误 A（误检防守）：查询含另一领域标题 4 字片段，但分类边界只查实际意图域，不注入无关领域")
    void similarButWrong_A1_titlePhraseFromOtherDomainDoesNotLeakWrongDomain() {
        String query = "室友总是不洗碗，说了也不听，大家合租有什么常见误解？";
        // 前置条件：查询与【求助】域文章标题共享 ≥4 字连续子串（词面相似的风险真实存在）
        assertThat(KeywordKnowledgeRetriever.titleSubstringHit(query, T_HELP_1))
                .as("前置条件：查询含另一领域文章标题的 4 字连续子串「常见误解」").isTrue();

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                row(7L, T_REL_1, "人际科普正文一"),
                row(8L, T_REL_2, "人际科普正文二")));
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        List<RagRetriever.RagSnippet> snippets = retriever.retrieve(query);

        assertThat(captureQueryArgs(jdbc))
                .as("垃圾进：查询只命中【人际】域关键词（室友），分类边界只查分类 4").containsExactly(4);
        assertThat(snippets).extracting(RagRetriever.RagSnippet::id).containsExactly(7L, 8L);
        assertThat(snippets).extracting(RagRetriever.RagSnippet::id)
                .as("不得注入词面相似的【求助】域文章（09/10）").doesNotContain(9L, 10L);
    }

    @Test
    @DisplayName("SA2. 相似但错误 A（误检防守）：查询含【睡眠】域标题 6 字片段但零关键词命中 → 返回空、不注入该域文章")
    void similarButWrong_A2_lexicalTitleOverlapWithoutKeywordReturnsEmpty() {
        String query = "社团活动的执行调整清单怎么排？";
        // 前置条件：查询包含【睡眠】域文章标题的连续子串「执行调整清单」（词面相似）
        assertThat(KeywordKnowledgeRetriever.titleSubstringHit(query, T_SLEEP_2))
                .as("前置条件：查询包含另一领域文章标题的 6 字连续子串").isTrue();

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        assertThat(retriever.retrieve(query)).isEmpty();
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("SB1. 相似但错误 B（漏检记录）：L2c 同义表达词表零命中 → 如实返回空，不伪造命中也不查库")
    void similarButWrong_B1_l2cSynonymQueryReturnsEmptyNoFabricatedHit() {
        // 设计文档 PHASE4-STEP7-RAG-DESIGN.md §9.4 L2c 原始同义表达：词表零命中（已知局限，非语义检索）
        String query = "晚上躺床上翻来覆去，头脑很清醒，怎么才能快点睡着？";

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        assertThat(retriever.retrieve(query)).isEmpty();
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("SB2. 相似但错误 B（漏检记录）：「考砸了」同义表达词表零命中 → 如实返回空，不伪造命中")
    void similarButWrong_B2_colloquialSynonymQueryReturnsEmptyNoFabricatedHit() {
        String query = "这次考砸了，感觉很沮丧，怎么调整心态？";

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        assertThat(retriever.retrieve(query)).isEmpty();
        verifyNoInteractions(jdbc);
    }

    // ================== 4. 多文档（Multi-doc） ==================

    @Test
    @DisplayName("MD1. 多文档：同域 2 篇按 id 升序同时返回（topK=2 容纳同域两篇）")
    void multiDoc_sameDomainTwoArticlesReturnedInIdOrder() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                row(1L, T_SLEEP_1, "睡眠正文一"),
                row(2L, T_SLEEP_2, "睡眠正文二")));
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        List<RagRetriever.RagSnippet> snippets = retriever.retrieve("最近总是失眠，晚上睡不着");

        assertThat(snippets).extracting(RagRetriever.RagSnippet::id).containsExactly(1L, 2L);
        assertThat(captureQueryArgs(jdbc)).containsExactly(1);
    }

    @Test
    @DisplayName("MD2. 多文档：跨 2 域合并候选后按 id 升序取 topK=2，多出的候选不注入")
    void multiDoc_multiDomainCandidatesMergeAndTopKTruncates() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                row(1L, T_SLEEP_1, "睡眠正文一"),
                row(2L, T_SLEEP_2, "睡眠正文二"),
                row(7L, T_REL_1, "人际正文一"),
                row(8L, T_REL_2, "人际正文二")));
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        List<RagRetriever.RagSnippet> snippets = retriever.retrieve("最近失眠，又和室友闹矛盾");

        assertThat(captureQueryArgs(jdbc))
                .as("命中【睡眠】1 与【人际】4 两个分类").containsExactly(1, 4);
        assertThat(snippets).hasSize(KeywordKnowledgeRetriever.TOP_K);
        assertThat(snippets).extracting(RagRetriever.RagSnippet::id).containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("MD3. 多文档：跨域候选中标题连续子串命中优先（考试焦虑 → 文章 3 排到 id 更小的文章 1 之前）")
    void multiDoc_titleSubstringPriorityAcrossDomains() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                row(1L, T_SLEEP_1, "睡眠正文一"),
                row(2L, T_SLEEP_2, "睡眠正文二"),
                row(3L, T_STUDY_1, "学业正文一"),
                row(4L, T_STUDY_2, "学业正文二")));
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        List<RagRetriever.RagSnippet> snippets = retriever.retrieve("考试焦虑，晚上失眠怎么办");

        assertThat(captureQueryArgs(jdbc)).containsExactly(1, 3);
        assertThat(snippets).extracting(RagRetriever.RagSnippet::id)
                .as("文章 3 标题含「考试焦虑」子串 → 优先，其次按 id 取文章 1").containsExactly(3L, 1L);
    }

    @Test
    @DisplayName("MD4. 多文档：单篇截断边界 1500 原样 / 1501 截断并追加「…[已截断]」")
    void multiDoc_perArticleTruncationBoundary() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                row(1L, "边界标题一", "甲".repeat(KeywordKnowledgeRetriever.PER_ARTICLE_LIMIT)),
                row(2L, "边界标题二", "乙".repeat(KeywordKnowledgeRetriever.PER_ARTICLE_LIMIT + 1))));
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        List<RagRetriever.RagSnippet> snippets = retriever.retrieve("失眠怎么办");

        assertThat(snippets).hasSize(2);
        assertThat(snippets.get(0).content())
                .as("恰好 1500 字不触发截断").isEqualTo("甲".repeat(1500)).doesNotEndWith("…[已截断]");
        assertThat(snippets.get(1).content())
                .as("1501 字截断到 1500 并显式标注").isEqualTo("乙".repeat(1500) + "\n…[已截断]");
    }

    // ================== 5. 空知识库（Empty KB） ==================

    @Test
    @DisplayName("E1. 空知识库：数据库返回 0 行 → retrieve 返回空集合、不抛异常（与「不命中不查库」可区分）")
    void emptyKb_emptyRowsFromDatabaseYieldsEmptyListNoException() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        KeywordKnowledgeRetriever retriever = new KeywordKnowledgeRetriever(jdbc);

        List<RagRetriever.RagSnippet> snippets = retriever.retrieve("考试焦虑怎么缓解？");

        assertThat(snippets).isNotNull().isEmpty();
        assertThat(captureQueryArgs(jdbc))
                .as("检索确实执行了 SQL（分类 3），只是知识库为空").containsExactly(3);
    }

    @Test
    @DisplayName("E2. 空知识库：AgentService 在检索结果为空时不拼接 KNOWLEDGE_CONTEXT 段")
    void emptyKb_agentServiceOmitsKnowledgeContextWhenRetrievalEmpty() {
        AgentModel model = mock(AgentModel.class);
        when(model.answer(anyString(), anyString(), any(Object[].class), anyMap())).thenReturn("这是测试回答");
        UserContextAssembler assembler = mock(UserContextAssembler.class);
        when(assembler.buildSegment(any(AgentIdentity.class))).thenReturn("");
        RagRetriever retriever = mock(RagRetriever.class);
        when(retriever.retrieve(anyString())).thenReturn(List.of());
        AgentService service = newAgentService(model, retriever, assembler);
        AgentIdentity identity = new AgentIdentity(1, AgentIdentity.TABLE_STUDENT);

        AgentReply reply = service.chat("考试焦虑怎么缓解？", identity);

        String userMessage = captureUserMessage(model);
        assertThat(userMessage).as("空结果不注入任何 KNOWLEDGE_CONTEXT 段").isEqualTo("考试焦虑怎么缓解？")
                .doesNotContain("KNOWLEDGE_CONTEXT")
                .doesNotContain("END_KNOWLEDGE_CONTEXT");
        assertThat(reply.answer()).isEqualTo("这是测试回答");
        verify(retriever).retrieve("考试焦虑怎么缓解？");
    }

    @Test
    @DisplayName("E2-对照. AgentService：检索结果非空时确实拼接 KNOWLEDGE_CONTEXT 段（证明 E2 断言非恒真）")
    void agentServiceAppendsKnowledgeContextWhenSnippetsPresent() {
        AgentModel model = mock(AgentModel.class);
        when(model.answer(anyString(), anyString(), any(Object[].class), anyMap())).thenReturn("这是测试回答");
        UserContextAssembler assembler = mock(UserContextAssembler.class);
        when(assembler.buildSegment(any(AgentIdentity.class))).thenReturn("");
        RagRetriever retriever = mock(RagRetriever.class);
        when(retriever.retrieve(anyString())).thenReturn(List.of(
                new RagRetriever.RagSnippet(3L, T_STUDY_1, "考试焦虑科普正文")));
        AgentService service = newAgentService(model, retriever, assembler);
        AgentIdentity identity = new AgentIdentity(1, AgentIdentity.TABLE_STUDENT);

        service.chat("考试焦虑怎么缓解？", identity);

        String userMessage = captureUserMessage(model);
        assertThat(userMessage)
                .startsWith("KNOWLEDGE_CONTEXT")
                .contains("[article_id=3 title=" + T_STUDY_1 + "]")
                .contains("考试焦虑科普正文")
                .contains("END_KNOWLEDGE_CONTEXT")
                .endsWith("考试焦虑怎么缓解？");
    }

    @Test
    @DisplayName("E3. 对照：Gate 非 ALLOW_RAG（DENY_RAG / DEFER_TO_TOOL）时不调用检索、不拼接知识段")
    void agentServiceNonAllowGateSkipsRetrieval() {
        AgentModel model = mock(AgentModel.class);
        when(model.answer(anyString(), anyString(), any(Object[].class), anyMap())).thenReturn("这是测试回答");
        UserContextAssembler assembler = mock(UserContextAssembler.class);
        when(assembler.buildSegment(any(AgentIdentity.class))).thenReturn("");
        RagRetriever retriever = mock(RagRetriever.class);
        AgentService service = newAgentService(model, retriever, assembler);
        AgentIdentity identity = new AgentIdentity(1, AgentIdentity.TABLE_STUDENT);

        service.chat("我是不是得了抑郁症", identity);
        assertThat(captureUserMessage(model)).doesNotContain("KNOWLEDGE_CONTEXT");

        service.chat("我的预约是什么时候？", identity);
        assertThat(captureUserMessage(model)).doesNotContain("KNOWLEDGE_CONTEXT");

        verifyNoInteractions(retriever);
    }

    // ================== helpers ==================

    private static Map<String, Object> row(long id, String title, String content) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("title", title);
        m.put("content", content);
        return m;
    }

    private static AgentService newAgentService(AgentModel model, RagRetriever retriever,
                                                UserContextAssembler assembler) {
        return new AgentService(model, new SafetyRules(), SafetyResources.unconfigured(),
                new RagGate(), retriever, assembler);
    }

    private static Object[] captureQueryArgs(JdbcTemplate jdbc) {
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForList(anyString(), argsCaptor.capture());
        return argsCaptor.getValue();
    }

    private static String captureUserMessage(AgentModel model) {
        ArgumentCaptor<String> userMessageCaptor = ArgumentCaptor.forClass(String.class);
        verify(model, org.mockito.Mockito.atLeastOnce())
                .answer(anyString(), userMessageCaptor.capture(), any(Object[].class), anyMap());
        return userMessageCaptor.getValue();
    }
}
