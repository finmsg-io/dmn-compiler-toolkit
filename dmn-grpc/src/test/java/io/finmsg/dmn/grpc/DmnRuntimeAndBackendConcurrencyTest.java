package io.finmsg.dmn.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.dmnir.DmnIrRuntimeAdapter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.generator.java.DmnJavaGenerator;
import io.finmsg.dmn.generator.java.DmnJavaGeneratorOptions;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.optimizer.DmnOptimizer;
import io.finmsg.dmn.runtime.DmnEvaluationResult;
import io.finmsg.dmn.runtime.DmnRuntime;
import io.finmsg.dmn.runtime.ExternalJavaDeniedException;
import io.finmsg.dmn.runtime.ExternalJavaPolicy;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.io.File;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/**
 * Multi-threaded concurrency and policy-isolation stress verification
 * ({@code R14-06} / {@code FOLLOW-UP}) across:
 * <ol>
 * <li>{@link DmnRuntime} interpreter sharing one compiled
 * {@link RuntimeOptimizedModel}</li>
 * <li>Generated Java ({@code dmn-generator-java}) engine instance</li>
 * <li>Portable DMNIR Java ({@code dmnir -> java}) engine instance</li>
 * <li>Live in-process gRPC service handler ({@code dmn-grpc})</li>
 * <li>Concurrent distinct {@link ExternalJavaPolicy} isolation</li>
 * </ol>
 */
class DmnRuntimeAndBackendConcurrencyTest {

	private static final int THREADS = 16;
	private static final int ITERATIONS_PER_THREAD = 250;

	private static final String CONCURRENCY_DSL = """
			model ConcurrencyCheck
			namespace "urn:r14:concurrency"

			type tOrder {
			  Amount: number
			  Tier: string
			}

			input Order: tOrder
			input Factor: number

			decision DiscountRate: number
			  requires Order
			  table FIRST {
			    when Order.Tier: string | Order.Amount: number => DiscountRate: number
			    | "GOLD" | >= 1000 => 0.20
			    | "GOLD" | < 1000 => 0.10
			    | "SILVER" | >= 500 => 0.05
			    | - | - => 0.00
			  }

			decision NetTotal: number
			  requires Order, Factor, DiscountRate
			  = Order.Amount * Factor * (1 - DiscountRate)
			""";

	private static final String EXTERNAL_JAVA_DMN = """
			<definitions xmlns="https://www.omg.org/spec/DMN/20230324/MODEL/" id="ext" name="ext" namespace="urn:r14:ext-policy">
			  <inputData id="x" name="X"><variable name="X" typeRef="number"/></inputData>
			  <decision id="d_out" name="Out">
			    <variable name="Out" typeRef="number"/>
			    <informationRequirement><requiredInput href="#x"/></informationRequirement>
			    <literalExpression><text>(function(a) external {java:{class:"java.lang.Math",method signature:"abs(int)"}})(X)</text></literalExpression>
			  </decision>
			</definitions>
			""";

	@Test
	@SuppressWarnings("unchecked")
	void sharedCompiledModelsHaveZeroCrossRequestStateLeakageAcrossAllFourBackends() throws Exception {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:/concurrency.decision"),
				CONCURRENCY_DSL.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = new DmnCompiler().compile(src,
				req -> io.finmsg.dmn.compiler.DmnResolutionResult.missing(req), DmnCompilerOptions.optimized());
		assertThat(compiled.isSuccess()).as(compiled.diagnostics().toString()).isTrue();
		RuntimeOptimizedModel optimizedModel = compiled.optimizedRuntimeModel().orElseThrow();
		RuntimeModel runtimeModel = optimizedModel.model();
		int orderSlot = runtimeModel.inputs().get(0).valueSlot();
		int factorSlot = runtimeModel.inputs().get(1).valueSlot();
		int netTotalSlot = runtimeModel.decisions().getLast().resultSlot();

		// 1. Interpreter (shared DmnRuntime + shared RuntimeModel)
		DmnRuntime interpreter = new DmnRuntime();

		// 2. Direct Generated Java engine
		String pkg = "io.finmsg.dmn.grpc.concurrency";
		var directGen = new DmnJavaGenerator().generate(optimizedModel,
				DmnJavaGeneratorOptions.of(pkg, "DirectConcEngine"));

		// 3. Portable DMNIR -> Java engine
		DmnIrArtifactReader.VerifiedArtifact verified = new DmnIrScalarProducer().produce(src,
				req -> io.finmsg.dmn.compiler.DmnResolutionResult.missing(req));
		var adapted = new DmnIrRuntimeAdapter().adapt(verified);
		RuntimeModel adaptedRuntime = new DmnOptimizer().optimize(adapted.runtimeModel());
		var portableGen = new DmnJavaGenerator().generate(
				new RuntimeOptimizedModel(adaptedRuntime, List.of(), List.of(), List.of()),
				DmnJavaGeneratorOptions.of(pkg, "PortableConcEngine"));

		// 4. gRPC handler wrapping DirectConcEngine
		var grpcGen = new DmnGrpcGenerator().generate(compiled, pkg + ".DirectConcEngine",
				DmnGrpcGeneratorOptions.of(pkg, "ConcGrpcService"));

		ClassLoader cl = compileAll(Map.of(pkg + ".DirectConcEngine", directGen.mainSource(),
				pkg + ".PortableConcEngine", portableGen.mainSource(), pkg + ".ConcGrpcService", grpcGen.mainSource()));

		int directSlotCount = runtimeModel.valueSlotCount();
		int portableSlotCount = adaptedRuntime.valueSlotCount();
		int portableOrderSlot = adapted.inputs().values().stream().filter(b -> "Order".equals(b.elementName()))
				.findFirst().orElseThrow().slot();
		int portableFactorSlot = adapted.inputs().values().stream().filter(b -> "Factor".equals(b.elementName()))
				.findFirst().orElseThrow().slot();
		int portableNetTotalSlot = adapted.decisions().values().stream().filter(b -> "NetTotal".equals(b.elementName()))
				.findFirst().orElseThrow().slot();

		Object directEngine = cl.loadClass(pkg + ".DirectConcEngine").getDeclaredConstructor().newInstance();
		Method directEval = directEngine.getClass().getMethod("evaluate", Object[].class);

		Object portableEngine = cl.loadClass(pkg + ".PortableConcEngine").getDeclaredConstructor().newInstance();
		Method portableEval = portableEngine.getClass().getMethod("evaluate", Object[].class);

		var grpcService = (DmnEvaluationServiceGrpc.DmnEvaluationServiceImplBase) cl.loadClass(pkg + ".ConcGrpcService")
				.getDeclaredConstructor().newInstance();
		String serverName = InProcessServerBuilder.generateName();
		Server server = InProcessServerBuilder.forName(serverName).addService(grpcService).build().start();
		var channel = InProcessChannelBuilder.forName(serverName).build();
		var stub = DmnEvaluationServiceGrpc.newBlockingStub(channel);

		ExecutorService pool = Executors.newFixedThreadPool(THREADS);
		try {
			List<Callable<Integer>> tasks = new ArrayList<>();
			for (int t = 0; t < THREADS; t++) {
				final int threadId = t;
				tasks.add(() -> {
					int checked = 0;
					for (int i = 0; i < ITERATIONS_PER_THREAD; i++) {
						int seed = threadId * 1000 + i;
						String tier = switch (seed % 3) {
							case 0 -> "GOLD";
							case 1 -> "SILVER";
							default -> "BRONZE";
						};
						BigDecimal amount = BigDecimal.valueOf(400 + (seed % 1200));
						BigDecimal factor = BigDecimal.valueOf(1 + (seed % 5));
						BigDecimal expectedRate = expectedDiscount(tier, amount);
						BigDecimal expectedNet = amount.multiply(factor)
								.multiply(BigDecimal.ONE.subtract(expectedRate));

						Map<String, Object> inputs = Map.of("Order", Map.of("Amount", amount, "Tier", tier), "Factor",
								factor);

						// 1. Interpreter
						DmnEvaluationResult interpRes = interpreter.evaluate(runtimeModel,
								Map.of(orderSlot, inputs.get("Order"), factorSlot, factor));
						assertBigDecimalEq((BigDecimal) interpRes.value(netTotalSlot), expectedNet);

						// 2. Direct generated Java
						Object[] directSlots = new Object[directSlotCount];
						directSlots[orderSlot] = inputs.get("Order");
						directSlots[factorSlot] = factor;
						Object[] directOut = (Object[]) directEval.invoke(directEngine, (Object) directSlots);
						assertBigDecimalEq((BigDecimal) directOut[netTotalSlot], expectedNet);

						// 3. Portable DMNIR Java
						Object[] portableSlots = new Object[portableSlotCount];
						portableSlots[portableOrderSlot] = inputs.get("Order");
						portableSlots[portableFactorSlot] = factor;
						Object[] portableOut = (Object[]) portableEval.invoke(portableEngine, (Object) portableSlots);
						assertBigDecimalEq((BigDecimal) portableOut[portableNetTotalSlot], expectedNet);

						// 4. gRPC handler (every 5th iteration to keep test crisp)
						if (i % 5 == 0) {
							var req = DmnEvaluationRequest.newBuilder()
									.putInputs("Order", DmnGrpcValueConverter.toProtoValue(inputs.get("Order")))
									.putInputs("Factor", DmnGrpcValueConverter.toProtoValue(factor)).build();
							var resp = stub.evaluate(req);
							BigDecimal grpcNet = (BigDecimal) DmnGrpcValueConverter
									.toJavaObject(resp.getOutputsOrThrow("NetTotal"));
							assertBigDecimalEq(grpcNet, expectedNet);
						}
						checked++;
					}
					return checked;
				});
			}

			List<Future<Integer>> futures = pool.invokeAll(tasks);
			int total = 0;
			for (Future<Integer> f : futures) {
				total += f.get();
			}
			assertThat(total).isEqualTo(THREADS * ITERATIONS_PER_THREAD);
		} finally {
			pool.shutdownNow();
			channel.shutdownNow();
			server.shutdownNow();
		}
	}

	@Test
	void concurrentEvaluationsIsolateDistinctExternalJavaPolicies() throws Exception {
		DmnSource src = new DmnSource(DmnSourceId.of("memory:/ext-policy.dmn"),
				EXTERNAL_JAVA_DMN.getBytes(StandardCharsets.UTF_8));
		DmnCompilationResult compiled = new DmnCompiler().compile(src,
				req -> io.finmsg.dmn.compiler.DmnResolutionResult.missing(req), DmnCompilerOptions.optimized());
		assertThat(compiled.isSuccess()).as(compiled.diagnostics().toString()).isTrue();
		RuntimeModel model = compiled.optimizedRuntimeModel().orElseThrow().model();
		int xSlot = model.inputs().getFirst().valueSlot();
		int outSlot = model.decisions().getFirst().resultSlot();

		DmnRuntime denyingRuntime = new DmnRuntime(ExternalJavaPolicy.denyAll());
		DmnRuntime allowingRuntime = new DmnRuntime(
				ExternalJavaPolicy.allowOnly(Set.of(new ExternalJavaPolicy.Method("java.lang.Math", "abs(int)"))));

		ExecutorService pool = Executors.newFixedThreadPool(THREADS);
		try {
			List<Callable<Integer>> tasks = new ArrayList<>();
			for (int t = 0; t < THREADS; t++) {
				final boolean allow = (t % 2 == 0);
				final int threadId = t;
				tasks.add(() -> {
					for (int i = 0; i < 100; i++) {
						BigDecimal x = BigDecimal.valueOf(-(threadId * 10 + i + 1));
						if (allow) {
							DmnEvaluationResult res = allowingRuntime.evaluate(model, Map.of(xSlot, x));
							assertBigDecimalEq((BigDecimal) res.value(outSlot), x.abs());
						} else {
							boolean denied = false;
							try {
								denyingRuntime.evaluate(model, Map.of(xSlot, x));
							} catch (ExternalJavaDeniedException expected) {
								denied = true;
							}
							assertThat(denied).as("Expected denial on denyingRuntime").isTrue();
						}
					}
					return 100;
				});
			}
			for (Future<Integer> f : pool.invokeAll(tasks)) {
				assertThat(f.get()).isEqualTo(100);
			}
		} finally {
			pool.shutdownNow();
		}
	}

	private static BigDecimal expectedDiscount(String tier, BigDecimal amount) {
		if ("GOLD".equals(tier)) {
			return amount.compareTo(BigDecimal.valueOf(1000)) >= 0 ? new BigDecimal("0.20") : new BigDecimal("0.10");
		}
		if ("SILVER".equals(tier) && amount.compareTo(BigDecimal.valueOf(500)) >= 0) {
			return new BigDecimal("0.05");
		}
		return BigDecimal.ZERO;
	}

	private static void assertBigDecimalEq(BigDecimal actual, BigDecimal expected) {
		assertThat(actual).isNotNull();
		assertThat(actual.compareTo(expected))
				.as("Expected %s but got %s", expected.toPlainString(), actual.toPlainString()).isZero();
	}

	private static ClassLoader compileAll(Map<String, String> sources) throws Exception {
		Path tempDir = Files.createTempDirectory("dmn-concurrency-test-");
		List<File> files = new ArrayList<>();
		for (var entry : sources.entrySet()) {
			Path file = tempDir.resolve(entry.getKey().replace('.', '/') + ".java");
			Files.createDirectories(file.getParent());
			Files.writeString(file, entry.getValue(), StandardCharsets.UTF_8);
			files.add(file.toFile());
		}
		JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
		try (var fm = javac.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
			var units = fm.getJavaFileObjectsFromFiles(files);
			List<String> opts = List.of("-d", tempDir.toString(), "-cp", System.getProperty("java.class.path"));
			Boolean ok = javac.getTask(null, fm, null, opts, null, units).call();
			assertThat(ok).isTrue();
		}
		return new URLClassLoader(new URL[]{tempDir.toUri().toURL()},
				DmnRuntimeAndBackendConcurrencyTest.class.getClassLoader());
	}
}
