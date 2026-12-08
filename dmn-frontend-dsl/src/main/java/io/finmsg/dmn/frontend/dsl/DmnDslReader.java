package io.finmsg.dmn.frontend.dsl;

import io.finmsg.dmn.model.Definitions;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Public entry point for reading, parsing, formatting, and lowering
 * {@code .decision} DSL models into canonical DMN {@link Definitions} protobufs
 * with full {@link SourceSpan} and {@link FeelSourceMap} provenance.
 */
public final class DmnDslReader {

	/**
	 * Result of parsing and lowering a {@code .decision} document alongside its
	 * source map for embedded FEEL and import diagnostic attribution.
	 */
	public record DslReadResult(Definitions definitions, DslModel ast, FeelSourceMap.DocumentMap sourceMap) {
	}

	public DslModel parse(String source) {
		return parse(source, DmnDslReadOptions.defaults());
	}

	public DslModel parse(String source, DmnDslReadOptions options) {
		return DmnDslParser.parse(source, options);
	}

	public Definitions read(String source) {
		return read(source, DmnDslReadOptions.defaults());
	}

	public Definitions read(String source, DmnDslReadOptions options) {
		return DmnDslLowerer.lower(parse(source, options));
	}

	public Definitions read(byte[] utf8Bytes, DmnDslReadOptions options) {
		return readWithSourceMap(utf8Bytes, options).definitions();
	}

	public DslReadResult readWithSourceMap(String source) {
		return readWithSourceMap(source, DmnDslReadOptions.defaults());
	}

	public DslReadResult readWithSourceMap(String source, DmnDslReadOptions options) {
		DslModel ast = parse(source, options);
		DmnDslLowerer.LoweredDsl lowered = DmnDslLowerer.lowerWithSourceMap(ast);
		return new DslReadResult(lowered.definitions(), ast, lowered.sourceMap());
	}

	public DslReadResult readWithSourceMap(byte[] utf8Bytes, DmnDslReadOptions options) {
		Objects.requireNonNull(utf8Bytes, "utf8Bytes");
		Objects.requireNonNull(options, "options");
		if (utf8Bytes.length > options.maxBytes()) {
			throw new DmnDslParseException(new DmnDslDiagnostic("DSL-LIMIT-BYTES", SourceSpan.point(1, 1, 0),
					"DSL source exceeds maxBytes=" + options.maxBytes() + " (actual=" + utf8Bytes.length + ")"));
		}
		return readWithSourceMap(new String(utf8Bytes, StandardCharsets.UTF_8), options);
	}

	public String format(String source) {
		return DmnDslFormatter.format(parse(source));
	}

	/**
	 * Heuristic to distinguish {@code .decision} DSL sources from DMN XML sources.
	 */
	public static boolean isDslSource(String sourceId, byte[] content) {
		if (sourceId != null && sourceId.toLowerCase(java.util.Locale.ROOT).endsWith(".decision")) {
			return true;
		}
		if (content == null || content.length == 0) {
			return false;
		}
		String prefix = new String(content, 0, Math.min(content.length, 256), StandardCharsets.UTF_8);
		if (prefix.startsWith("\uFEFF")) {
			prefix = prefix.substring(1);
		}
		prefix = prefix.stripLeading();
		return !prefix.startsWith("<")
				&& (prefix.startsWith("model ") || prefix.startsWith("//") || prefix.startsWith("/*"));
	}
}
