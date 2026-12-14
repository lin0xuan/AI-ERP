package com.aierp.open.common;

/** @deprecated 统一使用 {@link com.aierp.open.dou.utils.Md5Util}。 */
@Deprecated
public final class Md5Util {
    private Md5Util() {}

    public static String MD5(String value) {
        return com.aierp.open.dou.utils.Md5Util.MD5(value);
    }

    public static String MD5Encode(String origin, String charsetName) {
        return com.aierp.open.dou.utils.Md5Util.MD5Encode(origin, charsetName);
    }
}
