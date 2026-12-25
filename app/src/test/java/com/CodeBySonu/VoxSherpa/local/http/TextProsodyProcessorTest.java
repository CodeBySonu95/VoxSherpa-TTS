package com.CodeBySonu.VoxSherpa.local.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class TextProsodyProcessorTest {

    @Test
    public void cleanMarkdown_stripsFormattingAndLinksCleanly() {
        String raw = "### Title\n**Hello** *smiles* check [VoxSherpa](https://example.com) and `code`!";
        String cleaned = TextProsodyProcessor.cleanMarkdown(raw);
        assertEquals("Title\nHello smiles check VoxSherpa and code!", cleaned);
    }

    @Test
    public void splitSpeakerSegments_extractsSpeakerIdsAndGapFlags() {
        String script = "[speaker1] Hello there! [speaker2] Hi back!";
        List<TextProsodyProcessor.SpeakerSegment> segs =
                TextProsodyProcessor.splitSpeakerSegments(script, true);

        assertEquals(2, segs.size());
        assertEquals(Integer.valueOf(1), segs.get(0).speakerIdOverride);
        assertEquals("Hello there!", segs.get(0).text);
        assertFalse(segs.get(0).applySpeakerGap);

        assertEquals(Integer.valueOf(2), segs.get(1).speakerIdOverride);
        assertEquals("Hi back!", segs.get(1).text);
        assertTrue(segs.get(1).applySpeakerGap);
    }

    @Test
    public void splitSpeakerSegments_whenDisabledLeavesTextUntouched() {
        String script = "[speaker1] Hello!";
        List<TextProsodyProcessor.SpeakerSegment> segs =
                TextProsodyProcessor.splitSpeakerSegments(script, false);

        assertEquals(1, segs.size());
        assertNull(segs.get(0).speakerIdOverride);
        assertEquals("[speaker1] Hello!", segs.get(0).text);
    }

    @Test
    public void buildProsodyActions_handlesEmotionTagsAndSmartPunctuation() {
        List<TextProsodyProcessor.ProsodyAction> actions = TextProsodyProcessor.buildProsodyActions(
                "[whispers] Secret message.", true, true, 1.0f, 1.0f, 0.5f);

        assertEquals(2, actions.size());
        TextProsodyProcessor.ProsodyAction speak = actions.get(0);
        assertFalse(speak.isPause);
        assertEquals("Secret message", speak.text);
        assertEquals(0.65f, speak.targetVolume, 0.001f);
        assertEquals(0.95f, speak.speed, 0.001f);
        assertEquals(1.05f, speak.pitch, 0.001f);

        TextProsodyProcessor.ProsodyAction pause = actions.get(1);
        assertTrue(pause.isPause);
        assertTrue(pause.pauseMs > 200);
    }
}
