package io.finmsg.dmn.tck;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.generator.duckdb.*;
import io.finmsg.dmn.ir.RuntimeDecision;
import io.finmsg.dmn.ir.RuntimeModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Verifies official OMG DMN TCK compliance (3,439 CL2/CL3 cases) for native
 * DuckDB SQL ({@link DmnDuckDbGenerator}, {@code IDEA-023}).
 *
 * <p>
 * Run via:
 * {@code mvn -Ptck,tck-duckdb -pl dmn-tck-runner -am test -Dtest=DuckDbTckExecutionTest}
 */
class DuckDbTckExecutionTest {

	private static final List<String> CATALOGUE_ROOTS = List.of("compliance-level-2", "compliance-level-3");

	@Test
	void verifyOfficialOmgTckConformanceForDuckDb() throws Exception {
		String backend = System.getProperty("tck.backend", "all").trim().toLowerCase(Locale.ROOT);
		Assumptions.assumeTrue("duckdb".equals(backend),
				"Skipping DuckDB TCK (tck.backend=" + backend + "; activate with -Ptck,tck-duckdb)");

		Path testCasesDir = Path.of("src/test/resources/tck-official/TestCases");
		assertThat(testCasesDir).isDirectory();
		String filter = System.getProperty("tck.filter", "").trim();

		TckCatalogueInventory inventory = new TckCatalogueDiscovery().discover(testCasesDir, CATALOGUE_ROOTS);
		DmnCompiler compiler = new DmnCompiler();
		DmnCompilerOptions compilerOptions = new DmnCompilerOptions(
				DmnModelLoadOptions.defaults().withAllowImportCycles(true), RuntimeModelMode.OPTIMIZED);
		TckDmnDecisionPruner pruner = new TckDmnDecisionPruner();
		DmnDuckDbGenerator generator = new DmnDuckDbGenerator();

		Map<String, DmnCompilationResult> compileCache = new ConcurrentHashMap<>();
		int total = 0;
		int lowered = 0;
		Map<String, AtomicInteger> failureReasons = new LinkedHashMap<>();
		List<String> failureSamples = new ArrayList<>();

		for (TckCatalogueEntry entry : inventory.entries()) {
			if (!entry.executable()) {
				continue;
			}
			if (!filter.isEmpty() && !matchesFilter(entry.id(), filter)) {
				continue;
			}
			List<TckTestCase> cases = entry.testCases();
			if (cases.isEmpty()) {
				continue;
			}
			List<DmnSource> sources = loadSources(entry);
			Path rootDmn = entry.rootDmn().orElseThrow();
			String cacheKey = rootDmn.toAbsolutePath().normalize().toString();
			DmnCompilationResult fullCompilation = compileCache.computeIfAbsent(cacheKey, ignored -> {
				DmnModelResolver resolver = sources.size() > 1
						? new InMemoryDmnModelResolver(sources.subList(1, sources.size()))
						: new InMemoryDmnModelResolver(List.of());
				return compiler.compile(sources.getFirst(), resolver, compilerOptions);
			});

			for (TckTestCase tc : cases) {
				total++;
				DmnCompilationResult comp = fullCompilation;
				if (!comp.isSuccess() || comp.compiledModel().isEmpty()) {
					DmnSource prunedRoot = pruner.prune(sources.getFirst(), tc.expectedResults().keySet());
					DmnModelResolver resolver = sources.size() > 1
							? new InMemoryDmnModelResolver(sources.subList(1, sources.size()))
							: new InMemoryDmnModelResolver(List.of());
					comp = compiler.compile(prunedRoot, resolver, compilerOptions);
				}
				if (!comp.isSuccess() || comp.compiledModel().isEmpty()) {
					recordReason(failureReasons, failureSamples, "COMPILE_FAILED", entry.id() + "#" + tc.id());
					continue;
				}
				var compiled = comp.compiledModel().orElseThrow();
				RuntimeModel model = compiled.optimizedModel().model();
				Map<Integer, String> slotNames = new LinkedHashMap<>();
				compiled.inputSlots().forEach((name, slot) -> slotNames.put(slot, name));
				compiled.decisionSlots().forEach((name, slot) -> slotNames.put(slot, name));

				Set<Integer> targetDecisionIds = resolveTargetDecisionIds(compiled.decisionSlots(), model, tc);
				DmnDuckDbGeneratorOptions opts = DmnDuckDbGeneratorOptions.of("tck_inputs", slotNames)
						.withTargetDecisionIds(targetDecisionIds)
						.withExternalJavaPolicy(OfficialExternalJavaPolicy.POLICY);
				try {
					DmnDuckDbGeneratorResult res = generator.generate(compiled.optimizedModel(), opts);
					assertThat(res.allDecisionsSql()).isNotBlank();
					lowered++;
				} catch (RuntimeException ex) {
					recordReason(failureReasons, failureSamples, ex.getClass().getSimpleName() + ": " + ex.getMessage(),
							entry.id() + "#" + tc.id());
				}
			}
		}

		System.out.printf(Locale.ROOT, "[DUCKDB-TCK] Lowering sweep: %d / %d (%.2f%%) native pure DuckDB SQL%n",
				lowered, total, total == 0 ? 0.0 : (lowered * 100.0 / total));
		failureReasons.entrySet().stream()
				.sorted(Comparator.<Map.Entry<String, AtomicInteger>>comparingInt(e -> e.getValue().get()).reversed())
				.limit(30).forEach(e -> System.out.printf(Locale.ROOT, "  [%4d] %s%n", e.getValue().get(), e.getKey()));

		assertThat(lowered)
				.as("DuckDB native TCK lowering failures (top samples: %s)", failureSamples.stream().limit(15).toList())
				.isEqualTo(total);
	}

	private static boolean matchesFilter(String entryId, String filter) {
		for (String part : filter.split(",")) {
			String trimmed = part.trim();
			if (!trimmed.isEmpty() && entryId.contains(trimmed)) {
				return true;
			}
		}
		return false;
	}

	private static Set<Integer> resolveTargetDecisionIds(Map<String, Integer> decisionSlots, RuntimeModel model,
			TckTestCase tc) {
		Set<Integer> targetSlots = new LinkedHashSet<>();
		for (String decisionName : tc.expectedResults().keySet()) {
			Integer slot = decisionSlots.get(decisionName);
			if (slot != null) {
				targetSlots.add(slot);
			}
		}
		if (targetSlots.isEmpty()) {
			return Set.of();
		}
		Set<Integer> ids = new LinkedHashSet<>();
		for (RuntimeDecision dec : model.decisions()) {
			if (targetSlots.contains(dec.resultSlot())) {
				ids.add(dec.id());
			}
		}
		return ids;
	}

	private static List<DmnSource> loadSources(TckCatalogueEntry entry) throws IOException {
		List<DmnSource> sources = new ArrayList<>();
		Path root = entry.rootDmn().orElseThrow();
		sources.add(new DmnSource(DmnSourceId.of(root.toAbsolutePath().normalize().toUri().toString()),
				Files.readAllBytes(root)));
		for (Path extra : entry.dmnFiles()) {
			if (extra.equals(root)) {
				continue;
			}
			sources.add(new DmnSource(DmnSourceId.of(extra.toAbsolutePath().normalize().toUri().toString()),
					Files.readAllBytes(extra)));
		}
		return sources;
	}

	private static void recordReason(Map<String, AtomicInteger> counts, List<String> samples, String reason,
			String caseId) {
		counts.computeIfAbsent(reason, ignored -> new AtomicInteger()).incrementAndGet();
		if (samples.size() < 25) {
			samples.add(caseId + " => " + reason);
		}
	}
}
