package com.aierp.security.service;

import com.aierp.common.ServiceException;
import com.aierp.common.config.RedisCache;
import com.aierp.common.constant.CacheConstants;
import com.aierp.common.exception.CaptchaException;
import com.aierp.common.exception.CaptchaExpireException;
import com.aierp.common.utils.DateUtils;
import com.aierp.common.utils.IpUtils;
import com.aierp.common.utils.ServletUtils;
import com.aierp.common.utils.StringUtils;
import com.aierp.mapper.SysConfigMapper;
import com.aierp.model.entity.SysConfig;
import com.aierp.model.entity.SysUser;
import com.aierp.security.AuthenticationContextHolder;
import com.aierp.security.LoginUser;
import com.aierp.security.TokenService;
import com.aierp.security.UserPasswordNotMatchException;
import com.aierp.service.ISysUserService;
import com.aierp.service.SysConfigService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.AccountStatusException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

/**
 * 登录校验服务（生产级安全加固版）。
 * 对外统一模糊提示防账号枚举；验证码一次性消费；IP 黑名单；Redis 失败计数锁定窗口；
 * 每次尝试写入 sys_logininfor 审计日志（审计故障不阻断登录）。
 */
@Component
public class SysLoginService
{
    private static final Logger log = LoggerFactory.getLogger(SysLoginService.class);

    /** 登录时密码最大长度仅作 DoS 防护（128 位），不在登录入口拒绝超过 20 位的既有密码（改密接口另行限制强度）。 */
    private static final int LOGIN_MAX_PASSWORD_LENGTH = 128;
    private static final int LOGIN_MAX_USERNAME_LENGTH = 64;
    private static final int DEFAULT_MAX_RETRY_COUNT = 5;
    private static final int DEFAULT_LOCK_MINUTES = 10;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private AuthenticationManager authenticationManager;

    @Autowired
    private RedisCache redisCache;

    @Autowired
    private ISysUserService userService;

    @Autowired
    private SysConfigService configService;

    @Autowired
    private SysConfigMapper configMapper;

    @Autowired
    private LoginAttemptGuard loginAttemptGuard;

    @Autowired
    private LoginLogRecorder loginLogRecorder;

    public String login(String username, String password, String code, String uuid)
    {
        String safeUsername = username == null ? "" : username.trim();
        String ip = currentIp();

        // 1. IP 黑名单校验（配置读取异常按未配置处理，不泄露账号状态）
        String blackList = readConfigValue("sys.login.blackIPList", "");
        if (StringUtils.isNotEmpty(blackList) && !"unknown".equals(ip) && IpUtils.isMatchedIp(blackList, ip))
        {
            log.warn("登录被 IP 黑名单拦截: ip={}", ip);
            loginLogRecorder.record(safeUsername, LoginLogRecorder.STATUS_FAIL, "登录失败：IP 黑名单拦截", ip);
            throw new ServiceException("当前IP已被限制登录，请联系管理员");
        }

        // 2. 验证码校验（失败同样写审计日志，且验证码在 Redis 中一次性消费）
        try
        {
            validateCaptcha(safeUsername, code, uuid);
        }
        catch (CaptchaException e)
        {
            loginLogRecorder.record(safeUsername, LoginLogRecorder.STATUS_FAIL, "登录失败：" + e.getMessage(), ip);
            throw e;
        }

        // 3. 登录前置基础校验（统一模糊文案）
        loginPreCheck(safeUsername, password);

        // 4. 锁定窗口检查：按用户名计数（账号是否存在对外行为一致，防枚举）
        long maxRetry = getMaxRetryCount();
        long lockMinutes = getLockMinutes();
        long currentFails = safeCurrentFailures(safeUsername);
        if (maxRetry > 0 && currentFails >= maxRetry)
        {
            loginLogRecorder.record(safeUsername, LoginLogRecorder.STATUS_FAIL, "登录失败：错误次数过多账号锁定中", ip);
            throw new ServiceException(buildLockMessage(lockMinutes));
        }

        // 5. 用户口令认证
        Authentication authentication;
        try
        {
            UsernamePasswordAuthenticationToken authenticationToken = new UsernamePasswordAuthenticationToken(safeUsername, password);
            AuthenticationContextHolder.setContext(authenticationToken);
            authentication = authenticationManager.authenticate(authenticationToken);
        }
        catch (Exception e)
        {
            if (!isExpectedAuthFailure(e))
            {
                log.error("登录认证发生基础设施/非预期异常: username={}", safeUsername, e);
                loginLogRecorder.record(safeUsername, LoginLogRecorder.STATUS_FAIL, "登录服务异常", ip);
                throw new ServiceException("登录服务暂时不可用，请稍后重试");
            }
            long failCount = currentFails + 1;
            try
            {
                failCount = loginAttemptGuard.recordFailure(safeUsername, Math.max(60L, lockMinutes * 60L));
            }
            catch (Exception redisEx)
            {
                log.error("Redis 登录失败计数异常（继续拒绝本次登录）: {}", redisEx.toString());
            }
            if (maxRetry > 0 && failCount >= maxRetry)
            {
                log.warn("连续登录失败达到阈值，已触发临时锁定: username={}", safeUsername);
                loginLogRecorder.record(safeUsername, LoginLogRecorder.STATUS_FAIL, "登录失败：错误次数达到上限已锁定", ip);
                throw new ServiceException(buildLockMessage(lockMinutes));
            }
            loginLogRecorder.record(safeUsername, LoginLogRecorder.STATUS_FAIL, "登录失败：用户不存在或密码错误", ip);
            log.info("登录认证未通过: username={}, reason={}", safeUsername, e.getClass().getSimpleName());
            throw new UserPasswordNotMatchException();
        }
        finally
        {
            AuthenticationContextHolder.clearContext();
        }

        // 6. 认证成功：清零失败计数、写成功审计、更新最近登录信息、签发 JWT
        try
        {
            loginAttemptGuard.reset(safeUsername);
        }
        catch (Exception redisEx)
        {
            log.warn("登录成功后清除失败计数异常: {}", redisEx.toString());
        }
        loginLogRecorder.record(safeUsername, LoginLogRecorder.STATUS_SUCCESS, "登录成功", ip);
        LoginUser loginUser = (LoginUser) authentication.getPrincipal();
        try
        {
            recordLoginInfo(loginUser.getUserId());
        }
        catch (Exception ex)
        {
            log.warn("更新最近登录信息失败（不影响登录）: {}", ex.toString());
        }
        return tokenService.createToken(loginUser);
    }

    /**
     * 登录前置校验：统一抛出 UserPasswordNotMatchException，绝不使用 UserNotExistsException 暴露账号是否存在。
     */
    public void loginPreCheck(String username, String password)
    {
        if (StringUtils.isEmpty(username) || StringUtils.isEmpty(password) || username.trim().isEmpty())
        {
            throw new UserPasswordNotMatchException();
        }
        if (username.trim().length() > LOGIN_MAX_USERNAME_LENGTH || password.length() > LOGIN_MAX_PASSWORD_LENGTH)
        {
            throw new UserPasswordNotMatchException();
        }
    }

    /**
     * 校验验证码：开启时强制要求非空匹配，且在 Redis 读取后立即删除（一次性消费防爆破/重放）。
     */
    public void validateCaptcha(String username, String code, String uuid)
    {
        boolean captchaEnabled;
        try
        {
            captchaEnabled = configService.selectCaptchaEnabled();
        }
        catch (Exception e)
        {
            log.warn("读取验证码开关配置异常，按默认开启处理: {}", e.toString());
            captchaEnabled = true;
        }
        if (captchaEnabled)
        {
            String verifyKey = CacheConstants.CAPTCHA_CODE_KEY + StringUtils.nvl(uuid, "");
            String captcha = null;
            try
            {
                captcha = redisCache.getCacheObject(verifyKey);
            }
            catch (Exception e)
            {
                log.error("读取验证码 Redis 缓存异常: {}", e.toString());
            }
            try
            {
                redisCache.deleteObject(verifyKey);
            }
            catch (Exception e)
            {
                log.warn("消费删除验证码缓存异常: {}", e.toString());
            }
            if (StringUtils.isEmpty(captcha))
            {
                throw new CaptchaExpireException();
            }
            if (StringUtils.isEmpty(code) || code.trim().isEmpty() || !captcha.equalsIgnoreCase(code.trim()))
            {
                throw new CaptchaException();
            }
        }
    }

    /**
     * 记录最近登录信息
     */
    public void recordLoginInfo(Long userId)
    {
        SysUser sysUser = new SysUser();
        sysUser.setUserId(userId);
        sysUser.setLoginIp(IpUtils.getIpAddr());
        sysUser.setLoginDate(DateUtils.getNowDate());
        userService.updateUserProfile(sysUser);
    }

    private long safeCurrentFailures(String username) {
        try {
            return loginAttemptGuard.currentFailures(username);
        } catch (Exception e) {
            log.error("读取 Redis 登录失败计数异常（按未锁定处理，继续认证）: {}", e.toString());
            return 0L;
        }
    }

    private long getMaxRetryCount() {
        return parsePositiveInt(readConfigValue("sys.user.password.maxRetryCount", String.valueOf(DEFAULT_MAX_RETRY_COUNT)), DEFAULT_MAX_RETRY_COUNT);
    }

    private long getLockMinutes() {
        return parsePositiveInt(readConfigValue("sys.user.password.lockTime", String.valueOf(DEFAULT_LOCK_MINUTES)), DEFAULT_LOCK_MINUTES);
    }

    private static long parsePositiveInt(String value, int fallback) {
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private String readConfigValue(String key, String defaultValue) {
        try {
            java.util.List<SysConfig> rows = configMapper.selectList(new QueryWrapper<SysConfig>().eq("config_key", key).last("LIMIT 1"));
            if (rows != null && !rows.isEmpty() && rows.get(0) != null && StringUtils.isNotEmpty(rows.get(0).getConfigValue())) {
                return rows.get(0).getConfigValue().trim();
            }
        } catch (Exception e) {
            log.debug("读取系统参数 {} 失败，使用默认值: {}", key, e.toString());
        }
        return defaultValue;
    }

    private String currentIp() {
        try {
            HttpServletRequest request = ServletUtils.getRequest();
            return request != null ? IpUtils.getIpAddr(request) : "unknown";
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String buildLockMessage(long lockMinutes) {
        return "账号或密码连续输入错误次数过多，请" + Math.max(1L, lockMinutes) + "分钟后再试";
    }

    /** 沿 cause 链识别正常口令/账号状态校验失败，与数据库宕机、代码 Bug 等基础设施异常区分开。 */
    private static boolean isExpectedAuthFailure(Throwable e) {
        int depth = 0;
        for (Throwable cur = e; cur != null && depth < 8; cur = cur.getCause(), depth++) {
            if (cur instanceof BadCredentialsException
                    || cur instanceof UsernameNotFoundException
                    || cur instanceof AccountStatusException
                    || cur instanceof InternalAuthenticationServiceException
                    || cur instanceof ServiceException) {
                return true;
            }
            if (cur.getCause() == cur) break;
        }
        return false;
    }
}
