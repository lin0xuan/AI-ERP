package com.aierp.erp.role;

import com.aierp.mapper.SysDeptMapper;
import com.aierp.model.entity.SysRole;
import com.aierp.service.ISysDeptService;
import com.aierp.service.ISysRoleService;
import com.aierp.service.impl.SysRoleServiceImpl;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * M-08：清理半拆状态的角色部门数据权限死残留（项目不做部门行级隔离，真实隔离走 merchant_id 与显式权限校验）。
 */
class RoleDataScopeResidualCleanupTest {

    private static Path repoRoot() {
        Path cwd = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        return Files.exists(cwd.resolve("docs/qihang-erp.sql")) ? cwd : cwd.resolve("..").normalize();
    }

    private static String read(String rel) throws Exception {
        return Files.readString(repoRoot().resolve(rel), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    void brokenRoleDeptEndpointsAndEmptyShellMethodsAreRemoved() throws Exception {
        // 1. Controller 不再有查询不存在 sys_role_dept 表的 deptTree 端点，也不残留 deptService 死字段
        for (Method m : SysRoleControllerRef.controllerClass().getDeclaredMethods()) {
            assertNotEquals("deptTree", m.getName(), "SysRoleController 禁止保留查询 sys_role_dept 的 deptTree 死接口");
            var getMapping = m.getAnnotation(org.springframework.web.bind.annotation.GetMapping.class);
            if (getMapping != null) {
                for (String v : getMapping.value()) {
                    assertFalse(v.contains("deptTree"), "禁止暴露 role/deptTree 死映射: " + v);
                }
            }
        }
        String roleControllerSrc = read("erp-api/src/main/java/com/aierp/erp/controller/sys/SysRoleController.java");
        assertFalse(roleControllerSrc.contains("ISysDeptService"), "SysRoleController 不再依赖 ISysDeptService");
        assertFalse(roleControllerSrc.contains("deptService"), "SysRoleController 不再残留 deptService 字段");

        // 2. Service/Mapper 接口与实现不再有空壳 authDataScope / insertRoleDept / selectDeptListByRoleId
        assertTrue(Arrays.stream(ISysDeptService.class.getDeclaredMethods())
                .noneMatch(m -> m.getName().equals("selectDeptListByRoleId")), "ISysDeptService 删除 selectDeptListByRoleId");
        assertTrue(Arrays.stream(SysDeptMapper.class.getDeclaredMethods())
                .noneMatch(m -> m.getName().equals("selectDeptListByRoleId")), "SysDeptMapper 删除 selectDeptListByRoleId");
        assertTrue(Arrays.stream(ISysRoleService.class.getDeclaredMethods())
                .noneMatch(m -> m.getName().equals("authDataScope")), "ISysRoleService 删除假数据权限 authDataScope");
        assertTrue(Arrays.stream(SysRoleServiceImpl.class.getDeclaredMethods())
                .noneMatch(m -> m.getName().equals("authDataScope") || m.getName().equals("insertRoleDept")),
                "SysRoleServiceImpl 删除 authDataScope 与恒返回 1 的 insertRoleDept 空壳");

        String deptImplSrc = read("service/src/main/java/com/aierp/service/impl/SysDeptServiceImpl.java");
        assertFalse(deptImplSrc.contains("roleMapper"), "selectDeptListByRoleId 移除后 SysDeptServiceImpl 不再残留 roleMapper 字段");

        // 3. 全生产源码（排除 vue2 冻结工程）零引用 sys_role_dept，且注释死代码块清理干净
        String[] mainDirs = {
                "model/src/main/java", "service/src/main/java", "mapper/src/main/java", "mapper/src/main/resources",
                "erp-api/src/main/java", "security/src/main/java", "common/src/main/java"
        };
        for (String dir : mainDirs) {
            Path root = repoRoot().resolve(dir);
            if (!Files.exists(root)) continue;
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path p : walk.filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".java") || p.toString().endsWith(".xml")).toList()) {
                    String txt = Files.readString(p, StandardCharsets.UTF_8);
                    assertFalse(txt.contains("sys_role_dept"), p + " 仍引用不存在的 sys_role_dept 表");
                    assertFalse(txt.contains("roleDeptMapper") || txt.contains("SysRoleDept "),
                            p + " 仍残留 roleDept 注释死代码");
                }
            }
        }
        String deptXml = read("mapper/src/main/resources/mapper/sys/SysDeptMapper.xml");
        assertFalse(deptXml.contains("selectDeptListByRoleId"), "SysDeptMapper.xml 删除 selectDeptListByRoleId 查询");
    }

    @Test
    void roleMapperNeverWritesIneffectiveDataScopeAndVue3HasNoDataScopeConfig() throws Exception {
        String xml = read("mapper/src/main/resources/mapper/sys/SysRoleMapper.xml");
        MybatisConfiguration configuration = new MybatisConfiguration();
        XMLMapperBuilder builder = new XMLMapperBuilder(new StringReader(xml), configuration,
                "mapper/sys/SysRoleMapper.xml", configuration.getSqlFragments());
        builder.parse();

        SysRole role = new SysRole();
        role.setRoleId(99L);
        role.setRoleName("回归测试角色");
        role.setRoleKey("regression_data_scope_check");
        role.setRoleSort(1);
        role.setStatus("0");
        role.setDataScope("3"); // 即使 API 传了 dataScope，也不能静默写入一个后端根本不执行的假配置
        role.setUpdateBy("tester");
        role.setCreateBy("tester");

        MappedStatement insertMs = configuration.getMappedStatement("com.aierp.mapper.SysRoleMapper.insertRole");
        BoundSql insertBound = insertMs.getBoundSql(role);
        assertFalse(insertBound.getSql().toLowerCase().contains("data_scope"),
                "insertRole 不得写入后端完全不执行的 data_scope: " + insertBound.getSql());

        MappedStatement updateMs = configuration.getMappedStatement("com.aierp.mapper.SysRoleMapper.updateRole");
        String updateSql = updateMs.getBoundSql(role).getSql();
        assertFalse(updateSql.toLowerCase().contains("data_scope"),
                "updateRole 不得更新假数据权限 data_scope: " + updateSql);
        assertTrue(updateSql.contains("role_name"), "正常角色字段更新保留");

        // 只读回显兼容：data_scope 字段本身保留可读，不破坏历史查询
        assertNotNull(SysRole.class.getDeclaredField("dataScope"));

        // Vue3 工作工程不出现 dataScope 配置入口（冻结的 vue2 不检查）
        Path vue3Src = repoRoot().resolve("vue3/src");
        try (Stream<Path> walk = Files.walk(vue3Src)) {
            for (Path p : walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".vue") || p.toString().endsWith(".ts")).toList()) {
                String txt = Files.readString(p, StandardCharsets.UTF_8);
                assertFalse(txt.contains("dataScope"), p + " 不得重新引入无效 dataScope 配置");
            }
        }
    }

    private static final class SysRoleControllerRef {
        static Class<?> controllerClass() throws ClassNotFoundException {
            return Class.forName("com.aierp.erp.controller.sys.SysRoleController");
        }
    }
}
