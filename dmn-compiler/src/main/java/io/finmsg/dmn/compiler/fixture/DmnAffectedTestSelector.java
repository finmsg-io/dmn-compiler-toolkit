package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.frontend.dsl.DmnDslReader;
import io.finmsg.dmn.frontend.dsl.DslModel;
import io.finmsg.dmn.frontend.dsl.DslModel.DslDecision;
import io.finmsg.dmn.frontend.dsl.DslModel.DslRef;
import io.finmsg.dmn.frontend.dsl.DslModel.DslTest;
import java.util.*;

/**
 * Dependency-graph-based affected test selector with conservative full-run
 * fallback and source-digest tagging ({@code R16-22}).
 */
public final class DmnAffectedTestSelector {

	public record Selection(String sourceDigest, boolean fallbackToFullRun, Set<String> affectedDecisions,
			List<String> selectedTestNames, int totalTests) {
	}

	private DmnAffectedTestSelector() {
	}

	public static Selection select(String dslText, Set<String> changedDecisions) {
		Objects.requireNonNull(dslText, "dslText");
		String digest = DmnPrReviewCard.sha256Hex(dslText);
		DslModel model = new DmnDslReader().parse(dslText);
		List<String> allTests = model.tests().stream().map(DslTest::name).toList();

		if (changedDecisions == null || changedDecisions.isEmpty()) {
			return new Selection(digest, true, Set.of(), allTests, allTests.size());
		}

		Set<String> declaredDecisions = new LinkedHashSet<>();
		Map<String, Set<String>> dependents = new LinkedHashMap<>();
		for (DslDecision dec : model.decisions()) {
			declaredDecisions.add(dec.name());
			for (DslRef req : dec.requires()) {
				dependents.computeIfAbsent(req.name(), k -> new LinkedHashSet<>()).add(dec.name());
			}
		}

		// Conservative fallback if any changed name is not a known decision (e.g.
		// input, BKM, or type)
		for (String ch : changedDecisions) {
			if (!declaredDecisions.contains(ch)) {
				return new Selection(digest, true, declaredDecisions, allTests, allTests.size());
			}
		}

		// Compute transitive closure of downstream affected decisions
		Set<String> affected = new LinkedHashSet<>();
		Deque<String> queue = new ArrayDeque<>(changedDecisions);
		while (!queue.isEmpty()) {
			String cur = queue.poll();
			if (affected.add(cur)) {
				for (String dep : dependents.getOrDefault(cur, Set.of())) {
					if (!affected.contains(dep)) {
						queue.add(dep);
					}
				}
			}
		}

		List<String> selected = new ArrayList<>();
		for (DslTest t : model.tests()) {
			boolean touchesAffected = t.expects().stream().anyMatch(ex -> affected.contains(ex.name()));
			if (touchesAffected) {
				selected.add(t.name());
			}
		}
		return new Selection(digest, false, Collections.unmodifiableSet(affected), List.copyOf(selected),
				allTests.size());
	}
}
