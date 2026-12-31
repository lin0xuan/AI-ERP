package com.aierp.erp.controller.erp;


import lombok.AllArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import com.aierp.security.annotation.AuthenticatedOnly;

@RestController
public class HomeController {

    @Autowired
    private RedisTemplate<String,String> redisTemplate;

    @AuthenticatedOnly(reason = "仅返回静态 API 服务提示字符串，登录用户可访问，无需向匿名请求开放根路径")
    @GetMapping("/")
    public String home(){
        return "{'code':0,'msg':'erp-api请通过api访问'}";
    }
}