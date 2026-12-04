package io.finmsg.dmn.compiler;

import io.finmsg.dmn.frontend.dsl.FeelSourceMap;
import io.finmsg.dmn.model.Definitions;
import java.util.Objects;
import java.util.Optional;

/**
 * One immutable source, its parsed DMN definitions, and optional DSL source map
 * for embedded FEEL / import diagnostic attribution.
 */
public record LoadedDmnModel(DmnSource source, Definitions model, Optional<FeelSourceMap.DocumentMap> dslSourceMap) {

	public LoadedDmnModel {
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(dslSourceMap, "dslSourceMap");
	}

	public LoadedDmnModel(DmnSource source, Definitions model) {
		this(source, model, Optional.empty());
	}

	public DmnSourceId id() {
		return source.id();
	}
}
