package com.skatingcoach.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.skatingcoach.api.JumpCatalogController.CombinationSuggestRequest;
import com.skatingcoach.api.JumpCatalogController.CombinationValidateRequest;
import com.skatingcoach.scoring.ScoringModels.ElementType;
import java.util.List;
import org.junit.jupiter.api.Test;

class JumpCatalogControllerTest {
    private final JumpCatalogController controller = new JumpCatalogController();

    @Test
    void soloJumpCatalogExcludesEulerHasTwentyFourJumpsWithExact202627Sov() {
        var jumps = controller.jumps();
        assertThat(jumps).hasSize(24);
        assertThat(jumps).noneMatch(j -> j.code().equalsIgnoreCase("1Eu") || j.code().equalsIgnoreCase("Eu"));
        assertThat(jumps.stream().filter(j -> j.code().equals("3Lz")).findFirst()).isPresent()
                .get().satisfies(j -> {
                    assertThat(j.revolutions()).isEqualTo(3);
                    assertThat(j.baseValue()).isEqualByComparingTo("5.90");
                });
        assertThat(jumps.stream().filter(j -> j.code().equals("2A")).findFirst()).isPresent()
                .get().satisfies(j -> assertThat(j.baseValue()).isEqualByComparingTo("3.30"));
    }

    @Test
    void dynamicallySuggestsCombinationsAndSequencesFromSelectedSingles() {
        List<String> singles = List.of("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2T", "2Lo");

        var all = controller.suggestCombinations(new CombinationSuggestRequest(singles, "isu-2026-27-senior-women-fs", ""));
        assertThat(all.items()).isNotEmpty().hasSizeLessThanOrEqualTo(40);
        // Must include 3Lo+3T, 3Lz+3T, 3F+1Eu+3S, and 3Lz+2A+2A sequence!
        assertThat(all.items()).extracting(JumpCatalogController.CombinationSuggestion::key)
                .contains("3Lz+3T", "3F+3T", "3Lo+3T", "3Lz+2A+2A", "3Lz+1Eu+3S");

        // Video pain point: searching "3Lo" must return 3Lo+3T, 3Lo+2T, 3Lo+1Eu+3S, etc.!
        var lo = controller.suggestCombinations(new CombinationSuggestRequest(singles, "isu-2026-27-senior-women-fs", "3Lo"));
        assertThat(lo.items()).extracting(JumpCatalogController.CombinationSuggestion::key)
                .contains("3Lo+3T", "3Lo+2T", "3Lo+1Eu+3S");

        // Short program must NOT suggest 3-jump combos or Axel sequences!
        var sp = controller.suggestCombinations(new CombinationSuggestRequest(singles, "isu-2026-27-senior-women-sp", ""));
        assertThat(sp.items()).allSatisfy(item -> {
            assertThat(item.type()).isEqualTo(ElementType.COMBINATION);
            assertThat(item.jumps()).hasSize(2);
        });
    }

    @Test
    void defaultsAreSearchableOnlyWhenNoSinglesWereSupplied() {
        String womensShortProgram = "isu-2026-27-senior-women-sp";
        var blocked = new CombinationSuggestRequest(List.of("4S"), womensShortProgram, "");
        assertThat(controller.suggestCombinations(blocked).items()).isEmpty();

        var browsing = new CombinationSuggestRequest(List.of(), womensShortProgram, "3S+2T");
        assertThat(controller.suggestCombinations(browsing).items())
                .extracting(JumpCatalogController.CombinationSuggestion::key)
                .containsExactly("3S+2T");
    }

    @Test
    void validatesCustomCombinationsWithBiomechanicsAndExactBv() {
        var validCombo = controller.validateCombination(new CombinationValidateRequest("3lo + 3t", "isu-2026-27-senior-women-fs"));
        assertThat(validCombo.valid()).isTrue();
        assertThat(validCombo.normalizedKey()).isEqualTo("3Lo+3T");
        assertThat(validCombo.type()).isEqualTo(ElementType.COMBINATION);
        assertThat(validCombo.baseValue()).isEqualByComparingTo("9.10");
        assertThat(validCombo.message()).contains("9.10");

        var validEuler = controller.validateCombination(new CombinationValidateRequest("3F+1Eu+3S", "isu-2026-27-senior-women-fs"));
        assertThat(validEuler.valid()).isTrue();
        assertThat(validEuler.baseValue()).isEqualByComparingTo("9.60"); // 26/27 1Eu = 0.00

        var validEuler2526 = controller.validateCombination(new CombinationValidateRequest("3F+1Eu+3S", "isu-2025-26-senior-women-fs"));
        assertThat(validEuler2526.valid()).isTrue();
        assertThat(validEuler2526.baseValue()).isEqualByComparingTo("10.10"); // 25/26 1Eu = 0.50

        var validSeq = controller.validateCombination(new CombinationValidateRequest("3Lz+2A+2A+SEQ", "isu-2026-27-senior-women-fs"));
        assertThat(validSeq.valid()).isTrue();
        assertThat(validSeq.type()).isEqualTo(ElementType.SEQUENCE);
        assertThat(validSeq.normalizedKey()).isEqualTo("3Lz+2A+2A");
        assertThat(validSeq.baseValue()).isEqualByComparingTo("12.50");

        // Illegal direct takeoff edge: 3Lz+3F (must use T/Lo or 1Eu)
        var illegalEdge = controller.validateCombination(new CombinationValidateRequest("3Lz+3F", "isu-2026-27-senior-women-fs"));
        assertThat(illegalEdge.valid()).isFalse();
        assertThat(illegalEdge.message()).contains("1Eu");

        // Illegal in SP: Axel sequence
        var illegalSpSeq = controller.validateCombination(new CombinationValidateRequest("3Lz+2A", "isu-2026-27-senior-women-sp"));
        assertThat(illegalSpSeq.valid()).isFalse();
        assertThat(illegalSpSeq.message()).contains("短节目");
    }
}
