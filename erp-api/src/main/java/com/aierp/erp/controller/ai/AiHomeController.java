package com.aierp.erp.controller.ai;


import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;
import com.aierp.security.annotation.AuthenticatedOnly;

@Slf4j
@AllArgsConstructor
@RestController
public class AiHomeController {

    @AuthenticatedOnly(reason = "AI 首页工作台聚合入口，登录后可访问，仅返回当前用户视角的摘要数据")
    @GetMapping(value = "/api/ai-agent/")
    public String home(){
        return "hello ai!";
    }

}
