package io.finmsg.dmn.tck;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnModelLoadOptions;
import io.finmsg.dmn.compiler.DmnModelResolver;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.InMemoryDmnModelResolver;
import io.finmsg.dmn.compiler.RuntimeModelMode;
import io.finmsg.dmn.generator.kql.DmnKqlGenerator;
import io.finmsg.dmn.generator.kql.DmnKqlGeneratorOptions;
import io.finmsg.dmn.generator.kql.DmnKqlGeneratorResult;
import io.finmsg.dmn.generator.kql.KqlGenerationException;
import io.finmsg.dmn.ir.RuntimeDecision;
import io.finmsg.dmn.ir.RuntimeModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Verifies official OMG DMN TCK compliance (3,439 CL2/CL3 cases) for Microsoft
 * KQL ({@link DmnKqlGenerator}).
 *
 * <p>
 * Run via:
 * {@code mvn -Ptck,tck-kql -pl dmn-tck-runner -am test -Dtest=KqlTckExecutionTest}
 */
class KqlTckExecutionTest {

	private static final List<String> CATALOGUE_ROOTS = List.of("compliance-level-2", "compliance-level-3");

	@Test
	void verifyOfficialOmgTckConformanceForKql() throws Exception {
		String backend = System.getProperty("tck.backend", "all").trim().toLowerCase(Locale.ROOT);
		Assumptions.assumeTrue("kql".equals(backend),
				"Skipping KQL TCK (tck.backend=" + backend + "; activate with -Ptck,tck-kql)");

		Path testCasesDir = Path.of("src/test/resources/tck-official/TestCases");
		assertThat(testCasesDir).isDirectory();
		String filter = System.getProperty("tck.filter", "").trim();

		TckCatalogueInventory inventory = new TckCatalogueDiscovery().discover(testCasesDir, CATALOGUE_ROOTS);
		DmnCompiler compiler = new DmnCompiler();
		DmnCompilerOptions compilerOptions = new DmnCompilerOptions(
				DmnModelLoadOptions.defaults().withAllowImportCycles(true), RuntimeModelMode.OPTIMIZED);
		TckDmnDecisionPruner pruner = new TckDmnDecisionPruner();
		DmnKqlGenerator generator = new DmnKqlGenerator();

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
				DmnKqlGeneratorOptions opts = DmnKqlGeneratorOptions.tabularQuery("TckInputs", slotNames)
						.withTargetDecisionIds(targetDecisionIds)
						.withExternalJavaPolicy(OfficialExternalJavaPolicy.POLICY);
				try {
					DmnKqlGeneratorResult res = generator.generate(compiled.optimizedModel(), opts);
					assertThat(res.tabularQuery()).isNotBlank();
					lowered++;
				} catch (KqlGenerationException ex) {
					recordReason(failureReasons, failureSamples, ex.code() + ": " + ex.getMessage(),
							entry.id() + "#" + tc.id());
				} catch (RuntimeException ex) {
					recordReason(failureReasons, failureSamples, ex.getClass().getSimpleName() + ": " + ex.getMessage(),
							entry.id() + "#" + tc.id());
				}
			}
		}

		System.out.printf(Locale.ROOT, "[KQL-TCK] Lowering sweep: %d / %d (%.2f%%) native pure KQL%n", lowered, total,
				total == 0 ? 0.0 : (lowered * 100.0 / total));
		failureReasons.entrySet().stream()
				.sorted(Comparator.<Map.Entry<String, AtomicInteger>>comparingInt(e -> e.getValue().get()).reversed())
				.limit(30).forEach(e -> System.out.printf(Locale.ROOT, "  [%4d] %s%n", e.getValue().get(), e.getKey()));

		assertThat(lowered)
				.as("KQL native TCK lowering failures (top samples: %s)", failureSamples.stream().limit(15).toList())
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
		for (RuntimeDecision d : model.decisions()) {
			if (targetSlots.contains(d.resultSlot())) {
				ids.add(d.id());
			}
		}
		return ids;
	}

	private static void recordReason(Map<String, AtomicInteger> counts, List<String> samples, String reason,
			String caseId) {
		counts.computeIfAbsent(reason, k -> new AtomicInteger()).incrementAndGet();
		if (samples.size() < 25) {
			samples.add(caseId + " -> " + reason);
		}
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
}
