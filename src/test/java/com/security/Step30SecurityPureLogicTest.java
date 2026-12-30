package com.security;

import com.entity.CounselingAppointmentEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Step 30 / 纯单元测试：安全原语与状态计算（不启动 Spring、不连 DB、不调 LLM）。
 *
 * <p>补齐 JaCoCo 缺口：{@link OwnershipGuard} 写路径、{@link DataScope}、
 * {@link ResourceVisibility}、{@link UpdateGuard}、{@link AppointmentStatusPolicy}、
 * {@link CounselorStudentScope}、{@link PasswordHasher} 的失败/边界分支。
 */
@DisplayName("Step 30 / 安全与状态计算纯单元测试")
class Step30SecurityPureLogicTest {

    private static MockHttpServletRequest request(String role, Integer userId) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        if (role != null) {
            req.getSession().setAttribute("role", role);
        }
        if (userId != null) {
            req.getSession().setAttribute("userId", userId);
        }
        return req;
    }

    private static MockHttpServletRequest request(String role, Integer userId, String tableName) {
        MockHttpServletRequest req = request(role, userId);
        if (tableName != null) {
            req.getSession().setAttribute("tableName", tableName);
        }
        return req;
    }

    // ================== AppointmentStatusPolicy ==================

    @Test
    @DisplayName("A1. forceCreateStatus：null 实体安全返回，其余一律置为待审核(1)")
    void forceCreateStatus() {
        assertThatCode(() -> AppointmentStatusPolicy.forceCreateStatus(null)).doesNotThrowAnyException();
        CounselingAppointmentEntity entity = new CounselingAppointmentEntity();
        entity.setStatus(AppointmentStatusPolicy.STATUS_APPROVED);
        AppointmentStatusPolicy.forceCreateStatus(entity);
        assertThat(entity.getStatus()).isEqualTo(AppointmentStatusPolicy.STATUS_PENDING);
    }

    @Test
    @DisplayName("A2. resolveUpdateStatus：null 实体安全返回")
    void resolveUpdateStatusNull() {
        assertThatCode(() -> AppointmentStatusPolicy.resolveUpdateStatus(null, 1, "学生"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A3. 审核者未提交 status ⇒ 保留库中原值；同值视为无变化放行")
    void resolveUpdateStatusNoChange() {
        CounselingAppointmentEntity e1 = new CounselingAppointmentEntity();
        AppointmentStatusPolicy.resolveUpdateStatus(e1, 2, "心理老师");
        assertThat(e1.getStatus()).isEqualTo(2);

        CounselingAppointmentEntity e2 = new CounselingAppointmentEntity();
        e2.setStatus(1);
        assertThatCode(() -> AppointmentStatusPolicy.resolveUpdateStatus(e2, 1, "管理员"))
                .doesNotThrowAnyException();
        assertThat(e2.getStatus()).isEqualTo(1);
    }

    @Test
    @DisplayName("A4. 审核者合法转换 1→2 / 1→3 放行；非法转换与越权角色拒绝")
    void resolveUpdateStatusTransitions() {
        CounselingAppointmentEntity approve = new CounselingAppointmentEntity();
        approve.setStatus(2);
        assertThatCode(() -> AppointmentStatusPolicy.resolveUpdateStatus(approve, 1, "心理老师"))
                .doesNotThrowAnyException();

        CounselingAppointmentEntity reject = new CounselingAppointmentEntity();
        reject.setStatus(3);
        assertThatCode(() -> AppointmentStatusPolicy.resolveUpdateStatus(reject, 1, "管理员"))
                .doesNotThrowAnyException();

        CounselingAppointmentEntity student = new CounselingAppointmentEntity();
        student.setStatus(2);
        assertThatCode(() -> AppointmentStatusPolicy.resolveUpdateStatus(student, 1, "学生"))
                .doesNotThrowAnyException();
        assertThat(student.getStatus()).isEqualTo(1);

        CounselingAppointmentEntity back = new CounselingAppointmentEntity();
        back.setStatus(1);
        assertThatThrownBy(() -> AppointmentStatusPolicy.resolveUpdateStatus(back, 2, "管理员"))
                .isInstanceOf(ForbiddenException.class);

        CounselingAppointmentEntity unknown = new CounselingAppointmentEntity();
        unknown.setStatus(2);
        assertThatThrownBy(() -> AppointmentStatusPolicy.resolveUpdateStatus(unknown, 1, "未知角色"))
                .isInstanceOf(ForbiddenException.class);
    }

    // ================== DataScope ==================

    @Test
    @DisplayName("B1. 管理员不加过滤；学生/心理老师按当前 id 收敛并覆盖客户端参数")
    void dataScopeNormal() {
        Map<String, Object> p1 = new HashMap<>();
        p1.put("studentId", 999);
        DataScope.apply(request("管理员", 1), p1, "studentId", "counselorId");
        assertThat(p1.get("studentId")).isEqualTo(999);

        Map<String, Object> p2 = new HashMap<>();
        p2.put("studentId", 999);
        DataScope.apply(request("学生", 7), p2, "studentId", "counselorId");
        assertThat(p2.get("studentId")).isEqualTo(7);

        Map<String, Object> p3 = new HashMap<>();
        DataScope.apply(request("心理老师", 5), p3, "studentId", "counselorId");
        assertThat(p3.get("counselorId")).isEqualTo(5);
    }

    @Test
    @DisplayName("B2. 学生/心理老师缺 userId 或字段名 ⇒ fail-closed 拒绝；未知角色拒绝")
    void dataScopeDeny() {
        assertThatThrownBy(() -> DataScope.apply(request("学生", null), new HashMap<>(), "studentId", "counselorId"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> DataScope.apply(request("学生", 7), new HashMap<>(), null, "counselorId"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> DataScope.apply(request("心理老师", null), new HashMap<>(), "studentId", "counselorId"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> DataScope.apply(request("心理老师", 5), new HashMap<>(), "studentId", null))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> DataScope.apply(request(null, 1), new HashMap<>(), "studentId", "counselorId"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> DataScope.apply(request("未知", 1), new HashMap<>(), "studentId", "counselorId"))
                .isInstanceOf(ForbiddenException.class);
    }

    // ================== ResourceVisibility ==================

    @Test
    @DisplayName("C1. isAdmin / applyPublicScope：管理员不注入，匿名与其他角色注入公共视角")
    void visibilityPublicScope() {
        assertThat(ResourceVisibility.isAdmin(request("管理员", 1))).isTrue();
        assertThat(ResourceVisibility.isAdmin(request(null, null))).isFalse();

        Map<String, Object> adminParams = new HashMap<>();
        ResourceVisibility.applyPublicScope(request("管理员", 1), adminParams);
        assertThat(adminParams).isEmpty();

        Map<String, Object> publicParams = new HashMap<>();
        ResourceVisibility.applyPublicScope(request(null, null), publicParams);
        assertThat(publicParams)
                .containsEntry(ResourceVisibility.PARAM_SCOPE_PUBLIC, Boolean.TRUE.toString())
                .containsEntry(ResourceVisibility.PARAM_PUBLIC_STATUS, ResourceVisibility.STATUS_ENABLED)
                .containsEntry(ResourceVisibility.PARAM_PUBLIC_NOT_DELETED, ResourceVisibility.NOT_DELETED);
    }

    @Test
    @DisplayName("C2. assertDetailAccessible：管理员放行；null/禁用/已删除一律拒绝且不可区分")
    void visibilityDetail() {
        assertThatCode(() -> ResourceVisibility.assertDetailAccessible(request("管理员", 1), null, null))
                .doesNotThrowAnyException();
        assertThatCode(() -> ResourceVisibility.assertDetailAccessible(request(null, null), 1, 0))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> ResourceVisibility.assertDetailAccessible(request(null, null), null, 0))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> ResourceVisibility.assertDetailAccessible(request("学生", 1), 1, null))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> ResourceVisibility.assertDetailAccessible(request("学生", 1), 2, 0))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> ResourceVisibility.assertDetailAccessible(request("学生", 1), 1, 1))
                .isInstanceOf(ForbiddenException.class);
    }

    // ================== UpdateGuard ==================

    @Test
    @DisplayName("D1. 空实体 400；仅主键或全 null 400；静态/transient/@TableId 被跳过；有可更新字段放行")
    void updateGuard() {
        assertThatThrownBy(() -> UpdateGuard.assertHasUpdatableFields(null))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> UpdateGuard.assertHasUpdatableFields(new OnlyIdEntity()))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> UpdateGuard.assertHasUpdatableFields(new StaticOnlyEntity()))
                .isInstanceOf(BadRequestException.class);
        assertThatCode(() -> UpdateGuard.assertHasUpdatableFields(new UpdatableEntity()))
                .doesNotThrowAnyException();
    }

    private static class OnlyIdEntity {
        @com.baomidou.mybatisplus.annotation.TableId
        private Integer id = 1;
        private transient String cache = "x";
        private static final String CONSTANT = "c";
    }

    private static class StaticOnlyEntity {
        private static final String CONSTANT = "c";
        private transient String cache = "t";
    }

    private static class UpdatableEntity {
        @com.baomidou.mybatisplus.annotation.TableId
        private Integer id = 1;
        private String name = "有值字段";
    }

    // ================== OwnershipGuard 写路径 / 身份一致性 ==================

    @Test
    @DisplayName("E1. assertWritableTarget：管理员目标非空放行/空拒绝；学生仅本人；心理老师放行；其他拒绝")
    void assertWritableTarget() {
        assertThatCode(() -> OwnershipGuard.assertWritableTarget(request("管理员", 9), new Object(), 1, 1))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> OwnershipGuard.assertWritableTarget(request("管理员", 9), null, 1, 1))
                .isInstanceOf(ForbiddenException.class);
        assertThatCode(() -> OwnershipGuard.assertWritableTarget(request("学生", 1), new Object(), 1, 1))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> OwnershipGuard.assertWritableTarget(request("学生", 2), new Object(), 1, 1))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> OwnershipGuard.assertWritableTarget(request("学生", 1), null, 1, 1))
                .isInstanceOf(ForbiddenException.class);
        assertThatCode(() -> OwnershipGuard.assertWritableTarget(request("心理老师", 3), null, 1, 1))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> OwnershipGuard.assertWritableTarget(request(null, 1), new Object(), 1, 1))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("E2. assertOwnerOrAdmin：管理员目标非空放行/空拒绝；学生仅本人；心理老师与其他拒绝")
    void assertOwnerOrAdmin() {
        assertThatCode(() -> OwnershipGuard.assertOwnerOrAdmin(request("管理员", 9), new Object(), 1))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> OwnershipGuard.assertOwnerOrAdmin(request("管理员", 9), null, 1))
                .isInstanceOf(ForbiddenException.class);
        assertThatCode(() -> OwnershipGuard.assertOwnerOrAdmin(request("学生", 1), new Object(), 1))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> OwnershipGuard.assertOwnerOrAdmin(request("学生", 2), new Object(), 1))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> OwnershipGuard.assertOwnerOrAdmin(request("心理老师", 3), new Object(), 1))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> OwnershipGuard.assertOwnerOrAdmin(request(null, 1), new Object(), 1))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("E3. resolveWriteOwner：学生强制本人/缺 id 拒绝；管理员须具名操作；心理老师保持现状；其他拒绝")
    void resolveWriteOwner() {
        assertThat(OwnershipGuard.resolveWriteOwner(request("学生", 7), null, 999)).isEqualTo(7);
        assertThatThrownBy(() -> OwnershipGuard.resolveWriteOwner(request("学生", null), null, 999))
                .isInstanceOf(ForbiddenException.class);
        assertThat(OwnershipGuard.resolveWriteOwner(
                request("管理员", 9), OwnershipGuard.AdminWriteOperation.UPDATE_APPOINTMENT, 3))
                .isEqualTo(3);
        assertThatThrownBy(() -> OwnershipGuard.resolveWriteOwner(request("管理员", 9), null, 3))
                .isInstanceOf(ForbiddenException.class);
        assertThat(OwnershipGuard.resolveWriteOwner(request("心理老师", 5), null, 3)).isEqualTo(3);
        assertThatThrownBy(() -> OwnershipGuard.resolveWriteOwner(request(null, 1), null, 3))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("E4. assertSelfOrAdmin：不存在拒绝；管理员放行；自助角色仅本人；跨角色拒绝")
    void assertSelfOrAdmin() {
        assertThatThrownBy(() -> OwnershipGuard.assertSelfOrAdmin(request("管理员", 9), "学生", 1, null))
                .isInstanceOf(ForbiddenException.class);
        assertThatCode(() -> OwnershipGuard.assertSelfOrAdmin(request("管理员", 9), "学生", 1, new Object()))
                .doesNotThrowAnyException();
        assertThatCode(() -> OwnershipGuard.assertSelfOrAdmin(request("学生", 1), "学生", 1, new Object()))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> OwnershipGuard.assertSelfOrAdmin(request("学生", 2), "学生", 1, new Object()))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> OwnershipGuard.assertSelfOrAdmin(request("学生", null), "学生", 1, new Object()))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> OwnershipGuard.assertSelfOrAdmin(request("心理老师", 1), "学生", 1, new Object()))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> OwnershipGuard.assertSelfOrAdmin(request("学生", 1), null, 1, new Object()))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("E5. assertCurrentIdentity / assertAdminOnly / assertCounselorNotAllowed 拒绝分支")
    void identityAndRoleGuards() {
        assertThatCode(() -> OwnershipGuard.assertCurrentIdentity(
                request("学生", 1, "student"), "学生", "student")).doesNotThrowAnyException();
        assertThatThrownBy(() -> OwnershipGuard.assertCurrentIdentity(
                request("学生", 1, "student"), "心理老师", "student")).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> OwnershipGuard.assertCurrentIdentity(
                request("学生", 1, "student"), "学生", "counselor")).isInstanceOf(ForbiddenException.class);

        assertThatCode(() -> OwnershipGuard.assertAdminOnly(request("管理员", 9))).doesNotThrowAnyException();
        assertThatThrownBy(() -> OwnershipGuard.assertAdminOnly(request("学生", 1)))
                .isInstanceOf(ForbiddenException.class);

        assertThatThrownBy(() -> OwnershipGuard.assertCounselorNotAllowed(request("心理老师", 3)))
                .isInstanceOf(ForbiddenException.class);
        assertThatCode(() -> OwnershipGuard.assertCounselorNotAllowed(request("学生", 1)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("E6. assertOwnership 目标为 null 一律拒绝（防存在性预言机）")
    void assertOwnershipNullTarget() {
        assertThatThrownBy(() -> OwnershipGuard.assertOwnership(
                request("管理员", 9), null, 1, 1)).isInstanceOf(ForbiddenException.class);
    }

    // ================== CounselorStudentScope / PasswordHasher ==================

    @Test
    @DisplayName("F1. hasApprovedRelation：studentId 为 null 直接 false（不触发回调）")
    void counselorStudentScopeNull() {
        CounselorStudentScope scope = new CounselorStudentScope(null);
        assertThat(scope.hasApprovedRelation(request("心理老师", 3), null)).isFalse();
    }

    @Test
    @DisplayName("F2. PasswordHasher：BCrypt 结构合法但 checkpw 抛异常时拒绝；短前缀安全日志")
    void passwordHasherDefensive() {
        String validShape = "$2a$10$" + "a".repeat(53);
        assertThat(PasswordHasher.matches("any", validShape)).isFalse();
        assertThat(PasswordHasher.matches("any", "$2a$")).isFalse();
        assertThat(PasswordHasher.matches(null, validShape)).isFalse();
        assertThat(PasswordHasher.matches("any", "")).isFalse();
        String hash = PasswordHasher.hash("secret123");
        assertThat(PasswordHasher.matches("secret123", hash)).isTrue();

        // 防御分支：BCrypt 解析抛 RuntimeException 也必须返回 false（绝不 500）
        try (org.mockito.MockedStatic<cn.hutool.crypto.digest.BCrypt> mocked =
                     org.mockito.Mockito.mockStatic(cn.hutool.crypto.digest.BCrypt.class)) {
            mocked.when(() -> cn.hutool.crypto.digest.BCrypt.checkpw(
                    org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyString()))
                    .thenThrow(new IllegalArgumentException("boom"));
            assertThat(PasswordHasher.matches("any", validShape)).isFalse();
        }
    }
}
