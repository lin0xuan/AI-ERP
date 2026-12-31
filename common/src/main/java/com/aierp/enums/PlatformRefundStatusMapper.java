package com.aierp.enums;

import com.alibaba.fastjson2.JSONObject;
import org.springframework.util.StringUtils;

import java.util.Locale;

/**
 * 平台原生售后状态/类型与订单状态 -> ERP 标准域 的唯一映射入口。
 *
 * 标准售后状态 status（o_refund.status / oms_shop_refund.status，合法域 0,1,2,3,4,5,6,8）：
 *   0 售后申请、1 售后关闭、2 售后处理中、3 退款中、4 售后成功、5 待用户处理、6 待买家发货、8 平台处理中。
 * 未知状态一律回落到 2（售后处理中），严禁把未知码透传或当成关闭(1)/成功(4)。
 */
public final class PlatformRefundStatusMapper {

    private PlatformRefundStatusMapper() {
    }

    /** 标准状态域校验：仅允许 0,1,2,3,4,5,6,8；null/7/越界一律安全回落为 2（售后处理中）。 */
    public static int ensureStandardStatus(Integer status) {
        if (status == null) return 2;
        return switch (status) {
            case 0, 1, 2, 3, 4, 5, 6, 8 -> status;
            default -> 2;
        };
    }

    /** 标准状态中文名（非空，短文案）。 */
    public static String standardLabel(Integer status) {
        if (status == null) return "售后处理中";
        return switch (status) {
            case 0 -> "售后申请";
            case 1 -> "售后关闭";
            case 2 -> "售后处理中";
            case 3 -> "退款中";
            case 4 -> "售后成功";
            case 5 -> "待用户处理";
            case 6 -> "待买家发货";
            case 8 -> "平台处理中";
            default -> "售后处理中";
        };
    }

    /** 标准售后状态 -> oms_shop_refund.refund_status（1待退款 2退款中 3退款成功 4退款失败 10退款关闭）。 */
    public static int omsRefundStatus(Integer standardStatus) {
        int s = ensureStandardStatus(standardStatus);
        return switch (s) {
            case 4 -> 3;
            case 1 -> 10;
            case 3 -> 2;
            default -> 1;
        };
    }

    /** 原始状态码字符串：null/空兜底 "UNKNOWN"，最长 50 字符。 */
    public static String codeOrUnknown(Object raw) {
        if (raw == null) return "UNKNOWN";
        String s = String.valueOf(raw).trim();
        if (!StringUtils.hasText(s)) return "UNKNOWN";
        return truncate(s, 50);
    }

    /** 按 UTF-16 安全边界截断（避免切断代理对），不超过 max 字符。 */
    public static String truncate(String s, int max) {
        if (s == null || max <= 0) return "";
        if (s.length() <= max) return s;
        int end = max;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, Math.max(0, end));
    }

    /** 标准订单状态码（11 显式映射 CANCEL，未知/null 归一 UNKNOWN）。 */
    public static String standardOrderStatusCode(Integer orderStatus) {
        if (orderStatus == null) return "UNKNOWN";
        return switch (orderStatus) {
            case 0 -> "NEW";
            case 1 -> "WAIT_SHIP";
            case 2 -> "SHIPPED";
            case 3 -> "COMPLETE";
            case 11 -> "CANCEL";
            case 12 -> "REFUND";
            case 13 -> "CLOSED";
            case 21 -> "WAIT_PAY";
            case 22 -> "LOCKED";
            case 29 -> "DELETED";
            case 101 -> "PART_SHIP";
            default -> "UNKNOWN";
        };
    }

    private static boolean isStandardOrderStatus(int code) {
        return switch (code) {
            case 0, 1, 2, 3, 11, 12, 13, 21, 22, 29, 101 -> true;
            default -> false;
        };
    }

    // ============================ 拼多多 PDD ============================

    public static int pddStatus(Integer raw) {
        if (raw == null) return 2;
        return switch (raw) {
            case 1, 2, 3 -> 0;                       // 买家申请/退货退款申请，待商家处理
            case 4, 5 -> 3;                          // 商家/平台同意退款，退款中
            case 6 -> 5;                             // 驳回退款，待买家处理
            case 7 -> 6;                             // 同意退货退款，待用户发货
            case 8 -> 8;                             // 平台处理中
            case 9, 11, 12, 13, 24 -> 1;             // 拒绝关闭/买家撤销/逾期关闭/维修关闭
            case 10, 16, 25 -> 4;                    // 退款成功/换货补寄成功/维修成功
            case 14, 15, 17, 18, 21, 22, 27, 31, 32, 33 -> 2; // 换货/补寄/维修各处理节点
            default -> 2;                            // 未知原生码 -> 处理中，绝不透传
        };
    }

    public static String pddStatusLabel(Integer raw) {
        if (raw == null) return "售后申请";
        return switch (raw) {
            case 1 -> "售后申请";
            case 2 -> "买家申请退款，待商家处理";
            case 3 -> "退货退款，待商家处理";
            case 4 -> "商家同意退款，退款中";
            case 5 -> "平台同意退款，退款中";
            case 6 -> "驳回退款，待买家处理";
            case 7 -> "已同意退货退款，待用户发货";
            case 8 -> "平台处理中";
            case 9 -> "平台拒绝退款，退款关闭";
            case 10 -> "退款成功";
            case 11 -> "买家撤销";
            case 12 -> "买家逾期未处理，退款失败";
            case 13 -> "买家逾期，超过有效期";
            case 14 -> "换货补寄待商家处理";
            case 15 -> "换货补寄待用户处理";
            case 16 -> "换货补寄成功";
            case 17 -> "换货补寄失败";
            case 18 -> "换货补寄待用户确认完成";
            case 21 -> "待商家同意维修";
            case 22 -> "待用户确认发货";
            case 24 -> "维修关闭";
            case 25 -> "维修成功";
            case 27 -> "待用户确认收货";
            case 31 -> "已同意拒收退款，待用户拒收";
            case 32 -> "补寄待商家发货";
            case 33 -> "待商家召回";
            default -> "未知售后状态";
        };
    }

    /** PDD afterSalesType：1仅退款 2退货退款 3换货 4补寄 5维修 -> 标准 type（11仅退款 10退货 20换货 80补发 30维修）。 */
    public static int pddType(Integer afterSalesType) {
        if (afterSalesType == null) return 11;
        return switch (afterSalesType) {
            case 1, 11 -> 11;
            case 2, 10 -> 10;
            case 3, 20 -> 20;
            case 4, 80 -> 80;
            case 5, 30 -> 30;
            default -> 11;
        };
    }

    /** PDD order_status：0待付款 1待发货 2已发货 3已签收 4已完成 5已取消 6已关闭。 */
    public static int pddOrderStatus(Integer raw) {
        if (raw == null) return 1;
        return switch (raw) {
            case 0 -> 21;
            case 1 -> 1;
            case 2, 3 -> 2;
            case 4 -> 3;
            case 5 -> 11;
            case 6 -> 13;
            default -> isStandardOrderStatus(raw) ? raw : 1;
        };
    }

    // ============================ 淘宝/天猫 TAO ============================

    public static int taoStatus(String raw) {
        if (!StringUtils.hasText(raw)) return 2;
        String s = raw.trim().toUpperCase(Locale.ROOT);
        return switch (s) {
            case "SUCCESS", "REFUND_SUCCESS", "TRADE_FINISHED" -> 4;
            case "CLOSED", "REFUND_CLOSE" -> 1;
            case "WAIT_SELLER_AGREE", "APPLY", "APPLYING" -> 0;
            case "WAIT_BUYER_RETURN_GOODS" -> 6;
            case "BUYER_RETURNED_GOODS", "WAIT_SELLER_CONFIRM_GOODS", "REFUNDING" -> "REFUNDING".equals(s) ? 3 : 2;
            case "SELLER_REFUSE_BUYER", "SELLER_REFUSE" -> 5;
            case "PLATFORM_INTERVENTION", "INTERVENTION" -> 8;
            default -> {
                try {
                    yield ensureStandardStatus(Integer.parseInt(s));
                } catch (NumberFormatException ex) {
                    yield 2;
                }
            }
        };
    }

    public static String taoStatusLabel(String raw) {
        if (!StringUtils.hasText(raw)) return "售后处理中";
        String s = raw.trim().toUpperCase(Locale.ROOT);
        return switch (s) {
            case "SUCCESS", "REFUND_SUCCESS" -> "退款成功";
            case "TRADE_FINISHED" -> "交易完成";
            case "CLOSED", "REFUND_CLOSE" -> "退款关闭";
            case "WAIT_SELLER_AGREE" -> "待卖家同意";
            case "APPLY", "APPLYING" -> "售后申请";
            case "WAIT_BUYER_RETURN_GOODS" -> "待买家退货";
            case "BUYER_RETURNED_GOODS", "WAIT_SELLER_CONFIRM_GOODS" -> "买家已退货，待卖家确认";
            case "REFUNDING" -> "退款中";
            case "SELLER_REFUSE_BUYER", "SELLER_REFUSE" -> "卖家拒绝退款，待买家处理";
            case "PLATFORM_INTERVENTION", "INTERVENTION" -> "平台介入处理中";
            default -> "售后处理中";
        };
    }

    public static int taoType(JSONObject rf) {
        if (rf == null) return 11;
        String dispute = rf.getString("dispute_type");
        if (StringUtils.hasText(dispute)) {
            return switch (dispute.trim().toUpperCase(Locale.ROOT)) {
                case "REFUND_AND_RETURN" -> 10;
                case "REFUND" -> 11;
                case "EXCHANGE" -> 20;
                case "REPAIR" -> 30;
                case "RESEND", "REISSUE" -> 80;
                default -> rf.getIntValue("has_good_return") == 1 ? 10 : 11;
            };
        }
        return rf.getIntValue("has_good_return") == 1 ? 10 : 11;
    }

    // ============================ 京东 JD ============================

    public static int jdStatus(Integer serviceStatus) {
        if (serviceStatus == null) return 2;
        return switch (serviceStatus) {
            case 10010 -> 4;                                  // 完成
            case 10004, 10005, 10011, 10012 -> 1;             // 审核关闭/拒绝关闭/取消关闭
            case 10000, 10001 -> 0;                           // 申请/待审核
            case 10020 -> 3;                                  // 退款中
            case 10002, 10003 -> 2;                           // 审核通过/待客户反馈/已取件等处理中
            default -> 2;
        };
    }

    public static String jdStatusLabel(Integer serviceStatus) {
        if (serviceStatus == null) return "售后处理中";
        return switch (serviceStatus) {
            case 10010 -> "售后完成";
            case 10004 -> "审核关闭";
            case 10005 -> "审核拒绝";
            case 10011, 10012 -> "售后关闭";
            case 10000 -> "服务单申请";
            case 10001 -> "待审核";
            case 10002 -> "审核通过，待处理";
            case 10003 -> "客户已发货/已取件";
            case 10020 -> "退款中";
            default -> "售后处理中";
        };
    }

    /** JD customerExpect：1退货 2换货 3维修 4仅退款 -> 标准 type。 */
    public static int jdType(Integer customerExpect) {
        if (customerExpect == null) return 11;
        return switch (customerExpect) {
            case 1, 10 -> 10;
            case 2, 20 -> 20;
            case 3, 30 -> 30;
            case 4, 5, 11 -> 11;
            default -> 11;
        };
    }

    // ============================ 抖音/抖店 DOU ============================

    public static int douStatus(Integer aftersaleStatus) {
        if (aftersaleStatus == null) return 2;
        return switch (aftersaleStatus) {
            case 0, 1 -> 0;                    // 售后申请
            case 2, 6 -> 2;                    // 处理中 / 待商家同意（处理中）
            case 3, 7 -> 5;                    // 商家拒绝，待买家处理
            case 4, 8 -> 6;                    // 待买家退货
            case 5, 9 -> 2;                    // 买家已退货，待商家确认收货（处理中）
            case 10 -> 3;                      // 退款中
            case 11, 12 -> 4;                  // 退款成功 / 售后成功
            case 13, 28 -> 1;                  // 售后关闭 / 售后失败终态
            case 14, 15 -> 2;                  // 换货待发货/待收货
            case 16 -> 4;                      // 换货成功
            case 27, 29 -> 8;                  // 平台介入中
            default -> 2;
        };
    }

    public static String douStatusLabel(Integer aftersaleStatus) {
        if (aftersaleStatus == null) return "售后处理中";
        return switch (aftersaleStatus) {
            case 0, 1 -> "售后申请";
            case 6 -> "待商家同意售后申请";
            case 2 -> "售后处理中";
            case 3, 7 -> "商家拒绝，待买家处理";
            case 4, 8 -> "待买家退货";
            case 5, 9 -> "待商家确认收货";
            case 10 -> "退款中";
            case 11 -> "退款成功";
            case 12 -> "售后成功";
            case 13 -> "售后关闭";
            case 28 -> "售后失败关闭";
            case 14 -> "换货待商家发货";
            case 15 -> "换货待买家收货";
            case 16 -> "换货成功";
            case 27, 29 -> "平台介入处理中";
            default -> "售后处理中";
        };
    }

    /** DOU aftersale_type：0未发货仅退款 1已发货仅退款 2退货退款 3换货 4维修 5补发。 */
    public static int douType(Integer aftersaleType) {
        if (aftersaleType == null) return 11;
        return switch (aftersaleType) {
            case 0, 1, 11 -> 11;
            case 2, 10 -> 10;
            case 3, 20 -> 20;
            case 4, 30 -> 30;
            case 5, 80 -> 80;
            default -> 11;
        };
    }

    public static int douOrderStatus(Integer raw) {
        if (raw == null) return 1;
        return switch (raw) {
            case 10 -> 21;
            case 20 -> 1;
            case 21 -> 101;
            case 22 -> 2;
            case 30 -> 3;
            case 40 -> 11;
            case 50 -> 13;
            default -> isStandardOrderStatus(raw) ? raw : 1;
        };
    }

    // ============================ 微信小店 WEI ============================

    public static int weiStatus(String raw) {
        if (!StringUtils.hasText(raw)) return 2;
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "WAIT_SELLER_ACCEPT" -> 0;
            case "MERCHANT_PROCESSING", "SELLER_PROCESSING", "WAIT_SELLER_RECEIVE", "BUYER_RETURNED" -> 2;
            case "SELLER_ACCEPT_REFUND", "MERCHANT_REFUNDING", "REFUNDING" -> 3;
            case "MERCHANT_REFUND_SUCCESS", "REFUND_SUCCESS", "MERCHANT_EXCHANGE_SUCCESS", "EXCHANGE_SUCCESS", "MERCHANT_REPAIR_SUCCESS" -> 4;
            case "SELLER_REFUSE_REFUND", "MERCHANT_REJECT", "SELLER_REFUSE" -> 5;
            case "WAIT_BUYER_RETURN", "MERCHANT_WAIT_BUYER_RETURN" -> 6;
            case "PLATFORM_PROCESSING", "PLATFORM_INTERVENTION" -> 8;
            case "REFUND_CLOSE", "MERCHANT_REFUND_CLOSE", "CLOSED", "CANCEL", "MERCHANT_CANCEL" -> 1;
            default -> 2;
        };
    }

    public static String weiStatusLabel(String raw) {
        if (!StringUtils.hasText(raw)) return "售后处理中";
        String s = raw.trim().toUpperCase(Locale.ROOT);
        return switch (s) {
            case "WAIT_SELLER_ACCEPT" -> "待商家受理";
            case "MERCHANT_PROCESSING", "SELLER_PROCESSING" -> "商家处理中";
            case "SELLER_ACCEPT_REFUND", "MERCHANT_REFUNDING", "REFUNDING" -> "退款中";
            case "MERCHANT_REFUND_SUCCESS", "REFUND_SUCCESS" -> "退款成功";
            case "MERCHANT_EXCHANGE_SUCCESS", "EXCHANGE_SUCCESS" -> "换货成功";
            case "MERCHANT_REPAIR_SUCCESS" -> "维修成功";
            case "SELLER_REFUSE_REFUND", "MERCHANT_REJECT", "SELLER_REFUSE" -> "商家拒绝，待用户处理";
            case "WAIT_BUYER_RETURN", "MERCHANT_WAIT_BUYER_RETURN" -> "待买家退货";
            case "WAIT_SELLER_RECEIVE", "BUYER_RETURNED" -> "买家已退货，待商家收货";
            case "PLATFORM_PROCESSING", "PLATFORM_INTERVENTION" -> "平台处理中";
            case "REFUND_CLOSE", "MERCHANT_REFUND_CLOSE", "CLOSED" -> "售后关闭";
            case "CANCEL", "MERCHANT_CANCEL" -> "售后取消";
            default -> "售后处理中";
        };
    }

    public static int weiType(String raw) {
        if (!StringUtils.hasText(raw)) return 11;
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "RETURN", "RETURN_REFUND" -> 10;
            case "EXCHANGE" -> 20;
            case "REPAIR" -> 30;
            case "RESEND", "REISSUE" -> 80;
            case "REFUND", "ONLY_REFUND", "CANCEL" -> 11;
            default -> 11;
        };
    }

    /** WEI 订单状态：已是标准状态码则保留（原样字符串码由 weiOrderStatusCode 映射），未知非标准码安全归一。 */
    public static int weiOrderStatus(Integer raw) {
        if (raw == null) return 1;
        return isStandardOrderStatus(raw) ? raw : 1;
    }

    // ============================ 快手 KWAI ============================

    public static int kwaiStatus(Integer refundStatus) {
        if (refundStatus == null) return 2;
        return switch (refundStatus) {
            case 1, 10 -> 0;
            case 2, 20 -> 2;
            case 3, 30, 101 -> 3;
            case 4, 40 -> 4;
            case 5, 50 -> 1;
            case 6, 60 -> 5;
            case 70, 71 -> 8;
            default -> 2;
        };
    }

    public static String kwaiStatusLabel(Integer refundStatus) {
        if (refundStatus == null) return "售后申请";
        return switch (refundStatus) {
            case 1, 10 -> "退款申请待审核";
            case 2, 20 -> "商家处理中";
            case 3, 30, 101 -> "退款中";
            case 4, 40 -> "退款成功";
            case 5, 50 -> "退款关闭";
            case 6, 60 -> "商家拒绝，待用户处理";
            case 70, 71 -> "平台处理中";
            default -> "未知售后状态(" + truncate(String.valueOf(refundStatus), 20) + ")";
        };
    }

    public static int kwaiType(Integer refundType) {
        if (refundType == null) return 11;
        return switch (refundType) {
            case 1, 11 -> 11;
            case 2, 10 -> 10;
            case 3, 20 -> 20;
            case 4, 80 -> 80;
            case 5, 30 -> 30;
            default -> 11;
        };
    }

    public static int kwaiOrderStatus(Integer raw) {
        if (raw == null) return 1;
        return switch (raw) {
            case 10 -> 21;
            case 20 -> 1;
            case 30, 40 -> 2;
            case 50 -> 3;
            case 60 -> 13;
            case 70 -> 11;
            default -> isStandardOrderStatus(raw) ? raw : 1;
        };
    }

    // ============================ 小红书 XHS ============================

    public static int xhsStatus(Integer status) {
        if (status == null) return 2;
        return switch (status) {
            case 1 -> 0;                   // 待审核 -> 售后申请
            case 2 -> 6;                   // 待买家寄回
            case 3 -> 2;                   // 买家已寄回待商家确认
            case 4, 11 -> 4;               // 已完成 / 退款成功
            case 5, 6, 15 -> 1;            // 已取消 / 已关闭
            case 9 -> 5;                   // 商家审核拒绝，待用户处理
            case 10 -> 3;                  // 退款中
            case 14, 16 -> 8;              // 平台介入中
            default -> 2;
        };
    }

    public static String xhsStatusLabel(Integer status) {
        if (status == null) return "售后处理中";
        return switch (status) {
            case 1 -> "待审核";
            case 2 -> "待买家寄回";
            case 3 -> "买家已寄回，待商家确认";
            case 4 -> "售后已完成";
            case 5 -> "已取消";
            case 6 -> "售后已关闭";
            case 9 -> "商家审核拒绝，待用户处理";
            case 10 -> "退款中";
            case 11 -> "退款成功";
            case 14, 16 -> "平台介入处理中";
            case 15 -> "售后已关闭";
            default -> "售后处理中";
        };
    }

    public static int xhsType(Integer returnType) {
        if (returnType == null) return 11;
        return switch (returnType) {
            case 1, 10 -> 10;
            case 2, 20 -> 20;
            case 3, 4, 5, 11 -> 11;
            case 6, 80 -> 80;
            default -> 11;
        };
    }

    /** 小红书订单状态（真实 SDK 域）：1待付款 2已支付处理中 3清关中 4待发货 5部分发货 6待收货 7已完成 8已关闭 9已取消 10换货申请中。 */
    public static int xhsOrderStatus(Integer raw) {
        if (raw == null) return 1;
        return switch (raw) {
            case 1, 2 -> 21;
            case 3, 4 -> 1;
            case 5 -> 101;
            case 6 -> 2;
            case 7 -> 3;
            case 8 -> 13;
            case 9 -> 11;
            case 10 -> 12;
            default -> isStandardOrderStatus(raw) ? raw : 1;
        };
    }
}
