package com.vimix.creator.controller;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.service.CommentService;
import com.vimix.creator.service.ReferenceService;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ReferenceFrameControllerTest {
    private final ReferenceService references = mock(ReferenceService.class);
    private final StorageService storage = mock(StorageService.class);
    private final ReferenceRow reference = mock(ReferenceRow.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new ReferenceController(references, mock(CommentService.class), storage))
            .setCustomArgumentResolvers(new PrincipalArgumentResolver())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @BeforeEach
    void prepare() {
        when(references.get(7, 24)).thenReturn(reference);
        when(reference.mediaObjectId()).thenReturn(143L);
        when(storage.signedFrameUrl(anyLong(), anyLong())).thenAnswer(call -> "frame-" + call.getArgument(1));
    }

    @Test
    void laterBatchesKeepTheirOwnMillisecondKeysAndAllFortyItems() throws Exception {
        String[] at = IntStream.range(40, 80).mapToObj(i -> String.valueOf(i * 5 + 0.2)).toArray(String[]::new);
        mvc.perform(get("/api/v1/references/24/frames").requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                .param("at", at))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(40))
                .andExpect(jsonPath("$.data[0].atMs").value(200200))
                .andExpect(jsonPath("$.data[39].atMs").value(395200))
                .andExpect(jsonPath("$.data[39].url").value("frame-395200"));
    }

    @Test
    void oversizedRequestsFailExplicitlyInsteadOfSilentlyDroppingTailFrames() throws Exception {
        String[] at = IntStream.range(0, 41).mapToObj(String::valueOf).toArray(String[]::new);
        mvc.perform(get("/api/v1/references/24/frames").requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                .param("at", at)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        verifyNoInteractions(references, storage);
    }

    @Test
    void duplicateTimesAreRoundedToMillisecondsBeforeDeduplication() throws Exception {
        mvc.perform(get("/api/v1/references/24/frames").requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                .param("at", "1.2344", "1.234", "1.235"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].atMs").value(1234))
                .andExpect(jsonPath("$.data[1].atMs").value(1235));
        verify(storage).signedFrameUrl(143L, 1234L);
        verify(storage).signedFrameUrl(143L, 1235L);
    }

    @Test
    void invalidTimesNeverProduceSignedUrls() throws Exception {
        for (String at : new String[] { "NaN", "Infinity", "-Infinity", "-0.1", "1e20", "bad", "" }) {
            mvc.perform(get("/api/v1/references/24/frames").requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                    .param("at", at)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(storage);
    }

    @Test
    void missingMediaProducesAnEmptyList() throws Exception {
        when(reference.mediaObjectId()).thenReturn(null);
        mvc.perform(get("/api/v1/references/24/frames").requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(7))
                .param("at", "0.2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        verifyNoInteractions(storage);
    }

    @Test
    void unsignedCallAndOtherUsersReferencesCannotObtainFrameUrls() throws Exception {
        mvc.perform(get("/api/v1/references/24/frames").param("at", "0.2"))
                .andExpect(status().isUnauthorized());
        when(references.get(8, 24)).thenThrow(new BusinessException(ErrorCode.NOT_FOUND));
        mvc.perform(get("/api/v1/references/24/frames").requestAttr(AuthInterceptor.USER_ATTR, new CurrentUser(8))
                .param("at", "0.2")).andExpect(status().isNotFound());
        verifyNoInteractions(storage);
    }
}
