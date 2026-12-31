package com.aierp.model.util;

import com.aierp.model.entity.ShopOrder;
import com.aierp.model.entity.ShopOrderItem;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.Set;

/**
 * 店铺订单子单归一化：统一子单号生成规则、金额与数量兜底。
 * 供 saveOrder 与各平台 toOrder 转换器共同调用，保证订单侧与售后侧 sub_order_id 口径一致。
 */
public final class OrderItemNormalizer {

    private OrderItemNormalizer() {
    }

    /**
     * 统一子单号规则：优先使用非空平台子单号；为空时生成确定性的 orderId-skuId（无 skuId 用 productId），
     * 超过 50 字符时带稳定哈希后缀截断，保证跨次拉取幂等且兼容 varchar(50)。
     */
    public static String subOrderKey(String orderId, String skuId, String productId, String existingSubOrderId) {
        if (StringUtils.hasText(existingSubOrderId)) {
            return truncate50(existingSubOrderId.trim());
        }
        String oid = StringUtils.hasText(orderId) ? orderId.trim() : "UNKNOWN";
        String sku = StringUtils.hasText(skuId) ? skuId.trim()
                : (StringUtils.hasText(productId) ? productId.trim() : "item");
        String base = oid + "-" + sku;
        if (base.length() <= 50) return base;
        // 37 + 1 + 12 = 50，十进制长整数字符串无哈希符号问题
        String hashSuffix = String.format("%012d", Math.floorMod((long) base.hashCode(), 1000000000000L));
        return base.substring(0, 37) + "-" + hashSuffix;
    }

    private static String truncate50(String s) {
        return s.length() <= 50 ? s : s.substring(0, 50);
    }

    /**
     * 归一化订单子单（不修改 refundStatus，由调用方按新增/更新语义显式处理）：
     * - 补 orderId、确定性 subOrderId（同单重复键自动加序号且幂等）
     * - quantity/salePrice/itemAmount/realPrice/payment 非空兜底
     */
    public static void normalizeItems(ShopOrder order) {
        if (order == null || order.getItems() == null) return;
        Set<String> used = new HashSet<>();
        for (ShopOrderItem it : order.getItems()) {
            if (it == null) continue;
            if (!StringUtils.hasText(it.getOrderId()) && StringUtils.hasText(order.getOrderId())) {
                it.setOrderId(order.getOrderId());
            }
            String key = subOrderKey(order.getOrderId(), it.getSkuId(), it.getProductId(), it.getSubOrderId());
            if (!used.add(key)) {
                String base = key.length() > 47 ? key.substring(0, 47) : key;
                int seq = 2;
                while (!used.add(base + "-" + seq)) {
                    seq++;
                }
                key = base + "-" + seq;
            }
            it.setSubOrderId(key);
            if (it.getQuantity() == null || it.getQuantity() <= 0) {
                it.setQuantity(1);
            }
            if (it.getSalePrice() == null) {
                it.setSalePrice(0);
            }
            if (it.getItemAmount() == null) {
                it.setItemAmount(it.getSalePrice() * it.getQuantity());
            }
            if (it.getRealPrice() == null) {
                it.setRealPrice(it.getSalePrice());
            }
            if (it.getPayment() == null) {
                it.setPayment(it.getItemAmount());
            }
        }
    }
}
