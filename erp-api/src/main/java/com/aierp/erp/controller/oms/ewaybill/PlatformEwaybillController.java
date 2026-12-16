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
import com.aierp.model.vo.WaybillPrintVo;
import com.aierp.open.common.ApiResultVo;
import com.aierp.open.dou.DouOrderApiHelper;
import com.aierp.open.dou.DouWaybillApiHelper;
import com.aierp.open.dou.model.WaybillCode;
import com.aierp.open.dou.model.WaybillPrintData;
import com.aierp.open.dou.request.WaybillAddress;
import com.aierp.open.dou.request.WaybillAddressInfo;
import com.aierp.open.dou.request.WaybillApply;
import com.aierp.open.dou.request.WaybillApplyRequest;
import com.aierp.open.dou.request.WaybillCodeRequest;
import com.aierp.open.dou.request.WaybillContact;
import com.aierp.open.dou.request.WaybillOrderInfo;
import com.aierp.open.dou.request.WaybillOrderItem;
import com.aierp.security.common.BaseController;
import com.aierp.service.ShopWaybillAccountService;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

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
    private static final int MAX_PRINT_BATCH = 50;
    /** 取号中（并发占位状态，复用 waybill_status 字段） */
    private static final int WAYBILL_STATUS_LOCKED = 9;
    /** 取号锁超时时长（分钟），超过后视为异常残留，允许其他请求接管 */
    private static final int WAYBILL_LOCK_TIMEOUT_MINUTES = 5;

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
            LocalDateTime lockTime = LocalDateTime.now();
            // 唯一锁标识写入 update_by，释放/提交时校验锁归属，避免超时被接管后旧请求误改新锁
            String lockToken = "LOCK-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            // 原子占用“取号中”状态，防止并发请求同时通过校验后向平台重复取号；
            // 超过锁定时长的历史占用视为异常残留，允许接管。
            int claimed = orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                    .eq(OOrder::getId, order.getId())
                    .and(w -> w.isNull(OOrder::getWaybillCode).or().eq(OOrder::getWaybillCode, ""))
                    .and(w -> w.isNull(OOrder::getShipStatus).or().eq(OOrder::getShipStatus, 0))
                    .and(w -> w.isNull(OOrder::getWaybillStatus)
                            .or().eq(OOrder::getWaybillStatus, 0)
                            .or(x -> x.eq(OOrder::getWaybillStatus, WAYBILL_STATUS_LOCKED)
                                    .lt(OOrder::getUpdateTime, lockTime.minusMinutes(WAYBILL_LOCK_TIMEOUT_MINUTES))))
                    .set(OOrder::getWaybillStatus, WAYBILL_STATUS_LOCKED)
                    .set(OOrder::getUpdateTime, lockTime)
                    .set(OOrder::getUpdateBy, lockToken));
            if (claimed == 0) {
                errors.add("订单[" + order.getOrderNum() + "]正在取号或状态已变更，请刷新后重试");
                continue;
            }
            WaybillCodeRequest waybillRequest = buildWaybillCodeRequest(order, account, logisticsCode);
            ApiResultVo<WaybillCode> result;
            try {
                result = DouWaybillApiHelper.getWaybillCode(
                        api.getAppKey(), api.getAppSecret(), api.getAccessToken(), waybillRequest);
            } catch (Exception e) {
                releaseWaybillLock(order.getId(), lockToken);
                errors.add("订单[" + order.getOrderNum() + "]取号异常：" + firstText(e.getMessage(), "调用平台失败"));
                continue;
            }
            if (result == null || result.getCode() != 0 || CollectionUtils.isEmpty(result.getList())) {
                releaseWaybillLock(order.getId(), lockToken);
                errors.add("订单[" + order.getOrderNum() + "]取号失败："
                        + firstText(result == null ? null : result.getMsg(), "平台未返回面单信息"));
                continue;
            }
            WaybillCode waybill = result.getList().get(0);
            if (waybill == null || !StringUtils.hasText(waybill.getTrackNo())) {
                releaseWaybillLock(order.getId(), lockToken);
                errors.add("订单[" + order.getOrderNum() + "]取号失败：平台未返回运单号");
                continue;
            }
            String company = firstText(waybill.getCompany(), account.getRefLogisticsName(), account.getName());
            LocalDateTime now = LocalDateTime.now();
            int committed = orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                    .eq(OOrder::getId, order.getId())
                    .eq(OOrder::getWaybillStatus, WAYBILL_STATUS_LOCKED)
                    .eq(OOrder::getUpdateBy, lockToken)
                    .and(w -> w.isNull(OOrder::getWaybillCode).or().eq(OOrder::getWaybillCode, ""))
                    .set(OOrder::getWaybillCode, waybill.getTrackNo())
                    .set(OOrder::getWaybillCompany, company)
                    .set(OOrder::getWaybillStatus, 1)
                    .set(OOrder::getUpdateTime, now)
                    .set(OOrder::getUpdateBy, getUsername()));
            if (committed == 0) {
                // 锁定期间订单状态被其他流程改变或锁已被超时接管：回退本次平台单号，避免占用额度
                boolean rolledBack = compensateCancelPlatformWaybill(order, api, logisticsCode, waybill.getTrackNo());
                if (rolledBack) {
                    errors.add("订单[" + order.getOrderNum() + "]取号状态已变化，本次取号已回退");
                } else {
                    errors.add("订单[" + order.getOrderNum() + "]取号状态已变化，且平台单号[" + waybill.getTrackNo()
                            + "]回退失败，请到抖店后台手工取消");
                }
                continue;
            }
            saveWaybillRecord(order, waybill, account, logisticsCode, now);
            success++;
        }
        return buildBatchResult(success, errors, "取号成功");
    }

    /**
     * 获取电子面单打印数据（调用平台 logistics.waybillApply 拉取密文并落库）
     */
    @PostMapping("/get_print_data")
    public AjaxResult getPrintData(@PathVariable("platform") String platform,
                                   @RequestBody(required = false) EwaybillActionRequest request) {
        if (!isSupported(platform)) {
            return error(UNSUPPORTED_MSG);
        }
        List<String> ids = normalizeIds(request == null ? null : request.getIds());
        if (ids.isEmpty()) {
            return error("请选择需要打印的订单");
        }
        if (ids.size() > MAX_PRINT_BATCH) {
            return error("一次最多获取 " + MAX_PRINT_BATCH + " 单的打印数据，请分批打印");
        }

        List<String> errors = new ArrayList<>();
        List<PrintContext> contexts = new ArrayList<>();
        Map<Long, ResultVo<ShopApiParams>> apiCache = new HashMap<>();
        for (String orderId : ids) {
            OOrder order = orderMapper.selectById(orderId);
            if (order == null) {
                errors.add("订单[" + orderId + "]不存在");
                continue;
            }
            if (order.getShopType() == null || order.getShopType() != EnumShopType.DOU.getIndex()) {
                errors.add("订单[" + order.getOrderNum() + "]不是抖店订单");
                continue;
            }
            if (!StringUtils.hasText(order.getWaybillCode())) {
                errors.add("订单[" + order.getOrderNum() + "]尚未取号，请先取号");
                continue;
            }
            OOrderShipWaybill record = findWaybillRecord(order.getId());
            if (record == null || !StringUtils.hasText(record.getLogisticsCode())) {
                errors.add("订单[" + order.getOrderNum() + "]缺少面单记录，请重新取号");
                continue;
            }
            ShopWaybillAccount account = findWaybillAccount(order.getShopId(), record.getLogisticsCode());
            String templateUrl = account != null && StringUtils.hasText(account.getTemplateUrl())
                    ? account.getTemplateUrl() : record.getTemplateUrl();
            if (!StringUtils.hasText(templateUrl)) {
                errors.add("订单[" + order.getOrderNum() + "]未绑定打印模板，请先在电子面单账户中选择快递模板");
                continue;
            }
            ResultVo<ShopApiParams> apiResult = apiCache.computeIfAbsent(order.getShopId(), douApiCommon::checkBefore);
            if (apiResult.getCode() != 0 || apiResult.getData() == null) {
                errors.add("订单[" + order.getOrderNum() + "]" + firstText(apiResult.getMsg(), "店铺授权信息无效"));
                continue;
            }
            contexts.add(new PrintContext(order, record, templateUrl, apiResult.getData()));
        }
        if (!errors.isEmpty()) {
            return error(String.join("；", errors));
        }

        Map<Long, List<PrintContext>> shopGroups = contexts.stream()
                .collect(Collectors.groupingBy(c -> c.order.getShopId(), LinkedHashMap::new, Collectors.toList()));
        List<WaybillPrintVo> resultList = new ArrayList<>();
        for (List<PrintContext> group : shopGroups.values()) {
            ShopApiParams api = group.get(0).api;
            WaybillApplyRequest applyRequest = new WaybillApplyRequest();
            List<WaybillApply> applies = new ArrayList<>();
            for (PrintContext context : group) {
                WaybillApply apply = new WaybillApply();
                apply.setLogistics_code(context.record.getLogisticsCode());
                apply.setTrack_no(context.order.getWaybillCode());
                applies.add(apply);
            }
            applyRequest.setWaybill_applies(applies);
            ApiResultVo<WaybillPrintData> printResult = DouWaybillApiHelper.pullWaybillPrintData(
                    api.getAppKey(), api.getAppSecret(), api.getAccessToken(), applyRequest);
            if (printResult.getCode() != 0 || CollectionUtils.isEmpty(printResult.getList())) {
                String message = firstText(printResult.getMsg(), "平台未返回打印数据");
                for (PrintContext context : group) {
                    errors.add("订单[" + context.order.getOrderNum() + "]获取打印数据失败：" + message);
                }
                continue;
            }
            Map<String, WaybillPrintData> printDataMap = printResult.getList().stream()
                    .filter(item -> item != null && StringUtils.hasText(item.getTrackNo()))
                    .collect(Collectors.toMap(WaybillPrintData::getTrackNo, Function.identity(), (a, b) -> a));
            String params = DouWaybillApiHelper.buildPrintParams(api.getAppKey(), api.getAppSecret(), api.getAccessToken());
            for (PrintContext context : group) {
                WaybillPrintData printData = printDataMap.get(context.order.getWaybillCode());
                if (printData == null && printResult.getList().size() == 1 && group.size() == 1) {
                    printData = printResult.getList().get(0);
                }
                if (printData == null || !StringUtils.hasText(printData.getPrintData()) || !StringUtils.hasText(printData.getSign())) {
                    errors.add("订单[" + context.order.getOrderNum() + "]获取打印数据失败：平台未返回完整打印密文");
                    continue;
                }
                LocalDateTime now = LocalDateTime.now();
                if (!StringUtils.hasText(context.record.getGoodsDetail())) {
                    context.record.setGoodsDetail(buildGoodsDetail(context.order.getId()));
                }
                context.record.setPrintData(printData.getPrintData());
                context.record.setSign(printData.getSign());
                context.record.setParams(params);
                context.record.setTemplateUrl(context.templateUrl);
                context.record.setUpdateTime(now);
                context.record.setUpdateBy(getUsername());
                shipWaybillMapper.updateById(context.record);

                WaybillPrintVo vo = new WaybillPrintVo();
                vo.setOrderId(context.order.getId());
                vo.setOrderNum(context.order.getOrderNum());
                vo.setWaybillCode(context.order.getWaybillCode());
                vo.setLogisticsCode(context.record.getLogisticsCode());
                vo.setPrintData(printData.getPrintData());
                vo.setSign(printData.getSign());
                vo.setParams(params);
                vo.setTemplateUrl(context.templateUrl);
                vo.setGoodsDetail(context.record.getGoodsDetail());
                vo.setStatus(context.record.getStatus());
                resultList.add(vo);
            }
        }
        if (!errors.isEmpty()) {
            return error(String.join("；", errors));
        }
        Map<String, WaybillPrintVo> resultMap = resultList.stream()
                .collect(Collectors.toMap(WaybillPrintVo::getOrderId, Function.identity(), (a, b) -> a));
        List<WaybillPrintVo> ordered = ids.stream().map(resultMap::get).filter(Objects::nonNull).collect(Collectors.toList());
        return AjaxResult.success(ordered);
    }

    /**
     * 打印组件回调：标记电子面单已打印
     */
    @PostMapping("/push_print_success")
    public AjaxResult pushPrintSuccess(@PathVariable("platform") String platform,
                                       @RequestBody(required = false) EwaybillActionRequest request) {
        if (!isSupported(platform)) {
            return error(UNSUPPORTED_MSG);
        }
        List<String> ids = normalizeIds(request == null ? null : request.getIds());
        if (ids.isEmpty()) {
            return error("请选择已打印的订单");
        }
        if (ids.size() > MAX_PRINT_BATCH) {
            return error("一次最多回写 " + MAX_PRINT_BATCH + " 单的打印状态，请分批操作");
        }
        List<String> errors = new ArrayList<>();
        int success = 0;
        for (String orderId : ids) {
            OOrder order = orderMapper.selectById(orderId);
            if (order == null) {
                errors.add("订单[" + orderId + "]不存在");
                continue;
            }
            if (order.getShopType() == null || order.getShopType() != EnumShopType.DOU.getIndex()) {
                errors.add("订单[" + order.getOrderNum() + "]不是抖店订单");
                continue;
            }
            OOrderShipWaybill record = findWaybillRecord(order.getId());
            if (record == null) {
                errors.add("订单[" + order.getOrderNum() + "]缺少面单记录，请重新取号");
                continue;
            }
            if (!StringUtils.hasText(record.getPrintData())) {
                errors.add("订单[" + order.getOrderNum() + "]尚未获取打印数据，无法标记打印成功");
                continue;
            }
            LocalDateTime now = LocalDateTime.now();
            if (record.getStatus() == null || record.getStatus() == 1) {
                record.setStatus(2);
            }
            record.setUpdateTime(now);
            record.setUpdateBy(getUsername());
            shipWaybillMapper.updateById(record);

            // 已发货、手动发货状态不回退；未发货订单由已取号更新为已打印
            if (order.getShipStatus() == null || order.getShipStatus() != 2) {
                Integer status = order.getWaybillStatus();
                if (status == null || status == 0 || status == 1 || status == 2) {
                    orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                            .eq(OOrder::getId, order.getId())
                            .set(OOrder::getWaybillStatus, 2)
                            .set(OOrder::getUpdateTime, now)
                            .set(OOrder::getUpdateBy, getUsername()));
                }
            }
            success++;
        }
        return buildBatchResult(success, errors, "打印状态已更新");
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
     * 回收电子面单号：先调用抖店平台取消接口，平台取消成功后再清理本地数据；
     * 平台取消失败时保留本地状态，避免 ERP 与平台状态不一致（仅未发货订单可回收）。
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
        if (order.getShopType() == null || order.getShopType() != EnumShopType.DOU.getIndex()) {
            return error("订单[" + order.getOrderNum() + "]不是抖店订单");
        }
        if (order.getShipStatus() != null && order.getShipStatus() != 0) {
            return error("订单已发货，不能回收单号");
        }
        if (!StringUtils.hasText(order.getWaybillCode())) {
            return error("订单尚未取号");
        }
        OOrderShipWaybill waybill = findWaybillRecord(order.getId());
        if (waybill == null || !StringUtils.hasText(waybill.getLogisticsCode())) {
            return error("缺少面单物流公司编码，无法向平台发起回收，请刷新后重试");
        }
        ResultVo<ShopApiParams> apiResult = douApiCommon.checkBefore(order.getShopId());
        if (apiResult.getCode() != 0 || apiResult.getData() == null) {
            return error(firstText(apiResult.getMsg(), "店铺授权信息无效"));
        }
        ShopApiParams api = apiResult.getData();
        ApiResultVo<String> cancelResult;
        try {
            cancelResult = DouWaybillApiHelper.cancelWaybillCode(api.getAppKey(), api.getAppSecret(),
                    api.getAccessToken(), waybill.getLogisticsCode(), order.getWaybillCode());
        } catch (Exception e) {
            log.warn("订单[{}]电子面单回收调用平台异常，保留本地状态", order.getOrderNum(), e);
            return error("平台回收失败：" + firstText(e.getMessage(), "调用平台异常"));
        }
        if (cancelResult == null || cancelResult.getCode() != 0) {
            String message = cancelResult == null ? "平台未返回结果" : firstText(cancelResult.getMsg(), "平台取消失败");
            log.warn("订单[{}]电子面单回收失败，保留本地状态：{}", order.getOrderNum(), message);
            return error("平台回收失败：" + message);
        }
        // 平台取消成功（含幂等成功）后再清理本地，清理时校验单号未被并发改写
        int cleared = orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                .eq(OOrder::getId, order.getId())
                .eq(OOrder::getWaybillCode, order.getWaybillCode())
                .set(OOrder::getWaybillCode, null)
                .set(OOrder::getWaybillCompany, null)
                .set(OOrder::getWaybillStatus, 0)
                .set(OOrder::getUpdateTime, LocalDateTime.now())
                .set(OOrder::getUpdateBy, getUsername()));
        if (cleared == 0) {
            return error("订单单号已发生变化，请刷新后重试");
        }
        shipWaybillMapper.delete(new LambdaQueryWrapper<OOrderShipWaybill>()
                .eq(OOrderShipWaybill::getOrderId, order.getId())
                .eq(OOrderShipWaybill::getWaybillCode, order.getWaybillCode()));
        return success("单号已回收");
    }

    /**
     * 取号失败时释放“取号中”占位：必须同时校验锁标识，避免误释放已被超时接管的锁
     */
    private void releaseWaybillLock(String orderId, String lockToken) {
        try {
            orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                    .eq(OOrder::getId, orderId)
                    .eq(OOrder::getWaybillStatus, WAYBILL_STATUS_LOCKED)
                    .eq(OOrder::getUpdateBy, lockToken)
                    .and(w -> w.isNull(OOrder::getWaybillCode).or().eq(OOrder::getWaybillCode, ""))
                    .set(OOrder::getWaybillStatus, 0)
                    .set(OOrder::getUpdateBy, getUsername())
                    .set(OOrder::getUpdateTime, LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("释放订单[{}]取号锁失败，等待超时自动接管：{}", orderId, e.getMessage());
        }
    }

    /**
     * 取号结果无法落库（状态被并发改变或锁已被接管）时，尽力回退平台单号
     *
     * @return true 表示平台确认回退成功（含已取消的幂等成功），false 表示回退失败需人工处理
     */
    private boolean compensateCancelPlatformWaybill(OOrder order, ShopApiParams api, String logisticsCode, String trackNo) {
        try {
            ApiResultVo<String> cancel = DouWaybillApiHelper.cancelWaybillCode(api.getAppKey(), api.getAppSecret(),
                    api.getAccessToken(), logisticsCode, trackNo);
            if (cancel != null && cancel.getCode() == 0) {
                return true;
            }
            log.warn("订单[{}]取号状态已变化，平台单号[{}]回退失败：{}", order.getOrderNum(), trackNo,
                    cancel == null ? "无返回" : cancel.getMsg());
        } catch (Exception e) {
            log.warn("订单[{}]取号状态已变化，平台单号[{}]回退异常：{}", order.getOrderNum(), trackNo, e.getMessage());
        }
        return false;
    }

    private void saveWaybillRecord(OOrder order, WaybillCode waybill, ShopWaybillAccount account, String logisticsCode, LocalDateTime now) {
        OOrderShipWaybill existing = findWaybillRecord(order.getId());
        String templateUrl = account == null ? null : account.getTemplateUrl();
        String goodsDetail = buildGoodsDetail(order.getId());
        if (existing == null) {
            OOrderShipWaybill record = new OOrderShipWaybill();
            record.setOrderId(order.getId());
            record.setShipOrderId(0L);
            record.setShopId(order.getShopId());
            record.setShopType(order.getShopType());
            record.setMerchantId(order.getMerchantId());
            record.setWaybillCode(waybill.getTrackNo());
            record.setLogisticsCode(logisticsCode);
            record.setWaybillOrderId(firstText(waybill.getPackId(), waybill.getOrderId(), order.getOrderNum()));
            record.setTemplateUrl(templateUrl);
            record.setGoodsDetail(goodsDetail);
            record.setStatus(1);
            record.setCreateTime(now);
            record.setCreateBy(getUsername());
            shipWaybillMapper.insert(record);
        } else {
            existing.setShipOrderId(existing.getShipOrderId() == null ? 0L : existing.getShipOrderId());
            existing.setShopId(order.getShopId());
            existing.setShopType(order.getShopType());
            existing.setMerchantId(order.getMerchantId());
            existing.setWaybillCode(waybill.getTrackNo());
            existing.setLogisticsCode(logisticsCode);
            existing.setWaybillOrderId(firstText(waybill.getPackId(), waybill.getOrderId(), order.getOrderNum()));
            // 重新取号后旧的打印密文失效，需要重新获取
            existing.setPrintData(null);
            existing.setSign(null);
            existing.setParams(null);
            existing.setTemplateUrl(templateUrl);
            existing.setGoodsDetail(goodsDetail);
            existing.setStatus(1);
            existing.setUpdateTime(now);
            existing.setUpdateBy(getUsername());
            shipWaybillMapper.updateById(existing);
        }
    }

    private String buildGoodsDetail(String orderId) {
        List<OOrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                .eq(OOrderItem::getOrderId, orderId));
        List<Map<String, Object>> details = new ArrayList<>();
        for (OOrderItem item : items) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("name", item.getGoodsTitle());
            detail.put("spec", item.getGoodsSpec());
            detail.put("quantity", item.getQuantity() == null || item.getQuantity() < 1 ? 1 : item.getQuantity());
            if (StringUtils.hasText(item.getSkuNum())) {
                detail.put("skuCode", item.getSkuNum());
            }
            if (StringUtils.hasText(item.getBarcode())) {
                detail.put("barcode", item.getBarcode());
            }
            details.add(detail);
        }
        return JSON.toJSONString(details);
    }

    private List<String> normalizeIds(List<String> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return new ArrayList<>();
        }
        return ids.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .collect(Collectors.toList());
    }

    /**
     * 打印数据获取上下文
     */
    private static class PrintContext {
        private final OOrder order;
        private final OOrderShipWaybill record;
        private final String templateUrl;
        private final ShopApiParams api;

        private PrintContext(OOrder order, OOrderShipWaybill record, String templateUrl, ShopApiParams api) {
            this.order = order;
            this.record = record;
            this.templateUrl = templateUrl;
            this.api = api;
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