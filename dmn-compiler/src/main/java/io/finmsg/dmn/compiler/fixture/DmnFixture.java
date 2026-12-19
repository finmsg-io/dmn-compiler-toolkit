package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.diff.DmnPolicyDiff;
import java.util.*;

/**
 * In-memory representation of a validated {@code fixture/v1} (or compatible
 * legacy array) suite shared across CLI, VS Code, and MCP ({@code R16-12}).
 */
public record DmnFixture(String schemaVersion, boolean legacyFormat, String description, String model,
		List<FixtureCase> cases) {

	public static final String SCHEMA_V1 = "fixture/v1";

	public DmnFixture {
		Objects.requireNonNull(schemaVersion, "schemaVersion");
		cases = List.copyOf(cases);
	}

	public List<DmnPolicyDiff.ReplayCase> toReplayCases() {
		List<DmnPolicyDiff.ReplayCase> out = new ArrayList<>(cases.size());
		for (FixtureCase fc : cases) {
			out.add(new DmnPolicyDiff.ReplayCase(fc.id(), fc.inputs()));
		}
		return out;
	}

	public record FixtureCase(String id, String description, Map<String, Object> inputs, List<String> decisions,
			Map<String, Object> expected, String expectedError, List<String> tags, Map<String, Object> provenance) {

		public FixtureCase {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(inputs, "inputs");
			inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
			decisions = decisions == null ? List.of() : List.copyOf(decisions);
			expected = expected == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(expected));
			tags = tags == null ? List.of() : List.copyOf(tags);
			provenance = provenance == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(provenance));
		}

		public boolean hasAssertions() {
			return (expected != null && !expected.isEmpty()) || expectedError != null;
		}
	}
}
