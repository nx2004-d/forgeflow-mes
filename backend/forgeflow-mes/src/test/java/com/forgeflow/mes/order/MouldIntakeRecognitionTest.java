package com.forgeflow.mes.order;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;

public class MouldIntakeRecognitionTest {
    @Test
    public void returnsExplicitNumbersAndRecognizableDesignCodesWithoutDuplicates() {
        assertEquals(Arrays.asList("970107K02", "M-123", "B12345A"), MouldIntakeRecognition.extractCandidates(
            "图号：９７０１０７ｋ０２-Demo Shapes\nOrder No.: m-123.\n参考 970107K02 和 B12345a"));
    }

    @Test
    public void ignoresUnlabeledNumbersAndEmbeddedFragments() {
        assertEquals(Collections.emptyList(), MouldIntakeRecognition.extractCandidates(
            "数量：100\n2026-11-20\nA970107K020\nOrder No: MISSING\nOrder No: 9701071<02"));
    }

    @Test
    public void keepsDifferentCandidatesForHumanConfirmation() {
        assertEquals(Arrays.asList("970107K02", "970108N10"),
            MouldIntakeRecognition.extractCandidates("970107K02 and 970108N10"));
    }
}
