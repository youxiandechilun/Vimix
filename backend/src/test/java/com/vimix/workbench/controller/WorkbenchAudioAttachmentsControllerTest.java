package com.vimix.workbench.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.workbench.service.ChatService;
import com.vimix.workbench.service.WorkbenchViewService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WorkbenchAudioAttachmentsControllerTest {
    private final ChatService chat = mock(ChatService.class);
    private final WorkbenchViewService views = mock(WorkbenchViewService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new WorkbenchController(null, chat, views, null, null, null, null, null, null))
            .setCustomArgumentResolvers(new PrincipalArgumentResolver())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test void httpPreservesExplicitEmptyAndSelectedAudioIdsWhileAbsentFieldRemainsLegacyNull() throws Exception {
        for (String extra : List.of(",\"audioAssetIds\":[]", ",\"audioAssetIds\":[5,9]", "")) {
            mvc.perform(post("/api/v1/projects/3/messages")
                    .requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"text\":\"本轮附件\",\"clientMessageId\":\"turn\",\"audioIntent\":\"TRANSCRIBE\"" + extra + "}"))
                    .andExpect(status().isOk());
        }
        var requests = ArgumentCaptor.forClass(ChatService.SendRequest.class);
        verify(chat, times(3)).send(eq(7L), eq(3L), requests.capture());
        assertEquals(List.of(), requests.getAllValues().get(0).audioAssetIds());
        assertEquals(List.of(5L, 9L), requests.getAllValues().get(1).audioAssetIds());
        assertNull(requests.getAllValues().get(2).audioAssetIds());
    }

    @Test void canvasPlanIntentIsPreservedAtTheHttpBoundary() throws Exception {
        mvc.perform(post("/api/v1/projects/3/messages").requestAttr(AuthInterceptor.USER_ATTR,new CurrentUser(7))
                .contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"生成方案\",\"clientMessageId\":\"canvas\",\"intent\":\"CANVAS_PLAN\",\"audioIntent\":\"ARRANGE\",\"audioAssetIds\":[]}"))
                .andExpect(status().isOk());
        var request=ArgumentCaptor.forClass(ChatService.SendRequest.class); verify(chat).send(eq(7L),eq(3L),request.capture());
        assertEquals("CANVAS_PLAN",request.getValue().intent());
    }

    @Test void moreThanFourIdsIsRejectedAtTheHttpBoundaryBeforeChatOrBilling() throws Exception {
        mvc.perform(post("/api/v1/projects/3/messages")
                .requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"附件\",\"clientMessageId\":\"turn\",\"audioAssetIds\":[1,2,3,4,5]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(chat);
    }

    @Test void fileOnlyMessagePreservesEmptyTextAndAttachmentIdsAtTheHttpBoundary() throws Exception {
        mvc.perform(post("/api/v1/projects/3/messages")
                .requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"\",\"clientMessageId\":\"file-only\",\"attachmentAssetIds\":[31,42]}"))
                .andExpect(status().isOk());
        var request = ArgumentCaptor.forClass(ChatService.SendRequest.class);
        verify(chat).send(eq(7L), eq(3L), request.capture());
        assertEquals("", request.getValue().text());
        assertEquals(List.of(31L, 42L), request.getValue().attachmentAssetIds());
    }

    @Test void moreThanSixteenAttachmentsIsRejectedBeforeChatOrBilling() throws Exception {
        mvc.perform(post("/api/v1/projects/3/messages")
                .requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"\",\"clientMessageId\":\"too-many\",\"attachmentAssetIds\":[1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(chat);
    }
}
