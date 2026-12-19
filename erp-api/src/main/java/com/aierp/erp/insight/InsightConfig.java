package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterService;
import com.aierp.erp.serviceImpl.ai.AiOrchestrationService;
import com.aierp.model.entity.AiConfig;
import com.aierp.model.entity.SysConfig;
import com.aierp.service.SysConfigService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Configuration
public class InsightConfig {

    @Bean
    public Clock insightClock() {
        return Clock.system(DataCenterService.ZONE);
    }

    @Bean
    public InsightSettings insightSettings(ObjectProvider<SysConfigService> provider) {
        SysConfigService service = provider.getIfAvailable();
        return new InsightSettings(key -> {
            if (service == null) return null;
            SysConfig row = service.getOne(new LambdaQueryWrapper<SysConfig>().eq(SysConfig::getConfigKey, key), false);
            return row == null ? null : row.getConfigValue();
        });
    }

    @Bean
    public NarrativeGenerator narrativeGenerator(AiOrchestrationService orchestrationService) {
        return (systemPrompt, userPrompt, timeout) -> {
            AiConfig config = orchestrationService.getDefaultConfig();
            if (config == null || config.getApiKey() == null || config.getApiKey().isBlank()) {
                throw new IllegalStateException("未配置默认AI模型");
            }
            ChatClient client = orchestrationService.buildChatClient(config);
            CompletableFuture<String> future = CompletableFuture.supplyAsync(
                    () -> client.prompt().system(systemPrompt).user(userPrompt).call().content());
            try {
                String text = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                return new NarrativeGenerator.Generated(text, config.getModelName());
            } catch (TimeoutException ex) {
                future.cancel(true);
                throw ex;
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof Exception exception) throw exception;
                throw new IllegalStateException(cause == null ? "AI调用失败" : cause.getClass().getSimpleName());
            }
        };
    }
}