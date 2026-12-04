package io.finmsg.dmn.compiler;

import io.finmsg.dmn.frontend.dsl.SourceSpan;
import java.util.Objects;
import java.util.Optional;

/**
 * Stable source and optional model/import/span identity for one diagnostic.
 */
public record DmnDiagnosticOrigin(DmnSourceId sourceId, Optional<DmnModelIdentity> modelIdentity,
		Optional<Integer> importIndex, Optional<SourceSpan> span) {

	public DmnDiagnosticOrigin {
		Objects.requireNonNull(sourceId, "sourceId");
		Objects.requireNonNull(modelIdentity, "modelIdentity");
		Objects.requireNonNull(importIndex, "importIndex");
		Objects.requireNonNull(span, "span");
		modelIdentity.ifPresent(identity -> Objects.requireNonNull(identity, "modelIdentity value"));
		importIndex.ifPresent(index -> {
			if (index < 0) {
				throw new IllegalArgumentException("importIndex must not be negative");
			}
		});
	}

	public DmnDiagnosticOrigin(DmnSourceId sourceId, Optional<DmnModelIdentity> modelIdentity,
			Optional<Integer> importIndex) {
		this(sourceId, modelIdentity, importIndex, Optional.empty());
	}

	public static DmnDiagnosticOrigin source(DmnSourceId sourceId) {
		return new DmnDiagnosticOrigin(sourceId, Optional.empty(), Optional.empty(), Optional.empty());
	}

	public DmnDiagnosticOrigin withSpan(SourceSpan span) {
		return new DmnDiagnosticOrigin(sourceId, modelIdentity, importIndex, Optional.ofNullable(span));
	}
}
