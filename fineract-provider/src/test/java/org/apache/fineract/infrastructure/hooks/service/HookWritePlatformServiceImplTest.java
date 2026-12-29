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
package org.apache.fineract.infrastructure.hooks.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.hooks.data.HookCreateRequest;
import org.apache.fineract.infrastructure.hooks.data.HookEventData;
import org.apache.fineract.infrastructure.hooks.data.HookUpdateRequest;
import org.apache.fineract.infrastructure.hooks.data.HookUpdateResponse;
import org.apache.fineract.infrastructure.hooks.domain.Hook;
import org.apache.fineract.infrastructure.hooks.domain.HookConfiguration;
import org.apache.fineract.infrastructure.hooks.domain.HookRepository;
import org.apache.fineract.infrastructure.hooks.domain.HookResource;
import org.apache.fineract.infrastructure.hooks.domain.HookSchema;
import org.apache.fineract.infrastructure.hooks.domain.HookTemplate;
import org.apache.fineract.infrastructure.hooks.domain.HookTemplateRepository;
import org.apache.fineract.infrastructure.hooks.mapper.HookEventMapper;
import org.apache.fineract.infrastructure.hooks.processor.ProcessorHelper;
import org.apache.fineract.infrastructure.hooks.processor.WebHookService;
import org.apache.fineract.template.domain.TemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import retrofit2.Call;

@ExtendWith(MockitoExtension.class)
class HookWritePlatformServiceImplTest {

    @Mock
    private HookRepository hookRepository;
    @Mock
    private HookTemplateRepository hookTemplateRepository;
    @Mock
    private TemplateRepository ugdTemplateRepository;
    @Mock
    private ProcessorHelper processorHelper;
    @Mock
    private HookEventMapper hookEventMapper;
    @Mock
    private WebHookService webHookService;
    @Mock
    private Call<Void> call;

    private HookWritePlatformServiceImpl service;
    private Hook hook;

    @BeforeEach
    void setUp() {
        service = new HookWritePlatformServiceImpl(hookRepository, hookTemplateRepository, ugdTemplateRepository, processorHelper,
                hookEventMapper);
        hook = new Hook().setName("Notify CRM").setIsActive(true);
        lenient().when(hookRepository.findById(1L)).thenReturn(Optional.of(hook));
    }

    @Test
    void updateHookAppliesNewDisplayNameAndActiveFlag() {
        final HookUpdateResponse response = service
                .updateHook(HookUpdateRequest.builder().id(1L).displayName("Notify CRM v2").isActive(false).build());

        assertEquals("Notify CRM v2", hook.getName());
        assertFalse(hook.getIsActive());
        assertTrue(response.getChanges().containsKey(HookUpdateRequest.Fields.displayName));
        assertTrue(response.getChanges().containsKey(HookUpdateRequest.Fields.isActive));
        verify(hookRepository).saveAndFlush(hook);
    }

    @Test
    void updateHookKeepsDisplayNameAndActiveFlagWhenNotSent() {
        service.updateHook(HookUpdateRequest.builder().id(1L).build());

        assertEquals("Notify CRM", hook.getName());
        assertTrue(hook.getIsActive());
        verify(hookRepository, never()).saveAndFlush(hook);
    }

    private HookTemplate webTemplate() {
        final HookTemplate template = new HookTemplate().setName("Web");
        template.setFields(Set.of(new HookSchema().setFieldType("string").setFieldName("Payload URL")));
        hook.setTemplate(template);
        return template;
    }

    @Test
    void updateHookRejectsAPayloadUrlThatMayNotBeCalled() {
        webTemplate();
        doThrow(new IllegalArgumentException("Host 10.0.0.1 resolves to a non-public address")).when(processorHelper)
                .assertUrlAllowed("http://10.0.0.1/hook");

        final HookUpdateRequest request = HookUpdateRequest.builder().id(1L).config(Map.of("Payload URL", "http://10.0.0.1/hook")).build();

        assertThrows(PlatformApiDataValidationException.class, () -> service.updateHook(request));
        verify(hookRepository, never()).saveAndFlush(any(Hook.class));
    }

    @Test
    void updateHookAcceptsAPayloadUrlThatMayBeCalled() throws Exception {
        webTemplate();
        when(processorHelper.createWebHookService("https://example.com/hook")).thenReturn(webHookService);
        when(webHookService.sendEmptyRequest("https://example.com/hook")).thenReturn(call);

        final HookUpdateResponse response = service
                .updateHook(HookUpdateRequest.builder().id(1L).config(Map.of("Payload URL", "https://example.com/hook")).build());

        verify(processorHelper).assertUrlAllowed("https://example.com/hook");
        verify(call).execute();
        assertTrue(response.getChanges().containsKey(HookUpdateRequest.Fields.config));
        verify(hookRepository).saveAndFlush(hook);
    }

    private HookTemplate webTemplateWithApiKey() {
        final HookTemplate template = new HookTemplate().setName("Web");
        template.setFields(Set.of(new HookSchema().setFieldType("string").setFieldName("Payload URL"),
                new HookSchema().setFieldType("string").setFieldName("Content Type"),
                new HookSchema().setFieldType("string").setFieldName("Api Key").setOptional(true)));
        hook.setTemplate(template);
        return template;
    }

    private void payloadUrlIsReachable() throws Exception {
        when(processorHelper.createWebHookService("https://example.com/hook")).thenReturn(webHookService);
        when(webHookService.sendEmptyRequest("https://example.com/hook")).thenReturn(call);
    }

    private static String configValue(Hook hook, String fieldName) {
        return hook.getConfig().stream().filter(c -> c.getFieldName().equals(fieldName)).map(HookConfiguration::getFieldValue).findFirst()
                .orElse(null);
    }

    private HookCreateRequest createRequest(Map<String, String> config) {
        return HookCreateRequest.builder().name("Web").displayName("turno").isActive(true)
                .events(List.of(HookEventData.instance("REPAYMENT", "LOAN"))).config(config).build();
    }

    @Test
    void createHookAcceptsAWebHookWithoutTheOptionalApiKey() throws Exception {
        final HookTemplate template = webTemplateWithApiKey();
        when(hookTemplateRepository.findOne("Web")).thenReturn(template);
        when(hookEventMapper.map(anyList())).thenReturn(Set.of(new HookResource()));
        payloadUrlIsReachable();

        service.createHook(createRequest(Map.of("Payload URL", "https://example.com/hook", "Content Type", "json")));

        verify(hookRepository).saveAndFlush(any(Hook.class));
    }

    @Test
    void createHookStoresTheApiKeyUnderTheTemplateFieldName() throws Exception {
        final HookTemplate template = webTemplateWithApiKey();
        when(hookTemplateRepository.findOne("Web")).thenReturn(template);
        when(hookEventMapper.map(anyList())).thenReturn(Set.of(new HookResource()));
        payloadUrlIsReachable();
        final ArgumentCaptor<Hook> saved = ArgumentCaptor.forClass(Hook.class);

        service.createHook(
                createRequest(Map.of("Payload URL", "https://example.com/hook", "Content Type", "json", "api key", "token-123456")));

        verify(hookRepository).saveAndFlush(saved.capture());
        assertEquals("token-123456", configValue(saved.getValue(), "Api Key"));
    }

    @Test
    void updateHookKeepsTheStoredApiKeyWhenItsMaskedFormIsSentBack() throws Exception {
        webTemplateWithApiKey();
        hook.getConfig().add(HookConfiguration.createNew(hook, "string", "Api Key", "token-123456"));
        payloadUrlIsReachable();

        final HookUpdateResponse response = service.updateHook(HookUpdateRequest.builder().id(1L)
                .config(Map.of("Payload URL", "https://example.com/hook", "Content Type", "json", "Api Key", "t*******3456")).build());

        assertEquals("token-123456", configValue(hook, "Api Key"));
        assertEquals("t*******3456", ((Map<?, ?>) response.getChanges().get(HookUpdateRequest.Fields.config)).get("Api Key"));
    }

    @Test
    void updateHookReplacesTheApiKeyAndMasksItInTheResponse() throws Exception {
        webTemplateWithApiKey();
        hook.getConfig().add(HookConfiguration.createNew(hook, "string", "Api Key", "token-123456"));
        payloadUrlIsReachable();

        final HookUpdateResponse response = service.updateHook(HookUpdateRequest.builder().id(1L)
                .config(Map.of("Payload URL", "https://example.com/hook", "Content Type", "json", "Api Key", "token-new-7890")).build());

        assertEquals("token-new-7890", configValue(hook, "Api Key"));
        assertEquals("t*********7890", ((Map<?, ?>) response.getChanges().get(HookUpdateRequest.Fields.config)).get("Api Key"));
    }
}
