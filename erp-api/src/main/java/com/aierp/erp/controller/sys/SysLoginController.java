package com.aierp.erp.controller.sys;

import com.aierp.model.entity.SysUser;
import com.aierp.model.LoginBody;
import com.aierp.model.SysMenu;

import com.aierp.security.common.Constants;
import com.aierp.common.AjaxResult;
import com.aierp.security.common.SecurityUtils;
import com.aierp.security.service.SysLoginService;
import com.aierp.service.ISysMenuService;
import com.aierp.service.SysPermissionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.Set;
import com.aierp.security.annotation.AuthenticatedOnly;

/**
 * 登录验证
 * 
 * @author qihang
 */
@RestController
public class SysLoginController
{
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SysLoginController.class);

    @Autowired
    private SysLoginService loginService;

    @Autowired
    private ISysMenuService menuService;

    @Autowired
    private SysPermissionService permissionService;

    /**
     * 登录方法
     * 
     * @param loginBody 登录信息
     * @return 结果
     */
    @PostMapping("/api/sys-api/login")
    public AjaxResult login(@RequestBody LoginBody loginBody)
    {
        try {
            AjaxResult ajax = AjaxResult.success();
            String token = loginService.login(loginBody.getUsername(), loginBody.getPassword(), loginBody.getCode(),
                    loginBody.getUuid());
            ajax.put(Constants.TOKEN, token);
            return ajax;
        } catch (com.aierp.common.ServiceException e) {
            String msg = e.getMessage();
            return AjaxResult.error(msg != null && !msg.isBlank() ? msg : "登录失败");
        } catch (com.aierp.common.exception.UserException e) {
            String msg = e.getMessage();
            return AjaxResult.error(msg != null && !msg.isBlank() ? msg : "登录失败");
        } catch (Exception e) {
            log.error("登录接口发生未预期异常", e);
            return AjaxResult.error("登录服务暂时不可用，请稍后重试");
        }
    }

    /**
     * 获取用户信息
     * 
     * @return 用户信息
     */
    @AuthenticatedOnly(reason = "获取当前登录用户本人的用户信息与可见菜单路由，前端登录初始化必调")
    @GetMapping("/api/sys-api/getInfo")
    public AjaxResult getInfo()
    {
        SysUser user = SecurityUtils.getLoginUser().getUser();
        // 角色集合
        Set<String> roles = permissionService.getRolePermission(user);
        // 权限集合
        Set<String> permissions = permissionService.getMenuPermission(user);
        AjaxResult ajax = AjaxResult.success();
        ajax.put("user", user);
        ajax.put("roles", roles);
        ajax.put("permissions", permissions);
        return ajax;
    }

    /**
     * 获取路由信息
     * 
     * @return 路由信息
     */
    @AuthenticatedOnly(reason = "获取当前登录用户本人的用户信息与可见菜单路由，前端登录初始化必调")
    @GetMapping("/api/sys-api/getRouters")
    public AjaxResult getRouters()
    {
        Long userId = SecurityUtils.getUserId();
        List<SysMenu> menus = menuService.selectMenuTreeByUserId(userId);
        return AjaxResult.success(menuService.buildMenus(menus));
    }
}
