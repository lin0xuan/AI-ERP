package com.aierp.common;
/**
 * 描述：Service 内部 ResultVo 业务结果码枚举（与 HTTP 层 AjaxResult 分离）。
 * 分层约定：内部 Service 返回 ResultVo.code=0 表示成功；Controller 转为 AjaxResult 后 code=200 表示成功，
 * code=2001(API_FAIL) 为统一业务拒绝码。此处所有枚举数值全局唯一，1401 专用于平台/店铺授权过期引导重新授权。
 *
 * @author qlp
 * @date 2019-04-10 10:31
 */
public enum ResultVoEnum {
    SUCCESS("成功", 0),
    CONFIG_ERROR("ConfigError", 1011),//配置错误
    NotFound("NotFound", 1404),//没有找到
    TokenFail("TokenFail", 1402),//Token 失效业务码（区别于 1401 店铺授权过期）
    Unable("Unable", 1403),//无法处理
    UNAUTHORIZED("UNAUTHORIZED", 1401),//平台/店铺授权过期业务码（前端引导跳店铺重授权，非 HTTP 401）
    StateError("StateError", 1502),//状态错误
    Locking("Locking", 1405),//锁定，不能操作
    NumberLess("数量不足", 1406),
    StatusError("状态不正确", 1407),
    DataError("DataError", 1500),//数据错误，不能操作
    DataExist("DataExist", 1800),//数据已存在，不能操作
    ParamsError("参数错误", 1505),//参数错误
    HasAssociatedData("存在关联数据", 1501),//存在关联数据
    Exist("已存在相同的数据", 1503),//已存在相同的数据（区别于 1502 状态错误）
    SystemException("系统异常", 1506),//系统异常（区别于 1505 参数错误）
    Fail("失败", 1001),
    API_FAIL("失败", 2001);

    private String name;
    private int index;

    // 构造方法
    private ResultVoEnum(String name, int index) {
        this.name = name;
        this.index = index;
    }

    /** 按业务编码查询展示文案。 */
    public static String getLabelByCode(int index) {
        for (ResultVoEnum c : ResultVoEnum.values()) {
            if (c.getIndex() == index) {
                return c.name;
            }
        }
        return null;
    }

    /**
     * @deprecated 静态方法与实例 getName() 同名易混淆，请改用 getLabelByCode(int)。
     */
    @Deprecated
    public static String getName(int index) {
        return getLabelByCode(index);
    }

    // get set 方法
    /** 返回展示文案（标签），数字编码请使用 getCode() / getIndex()。 */
    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getIndex() {
        return index;
    }

    /** 与 getIndex() 等价的语义化方法：返回业务编码。 */
    public int getCode() {
        return index;
    }

    public void setIndex(int index) {
        this.index = index;
    }
}
