package com.agent;

/**
 * 一次预约「待确认草稿」的共享编排状态（Phase 4 / Round 4 · R4-Q5 裁定 C；
 * Step 29 扩展为跨请求共享的原子消费实例）。
 *
 * <p><b>它是什么</b>：短生命周期的<b>业务编排状态</b>，用于把「本轮预览产生的 token」
 * 交给 Controller 并写入既有的 {@code HttpSession}；以及在确认尝试后通知 Controller 清理。
 * Step 29 起，Session 中保存的是<b>本对象本身</b>（同一 {@code HttpSession} 上的请求共享同一实例），
 * 因此 {@link #tryConsume()} 作用于真正共享的草稿，而非每次请求新建的临时实例。
 *
 * <p><b>它不是什么</b>：
 * <ul>
 *   <li>❌ <b>不是 Memory / 多轮对话</b> —— Agent 仍然是无状态单轮；</li>
 *   <li>❌ <b>不是授权依据</b> —— 真正的凭证仍是签名 token，确认时全部重新验签、重新校验；</li>
 *   <li>❌ <b>不进入模型</b> —— 它只放在 {@code ToolContext} 里（框架保证不发送给模型）。</li>
 * </ul>
 *
 * <p><b>为什么需要它</b>：Tool 层拿不到 {@code HttpServletRequest}（AgentService 刻意不碰 Web），
 * 因此由 Controller 创建本对象放入上下文，Tool 只写「本轮签发了什么 / 是否已发起确认」，
 * 由 Controller 负责读写 Session。
 */
public class PendingAppointmentDraft {

    /** 本轮预览新签发的 token（没有预览则为 {@code null}）*/
    private String issuedToken;

    /** 当前 Session 中待确认的 token（用于注入 {@code CTX_PENDING_TOKEN}）*/
    private String sessionToken;

    /** 本轮是否发起过确认尝试（成功或失败都算；用于清理草稿）*/
    private boolean consumed;

    public PendingAppointmentDraft() {
    }

    /** 由 Controller 从 Session 中已存在的 token 构造共享草稿（兼容旧 String 夹具）。 */
    public PendingAppointmentDraft(String sessionToken) {
        this.sessionToken = sessionToken;
    }

    /** 预览成功后由 Tool 调用 */
    public synchronized void issued(String token) {
        this.issuedToken = token;
        this.sessionToken = token;
    }

    /**
     * 原子消费：把「检查是否已消费」与「置为已消费」合并为一次同步操作。
     *
     * <p>Step 29 取消流程在<b>验签通过后</b>调用，返回 {@code true} 表示本次取得消费权，
     * {@code false} 表示已被并发请求消费，调用方须据此拒绝重复执行。
     * 与 Step 25 {@code PlanningDraft.tryConsume()} 同构。
     */
    public synchronized boolean tryConsume() {
        if (consumed) {
            return false;
        }
        consumed = true;
        return true;
    }

    /** 创建流程沿用：无条件置为已消费（入口即消费，保持既有行为不变）*/
    public synchronized void markConsumed() {
        consumed = true;
    }

    public synchronized String issuedToken() {
        return issuedToken;
    }

    public synchronized String sessionToken() {
        return sessionToken;
    }

    public synchronized boolean consumed() {
        return consumed;
    }
}
