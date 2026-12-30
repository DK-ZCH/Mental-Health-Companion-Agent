package com.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.entity.CounselingAppointmentEntity;
import com.security.AppointmentStatusPolicy;
import com.service.CounselingAppointmentService;

import java.sql.Date;
import java.time.LocalDate;

/**
 * Agent 创建预约的<b>写入边界</b>（Phase 4 / Round 4）。
 *
 * <p><b>为什么不直接调 Mapper</b>：Tool 只做参数与身份适配；
 * 校验、实体组装、状态固定都收敛在这里，便于测试与审查。
 *
 * <p><b>为什么 status 与 studentId 在方法签名里</b>：
 * 它们<b>不是</b> Tool 入参 —— 由调用方（Tool）从 {@code ToolContext} 与常量传入，
 * 模型无法提供。签名本身即证明「无该参数」。
 */
public class AppointmentWriteService {

    private final CounselingAppointmentService appointmentService;

    public AppointmentWriteService(CounselingAppointmentService appointmentService) {
        this.appointmentService = appointmentService;
    }

    /**
     * 是否已存在占槽的有效预约（{@code status ∈ {1,2}}）。
     *
     * <p>应用层查重负责<b>业务语义</b>（给用户友好提示）；
     * 并发条件下的最终一致性由 DB 唯一键 {@code uk_counselor_slot} 兜底。
     */
    public boolean existsActiveSlot(int counselorId, LocalDate date, int timeSlot) {
        QueryWrapper<CounselingAppointmentEntity> query = new QueryWrapper<>();
        query.eq("counselor_id", counselorId)
                .eq("appointment_date", Date.valueOf(date))
                .eq("time_slot", timeSlot)
                .in("status", AppointmentStatusPolicy.STATUS_PENDING, AppointmentStatusPolicy.STATUS_APPROVED);
        return appointmentService.count(query) > 0;
    }

    /**
     * 写入一条待审核预约。
     *
     * @param studentId   <b>必须</b>来自已认证身份，绝不能来自模型
     * @param counselorId 已校验存在的咨询师
     * @return 新记录 id
     * @throws org.springframework.dao.DuplicateKeyException 并发下同槽重复（由 DB 唯一键拒绝）
     */
    public int create(int studentId, int counselorId, LocalDate date, int timeSlot) {
        CounselingAppointmentEntity entity = new CounselingAppointmentEntity();
        entity.setStudentId(studentId);
        entity.setCounselorId(counselorId);
        entity.setAppointmentDate(Date.valueOf(date));
        entity.setTimeSlot(timeSlot);
        // 状态由服务端固定，不接受任何外部值
        entity.setStatus(AppointmentStatusPolicy.STATUS_PENDING);
        entity.setAppointmentNo(String.valueOf(System.currentTimeMillis()));
        entity.setAppliedAt(new java.util.Date());
        entity.setCreatedAt(new java.util.Date());
        appointmentService.save(entity);
        return entity.getId();
    }

    /**
     * 条件物理删除一条「待审核」预约（Step 29 / 取消预约）。
     *
     * <p><b>为什么返回真实影响行数（int）而不是 boolean</b>：
     * MyBatis-Plus 的 {@code IService.remove(Wrapper)} 经 {@code SqlHelper.retBool}
     * 把影响行数压成 boolean，无法区分「影响 1 行」与「影响多行」；
     * 取消只允许影响恰好 1 行。这里直接取 {@code BaseMapper.delete(Wrapper)} 的
     * {@code int} 返回值，由调用方断言 {@code rows == 1}：
     * <ul>
     *   <li>{@code 1}：取消成功（物理删除，自动释放 {@code uk_counselor_slot} 占槽）；</li>
     *   <li>{@code 0}：记录不存在、状态已变或已被其他请求处理；</li>
     *   <li>异常：执行失败，不得返回取消成功。</li>
     * </ul>
     *
     * <p><b>条件即权威</b>：{@code id + student_id + status=1} 一起下推到 DELETE 的 WHERE，
     * 把归属、状态与删除合为一条原子 SQL，杜绝「查后改」TOCTOU 窗口；
     * 无「已取消」状态字典，取消 = 物理删除（沿用既有业务语义）。
     *
     * @param studentId     <b>必须</b>来自已认证身份，绝不能来自模型
     * @param appointmentId 待取消的预约记录 id（来自服务端签发的取消凭证）
     * @return 真实影响行数（预期 0 或 1）
     */
    public int cancel(int studentId, int appointmentId) {
        return appointmentService.getBaseMapper().delete(
                new LambdaQueryWrapper<CounselingAppointmentEntity>()
                        .eq(CounselingAppointmentEntity::getId, appointmentId)
                        .eq(CounselingAppointmentEntity::getStudentId, studentId)
                        .eq(CounselingAppointmentEntity::getStatus, AppointmentStatusPolicy.STATUS_PENDING));
    }

    /**
     * 读取一条「本人 + 待审核」的预约（Step 29 / 取消预览只读校验）。
     *
     * <p>只返回同时满足 {@code id + student_id + status=1} 的记录，
     * 否则返回 {@code null}（不区分「不存在 / 不属于本人 / 已被审核」，避免信息泄露）。
     */
    public CounselingAppointmentEntity findOwnedPending(int studentId, int appointmentId) {
        return appointmentService.getOne(new LambdaQueryWrapper<CounselingAppointmentEntity>()
                .eq(CounselingAppointmentEntity::getId, appointmentId)
                .eq(CounselingAppointmentEntity::getStudentId, studentId)
                .eq(CounselingAppointmentEntity::getStatus, AppointmentStatusPolicy.STATUS_PENDING));
    }
}
