package com.footballanalyzer.service.rowvalue;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiProbabilityServiceTest {

    @Test
    void valueSignsAreCleanedOrderedAndCapped() {
        assertEquals("X,2", AiProbabilityService.valueSigns(List.of("2", " x ")));
        assertEquals("1", AiProbabilityService.valueSigns(List.of("1", "1")));
        assertEquals("", AiProbabilityService.valueSigns(List.of("1", "X", "2"))); // all three = no opinion
        assertEquals("", AiProbabilityService.valueSigns(Arrays.asList("hemma", null)));
        assertEquals("", AiProbabilityService.valueSigns(null));
    }
}
