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
import io.finmsg.dmn.integration.kafkastreams.DmnKafkaStreamsEvaluator;
import io.finmsg.dmn.integration.kafkastreams.DmnKafkaStreamsTopology;
import io.finmsg.dmn.integration.kafkastreams.DmnLosslessJsonCodec;
import io.finmsg.dmn.integration.kafkastreams.DmnLosslessJsonSerde;
import io.finmsg.dmn.integration.kafkastreams.DmnOutcomeEnvelope;
import io.finmsg.dmn.integration.kafkastreams.DmnOutcomeHeaders;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Executes the full official OMG DMN TCK suite (3,439 CL2/CL3 cases) through
 * Apache Kafka Streams 4.x ({@link DmnKafkaStreamsTopology},
 * {@link DmnKafkaStreamsEvaluator}, {@link DmnLosslessJsonSerde}, and
 * {@link TopologyTestDriver}).
 *
 * <p>
 * Run via:
 * {@code mvn -Ptck,tck-kafka -pl dmn-tck-runner -am test -Dtest=KafkaStreamsTckExecutionTest}
 */
class KafkaStreamsTckExecutionTest {

	private static final List<String> CATALOGUE_ROOTS = List.of("compliance-level-2", "compliance-level-3");
	private static final String IN_TOPIC = "tck.in";
	private static final String OUT_TOPIC = "tck.out";

	@Test
	void verifyOfficialOmgTckConformanceOverKafkaStreams4() throws Exception {
		String backend = System.getProperty("tck.backend", "all").trim().toLowerCase(Locale.ROOT);
		Assumptions.assumeTrue("kafka".equals(backend) || "all".equals(backend),
				"Skipping Kafka Streams TCK (tck.backend=" + backend + ")");

		Path testCasesDir = Path.of("src/test/resources/tck-official/TestCases");
		assertThat(testCasesDir).isDirectory();
		String filter = System.getProperty("tck.filter", "").trim();

		TckCatalogueInventory inventory = new TckCatalogueDiscovery().discover(testCasesDir, CATALOGUE_ROOTS);
		DmnToolkitTckEngine tckEngine = new DmnToolkitTckEngine(OfficialExternalJavaPolicy.POLICY);
		DmnCompiler compiler = new DmnCompiler();
		DmnCompilerOptions compilerOptions = new DmnCompilerOptions(
				DmnModelLoadOptions.defaults().withAllowImportCycles(true), RuntimeModelMode.OPTIMIZED);
		TckDmnDecisionPruner pruner = new TckDmnDecisionPruner();
		Serde<DmnOutcomeEnvelope> outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();

		Map<String, DmnCompilationResult> compileCache = new ConcurrentHashMap<>();
		int total = 0;
		int passed = 0;
		int modelIndex = 0;
		List<String> failures = new ArrayList<>();

		for (TckCatalogueEntry entry : inventory.entries()) {
			if (!entry.executable()) {
				continue;
			}
			if (!filter.isEmpty() && !entry.id().contains(filter)) {
				continue;
			}
			List<TckTestCase> cases = entry.testCases();
			if (cases.isEmpty()) {
				continue;
			}
			modelIndex++;
			List<DmnSource> sources = loadSources(entry);
			Path rootDmn = entry.rootDmn().orElseThrow();
			String cacheKey = rootDmn.toAbsolutePath().normalize().toString();
			DmnCompilationResult fullCompilation = compileCache.computeIfAbsent(cacheKey, ignored -> {
				DmnModelResolver resolver = sources.size() > 1
						? new InMemoryDmnModelResolver(sources.subList(1, sources.size()))
						: new InMemoryDmnModelResolver(List.of());
				return compiler.compile(sources.getFirst(), resolver, compilerOptions);
			});

			AtomicReference<TckTestCase> currentCase = new AtomicReference<>();
			AtomicReference<DmnCompilationResult> currentCompilation = new AtomicReference<>();

			DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forFunction(entry.id(), "sha256:tck-kafka",
					"1.6.0", decodedInputs -> {
						TckTestCase tc = currentCase.get();
						TckTestCase roundTripped = rebuildCaseWithDecodedInputs(tc, decodedInputs);
						return tckEngine.execute(currentCompilation.get(), roundTripped).decisionValues();
					});

			StreamsBuilder builder = new StreamsBuilder();
			DmnKafkaStreamsTopology
					.enrichJson(builder.stream(IN_TOPIC, Consumed.with(Serdes.String(), Serdes.String())), evaluator)
					.to(OUT_TOPIC, Produced.with(Serdes.String(), outcomeSerde));

			Properties props = new Properties();
			props.put(StreamsConfig.APPLICATION_ID_CONFIG, "dmn-tck-ks-" + modelIndex);
			props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");

			try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
				TestInputTopic<String, String> in = driver.createInputTopic(IN_TOPIC, Serdes.String().serializer(),
						Serdes.String().serializer());
				TestOutputTopic<String, DmnOutcomeEnvelope> out = driver.createOutputTopic(OUT_TOPIC,
						Serdes.String().deserializer(), outcomeSerde.deserializer());

				for (TckTestCase tc : cases) {
					total++;
					String testName = entry.id() + "#" + tc.id();
					DmnCompilationResult compilation = fullCompilation;
					if (!compilation.isSuccess()) {
						DmnSource prunedRoot = pruner.prune(sources.getFirst(), tc.expectedResults().keySet());
						DmnModelResolver resolver = sources.size() > 1
								? new InMemoryDmnModelResolver(sources.subList(1, sources.size()))
								: new InMemoryDmnModelResolver(List.of());
						compilation = compiler.compile(prunedRoot, resolver, compilerOptions);
					}
					if (!compilation.isSuccess()) {
						failures.add(testName + " -> compilation failed: " + compilation.diagnostics());
						continue;
					}

					currentCase.set(tc);
					currentCompilation.set(compilation);

					try {
						Map<String, Object> rawInputs = encodeInputsMap(tc);
						String jsonPayload = DmnLosslessJsonCodec.encode(rawInputs);
						in.pipeInput(tc.id(), jsonPayload);

						TestRecord<String, DmnOutcomeEnvelope> rec = out.readRecord();
						assertThat(rec.value()).as(testName).isNotNull();
						assertThat(rec.value().isOk()).as(testName + " error=" + rec.value().error()).isTrue();
						assertThat(DmnOutcomeHeaders.readHeader(rec.headers(), DmnOutcomeHeaders.CONTRACT_VERSION))
								.isEqualTo("dmn.outcome/1");
						assertThat(DmnOutcomeHeaders.readHeader(rec.headers(), DmnOutcomeHeaders.OUTCOME_STATUS))
								.isEqualTo("OK");

						@SuppressWarnings("unchecked")
						Map<String, Object> actual = (Map<String, Object>) rec.value().result();
						OfficialTckSuiteTest.assertExpected(testName, tc, actual, "Kafka Streams 4.x");
						passed++;
					} catch (Throwable ex) {
						failures.add(testName + " -> " + ex.getMessage());
					}
				}
			}
		}

		System.out.printf(
				"========================================================================%n"
						+ " KAFKA STREAMS 4.x TCK SUMMARY: PASSED %d / %d (%.2f%%) | FAILED %d%n"
						+ "========================================================================%n",
				passed, total, total == 0 ? 100.0 : (100.0 * passed / total), failures.size());
		if (!failures.isEmpty()) {
			failures.stream().limit(20).forEach(f -> System.err.println("  [FAIL] " + f));
		}
		assertThat(failures).isEmpty();
		if (filter.isEmpty()) {
			assertThat(total).isEqualTo(3439);
		}
	}

	private static Map<String, Object> encodeInputsMap(TckTestCase tc) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (TckTestCase.NamespacedInput ni : tc.namespacedInputs()) {
			String key = ni.namespace().isPresent() ? ni.namespace().get() + "#" + ni.name() : ni.name();
			map.put(key, ni.value().runtimeValue());
		}
		return map;
	}

	private static TckTestCase rebuildCaseWithDecodedInputs(TckTestCase orig, Map<String, Object> decoded) {
		Map<String, TckValue> rebuiltInputs = new LinkedHashMap<>();
		Map<String, String> rebuiltNamespaces = new LinkedHashMap<>();
		List<TckTestCase.NamespacedInput> rebuiltList = new ArrayList<>(orig.namespacedInputs().size());
		for (TckTestCase.NamespacedInput ni : orig.namespacedInputs()) {
			String key = ni.namespace().isPresent() ? ni.namespace().get() + "#" + ni.name() : ni.name();
			Object val = decoded.containsKey(key) ? decoded.get(key) : ni.value().runtimeValue();
			TckValue wrapped = val == null ? TckValue.nullValue() : new TckValue(ni.value().kind(), val);
			rebuiltList.add(new TckTestCase.NamespacedInput(ni.name(), ni.namespace(), wrapped));
			if (ni.namespace().isEmpty()) {
				rebuiltInputs.put(ni.name(), wrapped);
			} else {
				rebuiltInputs.putIfAbsent(ni.name(), wrapped);
				rebuiltNamespaces.putIfAbsent(ni.name(), ni.namespace().get());
			}
		}
		return new TckTestCase(orig.id(), orig.name(), rebuiltInputs, orig.expectedResults(),
				orig.expectedErrorResults(), orig.invocableName(), orig.type(), rebuiltNamespaces, rebuiltList);
	}

	private static List<DmnSource> loadSources(TckCatalogueEntry entry) throws IOException {
		List<DmnSource> sources = new ArrayList<>();
		Path rootDmn = entry.rootDmn().orElseThrow();
		sources.add(new DmnSource(DmnSourceId.of(rootDmn.toAbsolutePath().normalize().toUri().toString()),
				Files.readAllBytes(rootDmn)));
		for (Path p : entry.dmnFiles()) {
			if (!p.equals(rootDmn)) {
				sources.add(new DmnSource(DmnSourceId.of(p.toAbsolutePath().normalize().toUri().toString()),
						Files.readAllBytes(p)));
			}
		}
		return sources;
	}
}
