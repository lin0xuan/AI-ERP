package com.aierp.open.common;

/** @deprecated 统一使用 {@link com.aierp.open.dou.utils.MD5Utils}。 */
@Deprecated
public final class MD5Utils {
    private MD5Utils() {}

    public static String MD5Encode(String origin) {
        return com.aierp.open.dou.utils.MD5Utils.MD5Encode(origin);
    }

    public static String byteArrayToHexString(byte[] bytes) {
        return com.aierp.open.dou.utils.MD5Utils.byteArrayToHexString(bytes);
    }

    public static String byteToHexString(byte value) {
        return com.aierp.open.dou.utils.MD5Utils.byteToHexString(value);
    }
}
