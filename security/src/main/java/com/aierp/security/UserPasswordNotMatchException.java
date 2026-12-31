package com.aierp.security;


import com.aierp.common.exception.UserException;

/**
 * 用户名或密码不匹配异常（统一文案，防账号枚举）
 *
 * @author qihang
 */
public class UserPasswordNotMatchException extends UserException
{
    private static final long serialVersionUID = 1L;

    public UserPasswordNotMatchException()
    {
        super("user.password.not.match", null, "用户不存在或密码错误");
    }
}
