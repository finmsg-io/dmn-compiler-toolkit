package io.finmsg.dmn.tck;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** One input/expected-result combination from a DMN TCK test file. */
public record TckTestCase(String id, String name, Map<String, TckValue> inputs, Map<String, TckValue> expectedResults,
		Set<String> expectedErrorResults, Optional<String> invocableName, Optional<String> type,
		Map<String, String> inputNamespaces, List<NamespacedInput> namespacedInputs) {

	public record NamespacedInput(String name, Optional<String> namespace, TckValue value) {
		public NamespacedInput {
			Objects.requireNonNull(name, "name");
			namespace = Objects.requireNonNullElse(namespace, Optional.empty());
			Objects.requireNonNull(value, "value");
		}
	}

	public TckTestCase {
		if (Objects.requireNonNull(id, "id").isBlank())
			throw new IllegalArgumentException("TCK case ID is blank");
		Objects.requireNonNull(name, "name");
		inputs = Map.copyOf(inputs);
		Map<String, String> resolvedNamespaces = Map.copyOf(inputNamespaces);
		inputNamespaces = resolvedNamespaces;
		namespacedInputs = namespacedInputs == null
				? inputs.entrySet().stream()
						.map(e -> new NamespacedInput(e.getKey(),
								Optional.ofNullable(resolvedNamespaces.get(e.getKey())), e.getValue()))
						.toList()
				: List.copyOf(namespacedInputs);
		expectedResults = Map.copyOf(expectedResults);
		expectedErrorResults = Set.copyOf(expectedErrorResults);
		invocableName = Objects.requireNonNullElse(invocableName, Optional.empty());
		type = Objects.requireNonNullElse(type, Optional.empty());
		if (expectedResults.isEmpty())
			throw new IllegalArgumentException("TCK case has no expected results");
		if (!expectedResults.keySet().containsAll(expectedErrorResults))
			throw new IllegalArgumentException("Expected-error result is not a declared result node");
	}

	public TckTestCase(String id, String name, Map<String, TckValue> inputs, Map<String, TckValue> expectedResults,
			Set<String> expectedErrorResults, Optional<String> invocableName, Optional<String> type,
			Map<String, String> inputNamespaces) {
		this(id, name, inputs, expectedResults, expectedErrorResults, invocableName, type, inputNamespaces, null);
	}

	public TckTestCase(String id, String name, Map<String, TckValue> inputs, Map<String, TckValue> expectedResults,
			Set<String> expectedErrorResults, Optional<String> invocableName, Optional<String> type) {
		this(id, name, inputs, expectedResults, expectedErrorResults, invocableName, type, Map.of(), null);
	}

	public TckTestCase(String id, String name, Map<String, TckValue> inputs, Map<String, TckValue> expectedResults,
			Set<String> expectedErrorResults) {
		this(id, name, inputs, expectedResults, expectedErrorResults, Optional.empty(), Optional.empty());
	}

	public TckTestCase(String id, String name, Map<String, TckValue> inputs, Map<String, TckValue> expectedResults) {
		this(id, name, inputs, expectedResults, Set.of(), Optional.empty(), Optional.empty());
	}
}
