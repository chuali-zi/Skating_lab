package com.skatingcoach.planning;

import com.skatingcoach.api.ApiException;
import com.skatingcoach.scoring.ScoringModels.Element;
import com.skatingcoach.scoring.ScoringService;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;

/** One-based exact pins shared by preview and recovery; not a first-jump match. */
final class FixedJumpPositions {
    private FixedJumpPositions() {}

    static Map<Integer, String> normalize(Map<Integer, String> raw, int slots) {
        Map<Integer, String> result = new TreeMap<>();
        if (raw == null) return result;
        if (raw.size() > slots) throw new ApiException(HttpStatus.BAD_REQUEST,
                "FIXED_POSITION_OUT_OF_RANGE", "固定跳位超出原编排范围。");
        for (var pin : raw.entrySet()) {
            var pos = pin.getKey();
            if (pos == null || pos < 1 || pos > slots) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "FIXED_POSITION_OUT_OF_RANGE", "固定跳位超出原编排范围。");
            }
            try {
                result.put(pos, ConstrainedLayoutSolver.key(pin.getValue(), false));
            } catch (IllegalArgumentException ex) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FIXED_ACTION", "第 " + pos + " 跳的固定动作格式无效。");
            }
        }
        return result;
    }

    static void validateFuture(List<Element> original, int completed, Map<Integer, String> fixed) {
        for (var pin : fixed.entrySet()) {
            int pos = pin.getKey();
            if (pos > completed && !pin.getValue().equals(actionKey(original.get(pos - 1)))) {
                throw new ApiException(HttpStatus.CONFLICT, "FIXED_POSITION_CONFLICT",
                        "第 " + pos + " 跳与固定动作不一致，请重新确认编排。");
            }
        }
    }

    static String actionKey(Element element) {
        if (element == null || element.jumps() == null) return "";
        return String.join("+", element.jumps().stream().map(ScoringService::normalizeJumpCode).toList());
    }

}
