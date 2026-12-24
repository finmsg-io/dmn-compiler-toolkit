package io.finmsg.dmn.compiler.fixture;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.diff.SimpleJsonParser;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Shared project build profile ({@code build-profile/v1}, {@code dmnc build},
 * {@code R16-22}) with preflight target checks and copyable CLI command
 * rendering.
 */
public final class DmnBuildProfile {

	public static final String SCHEMA_VERSION = "build-profile/v1";

	public record Profile(String schemaVersion, String toolkitVersion, String source, String target, String out,
			boolean preflight, boolean strict) {
	}

	public record BuildResult(boolean ok, String target, Path outputPath, String sha256, int bytes,
			DmnTargetPreflight.PreflightReport preflightReport, String copyableCliCommand, String error) {
	}

	private DmnBuildProfile() {
	}

	@SuppressWarnings("unchecked")
	public static Profile load(Path profileFile) throws IOException {
		Object parsed = SimpleJsonParser.parse(Files.readString(profileFile, StandardCharsets.UTF_8));
		if (!(parsed instanceof Map<?, ?> map)) {
			throw new IllegalArgumentException("Build profile must be a JSON object");
		}
		String sv = String.valueOf(map.get("schemaVersion"));
		if (!SCHEMA_VERSION.equals(sv)) {
			throw new IllegalArgumentException("Unsupported build profile schemaVersion: " + sv);
		}
		String source = requireNonBlank(map, "source");
		String target = map.get("target") instanceof String s && !s.isBlank() ? s : "dmnir";
		String out = map.get("out") instanceof String s && !s.isBlank() ? s : "build/model.dmnir";
		String ver = map.get("toolkitVersion") instanceof String s ? s : "1.7.0";
		boolean preflight = !Boolean.FALSE.equals(map.get("preflight"));
		boolean strict = Boolean.TRUE.equals(map.get("strict"));
		return new Profile(sv, ver, source, target, out, preflight, strict);
	}

	public static BuildResult execute(Path profileFile) throws IOException {
		Profile p = load(profileFile);
		Path baseDir = profileFile.toAbsolutePath().normalize().getParent();
		Path srcPath = baseDir.resolve(p.source()).normalize();
		Path outPath = baseDir.resolve(p.out()).normalize();
		String cliCmd = "dmnc compile " + p.source() + " --out " + p.out() + " --format json";

		DmnSource src = new DmnSource(DmnSourceId.of(srcPath.toUri().toString()), Files.readAllBytes(srcPath));
		DmnModelResolver resolver = new FilesystemDmnModelResolver(srcPath.getParent());
		DmnCompilationResult compiled = new DmnCompiler().compile(src, resolver, DmnCompilerOptions.optimized());
		if (!compiled.isSuccess() || (p.strict() && !compiled.diagnostics().isEmpty())) {
			return new BuildResult(false, p.target(), outPath, null, 0, null, cliCmd,
					"Compilation failed: " + compiled.diagnostics());
		}

		DmnTargetPreflight.PreflightReport preflightReport = null;
		if (p.preflight()) {
			preflightReport = DmnTargetPreflight.check(compiled.compiledModel().orElseThrow(), p.target());
		}

		DmnIrArtifactReader.VerifiedArtifact artifact = new DmnIrScalarProducer().produce(src, resolver);
		if (outPath.getParent() != null) {
			Files.createDirectories(outPath.getParent());
		}
		Files.write(outPath, artifact.canonicalBytes());
		return new BuildResult(true, p.target(), outPath, artifact.sha256(), artifact.canonicalBytes().length,
				preflightReport, cliCmd, null);
	}

	private static String requireNonBlank(Map<?, ?> map, String key) {
		Object v = map.get(key);
		if (!(v instanceof String s) || s.isBlank()) {
			throw new IllegalArgumentException("Build profile missing required non-blank property '" + key + "'");
		}
		return s;
	}
}
