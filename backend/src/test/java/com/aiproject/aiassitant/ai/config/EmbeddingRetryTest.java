package com.aiproject.aiassitant.ai.config;
import com.aiproject.aiassitant.module.ai.entity.AiModelConfig;
import com.aiproject.aiassitant.module.ai.mapper.AiModelConfigMapper;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class EmbeddingRetryTest {
    @Test void aFailedEmbeddingIsAttemptedExactlyOnceAndPropagates()throws Exception{
        var requests=new AtomicInteger();var server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/embeddings",ex->{requests.incrementAndGet();byte[] b="{\"error\":{\"message\":\"synthetic unavailable\"}}".getBytes();ex.sendResponseHeaders(502,b.length);ex.getResponseBody().write(b);ex.close();});server.start();
        try{
            var mapper=mock(AiModelConfigMapper.class);var config=new AiModelConfig();config.setId("fixture");config.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/v1");config.setModelName("fixture");config.setApiKeyEncrypted(false);
            when(mapper.selectOne(any())).thenReturn(config);
            var setup = new EmbeddingModelConfig();
            var model = setup.embeddingModel(mapper);
            assertEquals("missing", setup.setupStatus());
            assertThrows(com.aiproject.aiassitant.common.BizException.class, setup::requireConfigured);
            assertThrows(RuntimeException.class, () -> model.embed("synthetic input"));
            assertEquals(0, requests.get());
            config.setApiKeyAlias("sk-synthetic");
            assertEquals("ready", setup.setupStatus());
            assertDoesNotThrow(setup::requireConfigured);
            assertThrows(RuntimeException.class, () -> model.embed("synthetic input"));
            assertEquals(1,requests.get(),"SDK must not hide retry attempts or unknown usage");
            config.setModelName("different-model");
            assertEquals("restart", setup.setupStatus());
            assertThrows(RuntimeException.class, () -> model.embed("synthetic input"));
            assertEquals(1, requests.get());
        }finally{server.stop(0);}
    }
}
