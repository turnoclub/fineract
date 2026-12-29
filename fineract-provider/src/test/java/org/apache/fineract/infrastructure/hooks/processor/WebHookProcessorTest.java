/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.hooks.processor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import java.util.HashSet;
import java.util.Set;
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.apache.fineract.infrastructure.hooks.domain.Hook;
import org.apache.fineract.infrastructure.hooks.domain.HookConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import retrofit2.Call;
import retrofit2.Callback;

@ExtendWith(MockitoExtension.class)
class WebHookProcessorTest {

    private static final String URL = "https://example.com/hook";
    private static final String PAYLOAD = "{\"entityName\":\"LOAN\",\"actionName\":\"REPAYMENT\"}";

    @Mock
    private ProcessorHelper processorHelper;
    @Mock
    private WebHookService webHookService;
    @Mock
    private Call<Void> call;
    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private FineractContext context;

    private WebHookProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new WebHookProcessor(processorHelper);
        when(processorHelper.createWebHookService(URL)).thenReturn(webHookService);
        when(processorHelper.createCallback(URL)).thenReturn(mock(Callback.class));
        when(context.getTenantContext().getTenantIdentifier()).thenReturn("default");
    }

    private static Hook hook(String contentType, String apiKey) {
        final Set<HookConfiguration> config = new HashSet<>();
        config.add(HookConfiguration.createNewWithoutHook("string", "Payload URL", URL));
        config.add(HookConfiguration.createNewWithoutHook("string", "Content Type", contentType));
        if (apiKey != null) {
            config.add(HookConfiguration.createNewWithoutHook("string", "Api Key", apiKey));
        }
        return new Hook().setConfig(config);
    }

    @Test
    void sendsTheConfiguredApiKeyWithAJsonRequest() {
        when(webHookService.sendJsonRequest(eq(URL), eq("LOAN"), eq("REPAYMENT"), eq("default"), any(), eq("token-1"),
                any(JsonObject.class))).thenReturn(call);

        processor.process(hook("json", " token-1 "), PAYLOAD, "LOAN", "REPAYMENT", context);

        verify(call).enqueue(any());
    }

    @Test
    void sendsTheConfiguredApiKeyWithAFormRequest() {
        when(webHookService.sendFormRequest(eq(URL), eq("LOAN"), eq("REPAYMENT"), eq("default"), any(), eq("token-1"), anyMap()))
                .thenReturn(call);

        processor.process(hook("form", "token-1"), PAYLOAD, "LOAN", "REPAYMENT", context);

        verify(call).enqueue(any());
    }

    @Test
    void sendsNoApiKeyWhenNoneIsConfigured() {
        when(webHookService.sendJsonRequest(eq(URL), eq("LOAN"), eq("REPAYMENT"), eq("default"), any(), isNull(), any(JsonObject.class)))
                .thenReturn(call);

        processor.process(hook("json", null), PAYLOAD, "LOAN", "REPAYMENT", context);

        verify(call).enqueue(any());
    }

    @Test
    void sendsNoApiKeyWhenTheConfiguredOneIsBlank() {
        when(webHookService.sendJsonRequest(eq(URL), eq("LOAN"), eq("REPAYMENT"), eq("default"), any(), isNull(), any(JsonObject.class)))
                .thenReturn(call);

        processor.process(hook("json", "   "), PAYLOAD, "LOAN", "REPAYMENT", context);

        verify(call).enqueue(any());
    }
}
