package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnNamedDecisionTrace;
import io.finmsg.dmn.compiler.DmnNamedTracedResult;
import java.util.*;

/**
 * Recorded trace replay builder ({@code R16-23} / {@code IDEA-027} {@code P3}).
 *
 * <p>
 * Explicitly labeled {@code TRACE_REPLAY} (ordered playback of recorded
 * evaluation frames, not live JVM breakpoint stepping).
 */
public final class DmnTraceReplay {

	public static final String MODE = "TRACE_REPLAY";

	public record ReplayFrame(int stepIndex, String decisionName, int decisionId, String hitPolicy,
			List<String> evaluatedDependencies, List<Integer> matchedRuleIds, List<Integer> selectedRuleIds,
			boolean usedDefaultOutput, Object result) {
	}

	public record ReplaySession(String mode, String modelName, int totalSteps, List<ReplayFrame> frames,
			Map<String, Object> finalOutputs) {
	}

	private DmnTraceReplay() {
	}

	public static ReplaySession record(DmnCompiledModel model, Map<String, Object> inputs) {
		Objects.requireNonNull(model, "model");
		DmnNamedTracedResult traced = model.evaluateWithTrace(inputs == null ? Map.of() : inputs);
		List<ReplayFrame> frames = new ArrayList<>(traced.decisions().size());
		int step = 0;
		for (DmnNamedDecisionTrace dt : traced.decisions()) {
			frames.add(new ReplayFrame(step++, dt.decisionName(), dt.decisionId(),
					dt.hitPolicy().map(Enum::name).orElse("LITERAL"), dt.evaluatedDependencies(), dt.matchedRuleIds(),
					dt.selectedRuleIds(), dt.usedDefaultOutput(), dt.result()));
		}
		return new ReplaySession(MODE, model.modelName(), frames.size(), List.copyOf(frames),
				Collections.unmodifiableMap(new LinkedHashMap<>(traced.outputs())));
	}
}
