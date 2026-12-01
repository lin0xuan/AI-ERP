package com.aierp.erp.service;

import com.aierp.common.config.RedisCache;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.OShopPlatform;
import com.aierp.service.OShopPlatformService;
import com.aierp.service.OShopService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Shared shop lookup and session persistence for platform OAuth controllers.
 */
@Component
@RequiredArgsConstructor
public class PlatformOAuthSupport {
    private final OShopService shopService;
    private final OShopPlatformService platformService;
    private final RedisCache redisCache;

    public OShop shop(Long shopId) {
        return shopId == null ? null : shopService.selectShopById(shopId);
    }

    public OShopPlatform platformOf(OShop shop) {
        if (shop == null || shop.getType() == null) return null;
        return platformService.selectById(shop.getType());
    }

    public OShopPlatform platform(Integer type) {
        return type == null ? null : platformService.selectById(type);
    }

    public void saveSession(Long shopId, String token) {
        shopService.updateSessionKey(shopId, token);
    }

    /** 一次性 state，10 分钟内由回调换回店铺。不能把店铺 ID 直接当 state。 */
    public String issueState(long shopId) {
        String state = UUID.randomUUID().toString().replace("-", "");
        redisCache.setCacheObject(stateKey(state), shopId, 10, TimeUnit.MINUTES);
        return state;
    }

    public Long consumeState(String state) {
        if (state == null || !state.matches("[A-Za-z0-9]{32}")) {
            return null;
        }
        Object value = redisCache.getCacheObject(stateKey(state));
        redisCache.deleteObject(stateKey(state));
        if (value instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    private static String stateKey(String state) {
        return "oauth:state:" + state;
    }
}
