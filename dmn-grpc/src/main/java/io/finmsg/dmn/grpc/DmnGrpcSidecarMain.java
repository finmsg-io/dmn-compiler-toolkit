package io.finmsg.dmn.grpc;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.compiler.DmnCompiledModel;
import io.finmsg.dmn.compiler.DmnCompiler;
import io.finmsg.dmn.compiler.DmnCompilerOptions;
import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.FilesystemDmnModelResolver;
import io.finmsg.dmn.compiler.dmnir.DmnIrRuntimeAdapter;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight GraalVM Native Image-ready gRPC sidecar ({@code R15-04b} /
 * {@code IDEA-021} Phase 2).
 *
 * <p>
 * Loads one or more {@code .decision}, {@code .dmn}, or portable {@code .dmnir}
 * models once at startup and serves {@link DmnEvaluationServiceGrpc} over Netty
 * HTTP/2 with default-deny {@code ExternalJavaPolicy}.
 */
public final class DmnGrpcSidecarMain {

	private DmnGrpcSidecarMain() {
	}

	public static void main(String[] args) {
		int code = run(args);
		if (code != 0) {
			System.exit(code);
		}
	}

	public static int run(String[] args) {
		String host = "127.0.0.1";
		int port = 50051;
		boolean selfTest = false;
		List<Path> modelPaths = new ArrayList<>();

		for (int i = 0; i < args.length; i++) {
			String arg = args[i];
			switch (arg) {
				case "--help", "-h" -> {
					printUsage();
					return 0;
				}
				case "--host" -> {
					if (i + 1 >= args.length) {
						System.err.println("Missing value for --host");
						return 2;
					}
					host = args[++i];
				}
				case "--port" -> {
					if (i + 1 >= args.length) {
						System.err.println("Missing value for --port");
						return 2;
					}
					port = Integer.parseInt(args[++i]);
				}
				case "--model", "-m" -> {
					if (i + 1 >= args.length) {
						System.err.println("Missing value for --model");
						return 2;
					}
					modelPaths.add(Path.of(args[++i]).toAbsolutePath().normalize());
				}
				case "--self-test" -> selfTest = true;
				default -> {
					System.err.println("Unknown option: " + arg);
					printUsage();
					return 2;
				}
			}
		}

		if (modelPaths.isEmpty()) {
			System.err.println("At least one --model <path.decision|.dmn|.dmnir> is required.");
			printUsage();
			return 2;
		}

		try {
			List<DmnCompiledModel> models = loadModels(modelPaths);
			DmnGrpcEvaluationService service = new DmnGrpcEvaluationService(models);

			if (selfTest) {
				return runSelfTest(host, service);
			}

			if (!isLoopbackHost(host)) {
				System.err.println("WARNING: Binding dmn-grpc-native to non-loopback host '" + host
						+ "' without TLS or authentication; terminate TLS and enforce auth at a proxy or mesh.");
			}
			Server server = startServer(host, port, service);
			System.out.println("READY host=" + host + " port=" + server.getPort() + " models=" + models.size());
			System.out.flush();

			Runtime.getRuntime().addShutdownHook(new Thread(() -> {
				server.shutdown();
				try {
					if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
						server.shutdownNow();
					}
				} catch (InterruptedException ignored) {
					server.shutdownNow();
					Thread.currentThread().interrupt();
				}
			}));
			server.awaitTermination();
			return 0;
		} catch (Exception ex) {
			System.err.println("dmn-grpc-native failed: " + ex.getMessage());
			return 1;
		}
	}

	static boolean isLoopbackHost(String host) {
		if (host == null || host.isBlank()) {
			return false;
		}
		String trimmed = host.trim();
		if ("localhost".equalsIgnoreCase(trimmed) || "127.0.0.1".equals(trimmed) || "::1".equals(trimmed)) {
			return true;
		}
		try {
			return InetAddress.getByName(trimmed).isLoopbackAddress();
		} catch (Exception ignored) {
			return false;
		}
	}

	static Server startServer(String host, int port, DmnGrpcEvaluationService service) throws IOException {
		return NettyServerBuilder.forAddress(new InetSocketAddress(host, port)).addService(service).build().start();
	}

	static List<DmnCompiledModel> loadModels(List<Path> paths) throws IOException {
		DmnCompiler compiler = new DmnCompiler();
		List<DmnCompiledModel> loaded = new ArrayList<>();
		for (Path path : paths) {
			if (!Files.isRegularFile(path)) {
				throw new IOException("Model file not found: " + path);
			}
			byte[] bytes = Files.readAllBytes(path);
			String fileName = path.getFileName().toString().toLowerCase();
			if (fileName.endsWith(".dmnir")) {
				loaded.add(loadFromDmnIr(bytes, path.getFileName().toString()));
			} else {
				DmnSource source = new DmnSource(DmnSourceId.of(path.toUri().toString()), bytes);
				Path parent = path.getParent();
				DmnCompilationResult result = parent != null
						? compiler.compile(source, new FilesystemDmnModelResolver(parent),
								DmnCompilerOptions.optimized())
						: compiler.compile(source);
				if (result.hasErrors() || result.compiledModel().isEmpty()) {
					throw new IllegalStateException("Failed to compile " + path + ": " + result.diagnostics());
				}
				loaded.add(result.compiledModel().get());
			}
		}
		return loaded;
	}

	private static DmnCompiledModel loadFromDmnIr(byte[] bytes, String fileName) {
		var verified = new DmnIrArtifactReader().read(bytes);
		var adapted = new DmnIrRuntimeAdapter().adapt(verified);
		var artifact = verified.artifact();
		Map<String, Integer> inputSlots = new LinkedHashMap<>();
		Map<String, io.finmsg.dmn.ir.RuntimeType> inputTypes = new LinkedHashMap<>();
		for (var binding : adapted.inputs().values()) {
			String name = !binding.variableName().isBlank() ? binding.variableName() : binding.elementName();
			inputSlots.put(name, binding.slot());
			inputTypes.put(name, binding.type());
		}
		Map<String, Integer> decisionSlots = new LinkedHashMap<>();
		Map<String, io.finmsg.dmn.ir.RuntimeType> decisionTypes = new LinkedHashMap<>();
		for (var binding : adapted.decisions().values()) {
			String name = !binding.variableName().isBlank() ? binding.variableName() : binding.elementName();
			decisionSlots.put(name, binding.slot());
			decisionTypes.put(name, binding.type());
		}
		String modelName = fileName.endsWith(".dmnir") ? fileName.substring(0, fileName.length() - 6) : fileName;
		String namespace = artifact.getModelsCount() > 0 ? artifact.getModels(0).getNamespace() : "";
		return new DmnCompiledModel(namespace, modelName,
				new RuntimeOptimizedModel(adapted.runtimeModel(), List.of(), List.of(), List.of()), inputSlots,
				decisionSlots, inputTypes, decisionTypes);
	}

	private static int runSelfTest(String host, DmnGrpcEvaluationService service) throws Exception {
		Server server = startServer(host, 0, service);
		ManagedChannel channel = NettyChannelBuilder.forAddress(host, server.getPort()).usePlaintext().build();
		try {
			DmnEvaluationServiceGrpc.DmnEvaluationServiceBlockingStub stub = DmnEvaluationServiceGrpc
					.newBlockingStub(channel);
			DmnEvaluationResponse response = stub.evaluate(DmnEvaluationRequest.newBuilder().build());
			if (!response.getErrorsList().isEmpty()) {
				System.err.println("SELF_TEST_FAILED errors=" + response.getErrorsList());
				return 1;
			}
			System.out.println("SELF_TEST_OK port=" + server.getPort() + " model=" + response.getModelName()
					+ " outputs=" + response.getOutputsCount());
			return 0;
		} finally {
			channel.shutdownNow();
			channel.awaitTermination(5, TimeUnit.SECONDS);
			server.shutdownNow();
			server.awaitTermination(5, TimeUnit.SECONDS);
		}
	}

	private static void printUsage() {
		System.out.println("""
				dmn-grpc-native — Lightweight DMN gRPC Sidecar
				Usage:
				  dmn-grpc-native --model <file.decision|.dmn|.dmnir> [--model ...] [--host 127.0.0.1] [--port 50051]
				  dmn-grpc-native --model <file> --self-test
				""");
	}
}
