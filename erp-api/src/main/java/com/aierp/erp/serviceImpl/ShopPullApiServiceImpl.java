package com.aierp.erp.serviceImpl;

import com.aierp.common.ResultVo;
import com.aierp.erp.mq.MqConsumer;
import com.aierp.erp.pull.DouShopPull;
import com.aierp.erp.pull.JdShopPull;
import com.aierp.erp.pull.KwaiShopPull;
import com.aierp.erp.pull.PddShopPull;
import com.aierp.erp.pull.PullKit;
import com.aierp.erp.pull.TaoShopPull;
import com.aierp.erp.pull.WeiShopPull;
import com.aierp.erp.pull.XhsShopPull;
import com.aierp.erp.service.ShopPullApiService;
import com.aierp.model.entity.OShop;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Routes a shop pull to the platform importer. Amazon and Shopify stay in {@link CrossBorderPullService}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShopPullApiServiceImpl implements ShopPullApiService {

    private final PullKit kit;
    private final PddShopPull pdd;
    private final TaoShopPull tao;
    private final JdShopPull jd;
    private final DouShopPull dou;
    private final WeiShopPull wei;
    private final KwaiShopPull kwai;
    private final XhsShopPull xhs;
    private final CrossBorderPullService crossBorderPullService;
    private final MqConsumer mqConsumer;

    @Override
    public ResultVo<String> pullOrder(Long shopId, String startTime, String endTime) {
        OShop shop = kit.getShop(shopId);
        if (shop == null) return ResultVo.error("店铺不存在");
        if (!StringUtils.hasText(startTime)) return ResultVo.error("请选择订单日期");
        long begin = System.currentTimeMillis();
        ResultVo<String> result = switch (shop.getType()) {
            case 300 -> pdd.pullPddOrder(shop, startTime, endTime, begin);
            case 100 -> tao.pullTaoOrder(shop, startTime, endTime, begin);
            case 200 -> jd.pullJdOrder(shop, startTime, endTime, begin);
            case 400 -> dou.pullDouOrder(shop, startTime, endTime, begin);
            case 500 -> wei.pullWeiOrder(shop, startTime, endTime, begin);
            case 600 -> kwai.pullKwaiOrder(shop, startTime, endTime, begin);
            case 700 -> xhs.pullXhsOrder(shop, startTime, endTime, begin);
            case 800, 850 -> crossBorderPullService.pullOrders(shop, startTime, endTime, begin);
            default -> ResultVo.error("该平台(" + shop.getType() + ")订单拉取待实现");
        };
        if (result.getCode() == 0) mqConsumer.handleOrderMessage(shop.getName() + "：" + result.getMsg());
        return result;
    }

    @Override
    public ResultVo<String> pullOrderDetail(Long shopId, String orderId) {
        OShop shop = kit.getShop(shopId);
        if (shop == null) return ResultVo.error("店铺不存在");
        if (!StringUtils.hasText(orderId)) return ResultVo.error("缺少orderId");
        long begin = System.currentTimeMillis();
        return switch (shop.getType()) {
            case 300 -> pdd.pullPddOrderDetail(shop, orderId, begin);
            case 100 -> tao.pullTaoOrderDetail(shop, orderId, begin);
            case 200 -> jd.pullJdOrderDetail(shop, orderId, begin);
            case 400 -> dou.pullDouOrderDetail(shop, orderId, begin);
            case 500 -> wei.pullWeiOrderDetail(shop, orderId, begin);
            case 600 -> kwai.pullKwaiOrderDetail(shop, orderId, begin);
            case 700 -> xhs.pullXhsOrderDetail(shop, orderId, begin);
            case 800, 850 -> crossBorderPullService.pullOrderDetail(shop, orderId, begin);
            default -> ResultVo.error("该平台订单详情拉取待实现");
        };
    }

    @Override
    public ResultVo<String> pullRefund(Long shopId) {
        OShop shop = kit.getShop(shopId);
        if (shop == null) return ResultVo.error("店铺不存在");
        long begin = System.currentTimeMillis();
        ResultVo<String> result = switch (shop.getType()) {
            case 300 -> pdd.pullPddRefund(shop, begin);
            case 100 -> tao.pullTaoRefund(shop, begin);
            case 200 -> jd.pullJdRefund(shop, begin);
            case 400 -> dou.pullDouRefund(shop, begin);
            case 500 -> wei.pullWeiRefund(shop, begin);
            case 600 -> kwai.pullKwaiRefund(shop, begin);
            case 700 -> xhs.pullXhsRefund(shop, begin);
            case 800, 850 -> crossBorderPullService.pullRefunds(shop, begin);
            default -> ResultVo.error("该平台售后拉取待实现");
        };
        if (result.getCode() == 0) mqConsumer.handleRefundMessage(shop.getName() + "：" + result.getMsg());
        return result;
    }

    @Override
    public ResultVo<String> pullRefundDetail(Long shopId, String afterId) {
        OShop shop = kit.getShop(shopId);
        if (shop == null) return ResultVo.error("店铺不存在");
        if (!StringUtils.hasText(afterId)) return ResultVo.error("缺少afterId");
        long begin = System.currentTimeMillis();
        return switch (shop.getType()) {
            case 300 -> pdd.pullPddRefundDetail(shop, afterId, begin);
            case 100 -> tao.pullTaoRefundDetail(shop, afterId, begin);
            case 200 -> jd.pullJdRefundDetail(shop, afterId, begin);
            case 400 -> dou.pullDouRefundDetail(shop, afterId, begin);
            case 500 -> wei.pullWeiRefundDetail(shop, afterId, begin);
            case 600 -> kwai.pullKwaiRefundDetail(shop, afterId, begin);
            case 700 -> xhs.pullXhsRefundDetail(shop, afterId, begin);
            case 800, 850 -> crossBorderPullService.pullRefunds(shop, begin);
            default -> ResultVo.error("该平台售后详情拉取待实现");
        };
    }

    @Override
    public ResultVo<String> pullGoods(Long shopId, Integer pullType) {
        OShop shop = kit.getShop(shopId);
        if (shop == null) return ResultVo.error("店铺不存在");
        long begin = System.currentTimeMillis();
        return switch (shop.getType()) {
            case 300 -> pdd.pullPddGoods(shop, pullType == null ? 0 : pullType, begin);
            case 100 -> tao.pullTaoGoods(shop, begin);
            case 200 -> jd.pullJdGoods(shop, begin);
            case 400 -> dou.pullDouGoods(shop, begin);
            case 500 -> wei.pullWeiGoods(shop, begin);
            case 600 -> kwai.pullKwaiGoods(shop, begin);
            case 700 -> xhs.pullXhsGoods(shop, begin);
            case 800, 850 -> crossBorderPullService.pullGoods(shop, begin);
            default -> ResultVo.error("该平台商品拉取待实现");
        };
    }
}
