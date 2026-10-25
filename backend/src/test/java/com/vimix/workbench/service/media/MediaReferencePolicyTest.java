package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class MediaReferencePolicyTest {
    @Test void arkCannotSilentlyIgnoreAdditionalProductImages() {
        var model = mock(ModelRow.class); when(model.protocol()).thenReturn("ark-image");
        var input = new MediaAdapter.Input(model, MediaAdapter.Kind.IMAGE, "prompt", 1000, Path.of("main.png"), null,
                List.of(Path.of("new-product.png")), "1:1", Path.of("output"));
        var error = assertThrows(MediaAdapter.RejectedException.class, () -> MediaReferencePolicy.validateImage(input));
        assertEquals("CAPABILITY_UNSUPPORTED", error.errorCode());
        assertTrue(error.getMessage().contains("1 张"));
    }

    @Test void imageReferencesWithoutMainInputAreRejectedRatherThanDiscarded() {
        var model = mock(ModelRow.class); when(model.protocol()).thenReturn("openai-image");
        var input = new MediaAdapter.Input(model, MediaAdapter.Kind.IMAGE, "prompt", 1000, null, null,
                List.of(Path.of("product.png")), "1:1", Path.of("output"));
        assertEquals("INPUT_INVALID", assertThrows(MediaAdapter.RejectedException.class,
                () -> MediaReferencePolicy.validateImage(input)).errorCode());
    }
}
