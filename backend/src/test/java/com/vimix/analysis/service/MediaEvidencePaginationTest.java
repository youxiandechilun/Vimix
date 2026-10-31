package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MediaEvidencePaginationTest {
    @TempDir Path temporary;

    @Test void consecutivePagesCoverEveryShotInsteadOfResamplingAcrossTheWholeVideo() throws Exception {
        Path video = Files.createFile(temporary.resolve("reference.mp4"));
        var service = spy(new MediaEvidenceService(mock(VimixProperties.class)));
        doReturn("jpeg").when(service).frame(eq(video), anyDouble());
        doReturn(false).when(service).hasAudio(video);
        var shots = timeline(80);
        var first = service.extractPage(video, 320, 24, 1, shots);
        var second = service.extractPage(video, 320, 24, 9, shots);
        var finalPage = service.extractPage(video, 320, 24, 73, shots);
        assertEquals(24, first.frames().size());
        assertEquals("frame-8-end", first.frames().getLast().label());
        var attempted=(java.util.Map<?,?>)AnalysisEvidence.visualPage(first,1,24).get("attemptedShots");
        assertEquals(8,attempted.size());assertTrue(attempted.containsKey("8"));assertFalse(attempted.containsKey("9"));
        assertEquals("frame-9-start", second.frames().getFirst().label());
        assertEquals(9, second.frames().getFirst().shotIndex());
        assertEquals(32.04, second.frames().getFirst().atSec());
        assertEquals(24, finalPage.frames().size());
        assertEquals("frame-80-end", finalPage.frames().getLast().label());
        assertEquals(shots, second.shots());
        var observed=new java.util.HashSet<Integer>();
        for(int cursor=1;cursor<=shots.size();){
            var page=service.extractPage(video,320,24,cursor,shots);
            assertTrue(page.frames().size()<=24);page.frames().forEach(frame->observed.add(frame.shotIndex()));
            cursor=MediaEvidenceService.pageEnd(shots,cursor,24)+1;
        }
        assertEquals(80,observed.size());
    }

    @Test void failedFrameDoesNotShiftFollowingEvidenceLabelsAndOutOfRangeIsRejected() throws Exception {
        Path video = Files.createFile(temporary.resolve("reference.mp4"));
        var service = spy(new MediaEvidenceService(mock(VimixProperties.class)));
        doAnswer(call -> ((double) call.getArgument(1)) == 6 ? null : "jpeg").when(service).frame(eq(video), anyDouble());
        doReturn(false).when(service).hasAudio(video);
        var page = service.extractPage(video, 12, 24, 1, timeline(3));
        assertFalse(page.frames().stream().anyMatch(frame->frame.label().equals("frame-2")));
        assertTrue(page.frames().stream().anyMatch(frame->frame.label().equals("frame-2-start")));
        assertTrue(page.frames().stream().anyMatch(frame->frame.label().equals("frame-3")));
        assertEquals(3, page.frames().getLast().shotIndex());
        assertThrows(BusinessException.class, () -> service.extractPage(video, 12, 24, 4, timeline(3)));
    }

    @Test void shortRealFitnessShapeIncludesOpeningFaceAndSleeveActionInsteadOfTwoMidpoints() throws Exception {
        Path video=Files.createFile(temporary.resolve("fitness.mp4"));
        var service=spy(new MediaEvidenceService(mock(VimixProperties.class)));
        doReturn("jpeg").when(service).frame(eq(video),anyDouble());doReturn(true).when(service).hasAudio(video);
        var shots=List.of(new MediaEvidenceService.Shot(0,8.03),new MediaEvidenceService.Shot(8.03,11.6));
        var page=service.extractPage(video,11.6,24,1,shots);
        assertEquals(8,page.frames().size());assertEquals(shots,page.shots());
        assertEquals(.04,page.frames().getFirst().atSec());assertEquals("frame-1-start",page.frames().getFirst().label());
        assertTrue(page.frames().stream().anyMatch(f->f.label().equals("frame-1-quarter")&&Math.abs(f.atSec()-2.01)<.02));
        assertTrue(page.frames().stream().anyMatch(f->f.label().equals("frame-1-three-quarter")&&Math.abs(f.atSec()-6.02)<.02));
        assertEquals(11.56,page.frames().getLast().atSec());
        assertEquals(1,MediaEvidenceService.pageEnd(shots,1,5));
        assertEquals(3,service.extractPage(video,11.6,5,2,shots).frames().size());
        assertEquals(1,service.extractPage(video,11.6,1,1,shots).frames().size());
    }

    private List<MediaEvidenceService.Shot> timeline(int count) {
        return IntStream.range(0, count).mapToObj(i -> new MediaEvidenceService.Shot(i * 4., (i + 1) * 4.)).toList();
    }
}
