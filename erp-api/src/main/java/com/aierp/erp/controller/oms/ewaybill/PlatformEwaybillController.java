package com.aierp.erp.controller.oms.ewaybill;

import com.aierp.common.AjaxResult;
import com.aierp.common.ResultVo;
import com.aierp.common.api.ShopApiParams;
import com.aierp.enums.EnumShopType;
import com.aierp.enums.EnumShipType;
import com.aierp.erp.controller.oms.dou.DouApiCommon;
import com.aierp.mapper.OOrderItemMapper;
import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.OOrderShipWaybillMapper;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OOrderItem;
import com.aierp.model.entity.OOrderShipWaybill;
import com.aierp.model.entity.ShopWaybillAccount;
import com.aierp.model.request.EwaybillActionRequest;
import com.aierp.open.common.ApiResultVo;
import com.aierp.open.dou.DouOrderApiHelper;
import com.aierp.open.dou.DouWaybillApiHelper;
import com.aierp.open.dou.model.WaybillCode;
import com.aierp.open.dou.request.WaybillAddress;
import com.aierp.open.dou.request.WaybillAddressInfo;
import com.aierp.open.dou.request.WaybillCodeRequest;
import com.aierp.open.dou.request.WaybillContact;
import com.aierp.open.dou.request.WaybillOrderInfo;
import com.aierp.open.dou.request.WaybillOrderItem;
import com.aierp.security.common.BaseController;
import com.aierp.service.ShopWaybillAccountService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 平台电子面单 Controller（统一入口：/api/oms-api/{platform}/ewaybill/*）
 * 目前仅接入抖店（platform = dou），其它平台返回明确的未接入提示，可使用手工发货兜底。
 */
@Slf4j
@AllArgsConstructor
@RestController
@RequestMapping("/api/oms-api/{platform}/ewaybill")
public class PlatformEwaybillController extends BaseController {

    private static final String SUPPORTED_PLATFORM = "dou";
    private static final String UNSUPPORTED_MSG = "当前平台暂未接入电子面单，目前仅支持抖店（dou），其它平台请使用手工发货";

    private final OOrderMapper orderMapper;
    private final OOrderItemMapper orderItemMapper;
    private final OOrderShipWaybillMapper shipWaybillMapper;
    private final ShopWaybillAccountService shopWaybillAccountService;
    private final DouApiCommon douApiCommon;

    /**
     * 电子面单取号
     */
    @PostMapping("/get_waybill_code")
    public AjaxResult getWaybillCode(@PathVariable("platform") String platform,
                                     @RequestBody(required = false) EwaybillActionRequest request) {
        if (!isSupported(platform)) {
            return error(UNSUPPORTED_MSG);
        }
        if (request == null || CollectionUtils.isEmpty(request.getIds())) {
            return error("请选择需要取号的订单");
        }
        if (request.getAccountId() == null) {
            return error("请选择电子面单账户");
        }
        ShopWaybillAccount account = shopWaybillAccountService.getById(request.getAccountId());
        if (account == null) {
            return error("电子面单账户不存在");
        }
        String logisticsCode = firstText(account.getRefLogisticsCode(), account.getCode());
        if (!StringUtils.hasText(logisticsCode)) {
            return error("电子面单账户缺少物流公司编码，请先完善账户信息");
        }
        if (!StringUtils.hasText(account.getDeliverName()) || !StringUtils.hasText(firstText(account.getDeliverMobile(), account.getDeliverPhone()))) {
            return error("电子面单账户缺少发件人姓名或电话，请先完善账户信息");
        }

        List<String> errors = new ArrayList<>();
        int success = 0;
        for (String orderId : request.getIds()) {
            OOrder order = orderMapper.selectById(orderId);
            if (order == null) {
                errors.add("订单[" + orderId + "]不存在");
                continue;
            }
            if (order.getShopType() == null || order.getShopType() != EnumShopType.DOU.getIndex()) {
                errors.add("订单[" + order.getOrderNum() + "]不是抖店订单");
                continue;
            }
            if (order.getShipStatus() != null && order.getShipStatus() != 0) {
                errors.add("订单[" + order.getOrderNum() + "]已发货，不能取号");
                continue;
            }
            if (StringUtils.hasText(order.getWaybillCode())) {
                errors.add("订单[" + order.getOrderNum() + "]已取号");
                continue;
            }
            if (account.getShopId() != null && account.getShopId() > 0 && !account.getShopId().equals(order.getShopId())) {
                errors.add("订单[" + order.getOrderNum() + "]与电子面单账户不属于同一店铺");
                continue;
            }
            ResultVo<ShopApiParams> apiResult = douApiCommon.checkBefore(order.getShopId());
            if (apiResult.getCode() != 0 || apiResult.getData() == null) {
                errors.add("订单[" + order.getOrderNum() + "]" + firstText(apiResult.getMsg(), "店铺授权信息无效"));
                continue;
            }
            ShopApiParams api = apiResult.getData();
            WaybillCodeRequest waybillRequest = buildWaybillCodeRequest(order, account, logisticsCode);
            ApiResultVo<WaybillCode> result = DouWaybillApiHelper.getWaybillCode(
                    api.getAppKey(), api.getAppSecret(), api.getAccessToken(), waybillRequest);
            if (result.getCode() != 0 || CollectionUtils.isEmpty(result.getList())) {
                errors.add("订单[" + order.getOrderNum() + "]取号失败：" + firstText(result.getMsg(), "平台未返回面单信息"));
                continue;
            }
            WaybillCode waybill = result.getList().get(0);
            if (!StringUtils.hasText(waybill.getTrackNo())) {
                errors.add("订单[" + order.getOrderNum() + "]取号失败：平台未返回运单号");
                continue;
            }
            String company = firstText(waybill.getCompany(), account.getRefLogisticsName(), account.getName());
            LocalDateTime now = LocalDateTime.now();
            orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                    .eq(OOrder::getId, order.getId())
                    .set(OOrder::getWaybillCode, waybill.getTrackNo())
                    .set(OOrder::getWaybillCompany, company)
                    .set(OOrder::getWaybillStatus, 1)
                    .set(OOrder::getUpdateTime, now)
                    .set(OOrder::getUpdateBy, getUsername()));
            saveWaybillRecord(order, waybill, logisticsCode, now);
            success++;
        }
        return buildBatchResult(success, errors, "取号成功");
    }

    /**
     * 电子面单发货（回传平台物流单号）
     */
    @PostMapping("/push_ship_send")
    public AjaxResult pushShipSend(@PathVariable("platform") String platform,
                                   @RequestBody(required = false) EwaybillActionRequest request) {
        if (!isSupported(platform)) {
            return error(UNSUPPORTED_MSG);
        }
        if (request == null || CollectionUtils.isEmpty(request.getIds())) {
            return error("请选择需要发货的订单");
        }
        List<String> errors = new ArrayList<>();
        int success = 0;
        for (String orderId : request.getIds()) {
            OOrder order = orderMapper.selectById(orderId);
            if (order == null) {
                errors.add("订单[" + orderId + "]不存在");
                continue;
            }
            if (order.getShopType() == null || order.getShopType() != EnumShopType.DOU.getIndex()) {
                errors.add("订单[" + order.getOrderNum() + "]不是抖店订单");
                continue;
            }
            if (order.getShipStatus() != null && order.getShipStatus() == 2) {
                errors.add("订单[" + order.getOrderNum() + "]已发货");
                continue;
            }
            if (!StringUtils.hasText(order.getWaybillCode())) {
                errors.add("订单[" + order.getOrderNum() + "]尚未取号，请先取号");
                continue;
            }
            OOrderShipWaybill waybill = findWaybillRecord(order.getId());
            String logisticsCode = waybill == null ? null : waybill.getLogisticsCode();
            if (!StringUtils.hasText(logisticsCode)) {
                errors.add("订单[" + order.getOrderNum() + "]缺少面单物流公司编码，请重新取号");
                continue;
            }
            ResultVo<ShopApiParams> apiResult = douApiCommon.checkBefore(order.getShopId());
            if (apiResult.getCode() != 0 || apiResult.getData() == null) {
                errors.add("订单[" + order.getOrderNum() + "]" + firstText(apiResult.getMsg(), "店铺授权信息无效"));
                continue;
            }
            ShopApiParams api = apiResult.getData();
            ShopWaybillAccount account = findWaybillAccount(order.getShopId(), logisticsCode);
            Long logisticsId = account == null || account.getRefLogisticsId() == null
                    ? null : account.getRefLogisticsId().longValue();
            String company = firstText(order.getWaybillCompany(),
                    account == null ? null : account.getRefLogisticsName(),
                    account == null ? null : account.getName());
            ApiResultVo<String> result = DouOrderApiHelper.orderLogisticsAdd(api.getAppKey(), api.getAppSecret(),
                    api.getAccessToken(), order.getOrderNum(), logisticsId, order.getWaybillCode(), company);
            if (result.getCode() != 0) {
                errors.add("订单[" + order.getOrderNum() + "]发货失败：" + firstText(result.getMsg(), "平台返回失败"));
                continue;
            }
            LocalDateTime now = LocalDateTime.now();
            orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                    .eq(OOrder::getId, order.getId())
                    .set(OOrder::getShipStatus, 2)
                    .set(OOrder::getOrderStatus, 2)
                    .set(OOrder::getDistStatus, 2)
                    .set(OOrder::getWaybillStatus, 3)
                    .set(OOrder::getUpdateTime, now)
                    .set(OOrder::getUpdateBy, getUsername()));
            orderItemMapper.update(null, new LambdaUpdateWrapper<OOrderItem>()
                    .eq(OOrderItem::getOrderId, order.getId())
                    .set(OOrderItem::getShipStatus, 2)
                    .set(OOrderItem::getShipType, EnumShipType.LOCAL.getIndex())
                    .set(OOrderItem::getWaybillCode, order.getWaybillCode())
                    .set(OOrderItem::getWaybillCompany, company)
                    .set(OOrderItem::getUpdateTime, now)
                    .set(OOrderItem::getUpdateBy, getUsername()));
            if (waybill != null) {
                waybill.setStatus(3);
                waybill.setUpdateTime(now);
                waybill.setUpdateBy(getUsername());
                shipWaybillMapper.updateById(waybill);
            }
            success++;
        }
        return buildBatchResult(success, errors, "发货成功");
    }

    /**
     * 回收电子面单号（仅未发货订单可回收）
     */
    @PostMapping("/cancel_waybill_code")
    public AjaxResult cancelWaybillCode(@PathVariable("platform") String platform,
                                        @RequestBody(required = false) EwaybillActionRequest request) {
        if (!isSupported(platform)) {
            return error(UNSUPPORTED_MSG);
        }
        String orderId = request == null ? null : request.getId();
        if (!StringUtils.hasText(orderId)) {
            return error("缺少订单ID");
        }
        OOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            return error("订单不存在");
        }
        if (order.getShipStatus() != null && order.getShipStatus() != 0) {
            return error("订单已发货，不能回收单号");
        }
        if (!StringUtils.hasText(order.getWaybillCode())) {
            return error("订单尚未取号");
        }
        orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                .eq(OOrder::getId, order.getId())
                .set(OOrder::getWaybillCode, null)
                .set(OOrder::getWaybillCompany, null)
                .set(OOrder::getWaybillStatus, 0)
                .set(OOrder::getUpdateTime, LocalDateTime.now())
                .set(OOrder::getUpdateBy, getUsername()));
        shipWaybillMapper.delete(new LambdaQueryWrapper<OOrderShipWaybill>()
                .eq(OOrderShipWaybill::getOrderId, order.getId()));
        return success("单号已回收");
    }

    private void saveWaybillRecord(OOrder order, WaybillCode waybill, String logisticsCode, LocalDateTime now) {
        OOrderShipWaybill existing = findWaybillRecord(order.getId());
        if (existing == null) {
            OOrderShipWaybill record = new OOrderShipWaybill();
            record.setOrderId(order.getId());
            record.setShopId(order.getShopId());
            record.setShopType(order.getShopType());
            record.setMerchantId(order.getMerchantId());
            record.setWaybillCode(waybill.getTrackNo());
            record.setLogisticsCode(logisticsCode);
            record.setWaybillOrderId(firstText(waybill.getPackId(), waybill.getOrderId(), order.getOrderNum()));
            record.setStatus(1);
            record.setCreateTime(now);
            record.setCreateBy(getUsername());
            shipWaybillMapper.insert(record);
        } else {
            existing.setWaybillCode(waybill.getTrackNo());
            existing.setLogisticsCode(logisticsCode);
            existing.setWaybillOrderId(firstText(waybill.getPackId(), waybill.getOrderId(), order.getOrderNum()));
            existing.setStatus(1);
            existing.setUpdateTime(now);
            existing.setUpdateBy(getUsername());
            shipWaybillMapper.updateById(existing);
        }
    }

    private OOrderShipWaybill findWaybillRecord(String orderId) {
        List<OOrderShipWaybill> list = shipWaybillMapper.selectList(new LambdaQueryWrapper<OOrderShipWaybill>()
                .eq(OOrderShipWaybill::getOrderId, orderId)
                .orderByDesc(OOrderShipWaybill::getId)
                .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    private ShopWaybillAccount findWaybillAccount(Long shopId, String logisticsCode) {
        List<ShopWaybillAccount> list = shopWaybillAccountService.list(new LambdaQueryWrapper<ShopWaybillAccount>()
                .eq(shopId != null, ShopWaybillAccount::getShopId, shopId)
                .and(w -> w.eq(ShopWaybillAccount::getRefLogisticsCode, logisticsCode)
                        .or().eq(ShopWaybillAccount::getCode, logisticsCode))
                .orderByDesc(ShopWaybillAccount::getId)
                .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    private WaybillCodeRequest buildWaybillCodeRequest(OOrder order, ShopWaybillAccount account, String logisticsCode) {
        WaybillCodeRequest request = new WaybillCodeRequest();
        request.setLogistics_code(logisticsCode);
        request.setOrder_channel("1");
        request.setSender_info(buildSenderInfo(account));

        WaybillOrderInfo orderInfo = new WaybillOrderInfo();
        orderInfo.setOrder_id(order.getOrderNum());
        orderInfo.setReceiver_info(buildReceiverInfo(order));
        List<OOrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                .eq(OOrderItem::getOrderId, order.getId()));
        List<WaybillOrderItem> waybillItems = new ArrayList<>();
        for (OOrderItem item : items) {
            WaybillOrderItem waybillItem = new WaybillOrderItem();
            waybillItem.setItem_name(item.getGoodsTitle());
            waybillItem.setItem_specs(item.getGoodsSpec());
            waybillItem.setItem_count(item.getQuantity() == null || item.getQuantity() < 1 ? 1 : item.getQuantity());
            waybillItems.add(waybillItem);
        }
        orderInfo.setItems(waybillItems);
        request.setOrder_infos(List.of(orderInfo));
        return request;
    }

    private WaybillAddressInfo buildSenderInfo(ShopWaybillAccount account) {
        WaybillContact contact = new WaybillContact();
        contact.setName(account.getDeliverName());
        contact.setMobile(firstText(account.getDeliverMobile(), account.getDeliverPhone()));
        contact.setPhone(firstText(account.getDeliverPhone(), account.getDeliverMobile()));

        WaybillAddress address = new WaybillAddress();
        address.setProvince_name(firstText(account.getProvinceName(), account.getProvince()));
        address.setCity_name(firstText(account.getCityName(), account.getCity()));
        address.setDistrict_name(firstText(account.getCountrysideName(), account.getDistrict()));
        address.setDetail_address(firstText(account.getDetail(), account.getAddressAddress()));
        if (account.getProvinceId() != null) {
            address.setProvince_code(String.valueOf(account.getProvinceId()));
        }
        if (account.getCityId() != null) {
            address.setCity_code(String.valueOf(account.getCityId()));
        }
        if (account.getCountrysideId() != null) {
            address.setDistrict_code(String.valueOf(account.getCountrysideId()));
        }

        WaybillAddressInfo info = new WaybillAddressInfo();
        info.setContact(contact);
        info.setAddress(address);
        return info;
    }

    private WaybillAddressInfo buildReceiverInfo(OOrder order) {
        WaybillContact contact = new WaybillContact();
        contact.setName(order.getReceiverName());
        contact.setMobile(order.getReceiverMobile());

        WaybillAddress address = new WaybillAddress();
        address.setProvince_name(order.getProvince());
        address.setCity_name(order.getCity());
        address.setDistrict_name(order.getTown());
        address.setDetail_address(order.getAddress());

        WaybillAddressInfo info = new WaybillAddressInfo();
        info.setContact(contact);
        info.setAddress(address);
        return info;
    }

    private AjaxResult buildBatchResult(int success, List<String> errors, String successMsg) {
        if (errors.isEmpty()) {
            return success(successMsg);
        }
        String message = (success > 0 ? "成功 " + success + " 单；" : "") + String.join("；", errors);
        return error(message);
    }

    private boolean isSupported(String platform) {
        return SUPPORTED_PLATFORM.equalsIgnoreCase(platform);
    }

    private String firstText(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }
}