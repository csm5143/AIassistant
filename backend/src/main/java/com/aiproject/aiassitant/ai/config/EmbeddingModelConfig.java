package com.aiproject.aiassitant.ai.config;

import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.ai.entity.AiModelConfig;
import com.aiproject.aiassitant.module.ai.mapper.AiModelConfigMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.Objects;

/**
 * Embedding model — DB-driven.
 * Reads from ai_model_config table, selects the row where embedding_dimension > 0.
 */
@Configuration
public class EmbeddingModelConfig {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingModelConfig.class);
    private String fingerprint;
    private AiModelConfigMapper modelMapper;
    private String loadedKey;
    private EmbeddingModel loadedModel;
    public String fingerprint() { return fingerprint; }

    @Bean
    public EmbeddingModel embeddingModel(AiModelConfigMapper mapper) {
        modelMapper = mapper;
        var startupModel = selectedModel();
        if (startupModel != null) {
            fingerprint = modelFingerprint(startupModel);
            log.info("Embedding model from DB: {} (provider={}, dimension={})",
                    startupModel.getModelName(), startupModel.getProvider(), startupModel.getEmbeddingDimension());
        }
        return DeferredModel.create(EmbeddingModel.class, this::client);
    }

    private AiModelConfig selectedModel() {
        LambdaQueryWrapper<AiModelConfig> q = new LambdaQueryWrapper<>();
        q.eq(AiModelConfig::getEnabled, true)
         .eq(AiModelConfig::getType, "embedding")
         .orderByAsc(AiModelConfig::getSortOrder)
         .last("LIMIT 1");
        return modelMapper.selectOne(q);
    }

    private String modelFingerprint(AiModelConfig config) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(
                    (config.getId()+"|"+config.getBaseUrl()+"|"+config.getModelName()+"|"+config.getEmbeddingDimension()+"|source-v"
                            +com.aiproject.aiassitant.module.documentqa.service.DocumentUploadJobs.PARSER_VERSION+"-chunk-v1")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public String setupStatus() {
        var config = selectedModel();
        if (config == null) return "missing";
        try {
            if (resolveApiKey(config).isBlank()) return "missing";
        } catch (RuntimeException unavailable) {
            return "missing";
        }
        return Objects.equals(fingerprint, modelFingerprint(config)) ? "ready" : "restart";
    }

    public void requireConfigured() {
        if ("ready".equals(setupStatus())) return;
        throw new BizException(409, "请先在控制台的 API 配置中设置知识库检索，模型设置有变更时请先重启后端");
    }

    private synchronized EmbeddingModel client() {
        var config = selectedModel();
        if (config == null || !Objects.equals(fingerprint, modelFingerprint(config))) {
            throw new IllegalStateException("请配置知识库检索，并在嵌入模型设置变更后重启后端");
        }
        // The index and checkpoint identity remains fixed during a process. Rotating only the key is safe.
        String key = resolveApiKey(config);
        if (!Objects.equals(key, loadedKey)) {
            loadedModel = OpenAiEmbeddingModel.builder().baseUrl(config.getBaseUrl()).apiKey(key)
                    .modelName(config.getModelName()).maxRetries(0).timeout(java.time.Duration.ofSeconds(60)).build();
            loadedKey = key;
        }
        return loadedModel;
    }

    private String resolveApiKey(AiModelConfig config) {
        String val = config.getApiKeyAlias();
        if (val == null || val.isBlank()) {
            throw new RuntimeException("嵌入模型 '" + config.getName() + "' 未配置 API Key，请在后台模型配置中填写");
        }
        if (Boolean.TRUE.equals(config.getApiKeyEncrypted())) {
            return com.aiproject.aiassitant.module.admin.config.ConfigLoader.decrypt(val);
        }
        if (val.startsWith("sk-")) return val;
        String env = System.getenv(val);
        if (env != null) return env;
        throw new RuntimeException(
            "嵌入模型 '" + config.getName() + "' 的 API Key 引用了环境变量 '" + val + "'，但该变量未设置。请设置环境变量或在后台直接填入密钥（以 sk- 开头）");
    }
}
