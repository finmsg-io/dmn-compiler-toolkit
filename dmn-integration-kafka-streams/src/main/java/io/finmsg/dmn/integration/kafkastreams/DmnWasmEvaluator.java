package io.finmsg.dmn.integration.kafkastreams;

import com.dylibso.chicory.runtime.ExportFunction;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;

/**
 * Sandboxed, OS-independent embedded WebAssembly DMN evaluator for Apache Kafka
 * Streams 4.x backed by pure-Java Chicory ({@code com.dylibso.chicory:runtime},
 * declared {@code provided}) executing {@code .wasm} binaries produced by
 * {@code dmn-generator-rust --target wasm} (ADR-0023).
 *
 * <p>
 * Each Kafka Streams task thread lazily receives its own isolated linear-memory
 * WASM {@link Instance} via {@link ThreadLocal}, providing lock-free
 * concurrency, zero JNI/native libraries, and zero JVM classloader leaks on
 * hot-reload (pair with {@link DmnReloadableEvaluator}).
 */
public final class DmnWasmEvaluator {

	private final WasmModule module;
	private final ThreadLocal<WasmHandle> threadHandle;
	private final String targetDecisionName;
	private final String modelDigest;
	private final String modelVersion;

	private DmnWasmEvaluator(WasmModule module, String targetDecisionName, String modelDigest, String modelVersion) {
		this.module = Objects.requireNonNull(module, "module");
		this.targetDecisionName = Objects.requireNonNull(targetDecisionName, "targetDecisionName");
		this.modelDigest = Objects.requireNonNull(modelDigest, "modelDigest");
		this.modelVersion = Objects.requireNonNull(modelVersion, "modelVersion");
		this.threadHandle = ThreadLocal.withInitial(() -> new WasmHandle(this.module));
	}

	/**
	 * Loads a {@code .wasm} binary from raw bytes (e.g., from a compacted Kafka
	 * policy topic or classpath resource).
	 */
	public static DmnWasmEvaluator fromWasmBytes(byte[] wasmBytes, String targetDecisionName, String modelDigest,
			String modelVersion) {
		Objects.requireNonNull(wasmBytes, "wasmBytes");
		if (wasmBytes.length == 0) {
			throw new IllegalArgumentException("wasmBytes must not be empty");
		}
		WasmModule parsed = Parser.parse(wasmBytes);
		String digest = (modelDigest == null || modelDigest.isBlank()) ? sha256(wasmBytes) : modelDigest;
		return new DmnWasmEvaluator(parsed, targetDecisionName, digest, modelVersion);
	}

	/**
	 * Loads a {@code .wasm} binary from disk.
	 */
	public static DmnWasmEvaluator fromWasmPath(Path wasmPath, String targetDecisionName, String modelDigest,
			String modelVersion) throws IOException {
		return fromWasmBytes(Files.readAllBytes(wasmPath), targetDecisionName, modelDigest, modelVersion);
	}

	/**
	 * Evaluates exact FEEL input bindings inside the sandboxed WASM linear memory.
	 */
	public Object evaluateRaw(Map<String, Object> inputs) {
		String jsonIn = DmnLosslessJsonCodec.encode(inputs);
		byte[] inBytes = jsonIn.getBytes(StandardCharsets.UTF_8);

		WasmHandle handle = threadHandle.get();
		int inPtr = (int) handle.alloc.apply(inBytes.length)[0];
		int outPtr = 0;
		int outLen = 0;
		try {
			handle.memory.write(inPtr, inBytes);
			long packed = handle.evalJson.apply(inPtr, inBytes.length)[0];
			outPtr = (int) (packed >>> 32);
			outLen = (int) (packed & 0xFFFF_FFFFL);
			byte[] outBytes = handle.memory.readBytes(outPtr, outLen);
			String jsonOut = new String(outBytes, StandardCharsets.UTF_8);
			return unwrapWasmResponse(jsonOut, targetDecisionName);
		} finally {
			handle.dealloc.apply(inPtr, inBytes.length);
			if (outPtr != 0 && outLen > 0) {
				handle.dealloc.apply(outPtr, outLen);
			}
		}
	}

	/**
	 * Exposes this WASM evaluator as a standard {@link DmnKafkaStreamsEvaluator}
	 * compatible with {@link DmnKafkaStreamsTopology} and
	 * {@link DmnReloadableEvaluator}.
	 */
	public DmnKafkaStreamsEvaluator toEvaluator() {
		return DmnKafkaStreamsEvaluator.forFunction(targetDecisionName, modelDigest, modelVersion, this::evaluateRaw);
	}

	static Object unwrapWasmResponse(String jsonOut, String targetDecisionName) {
		Map<String, Object> resp = DmnLosslessJsonCodec.decodeObject(jsonOut);
		if (!Boolean.TRUE.equals(resp.get("ok"))) {
			throw new IllegalStateException("WASM DMN evaluation error: " + resp.get("error"));
		}
		Object outputsObj = resp.get("outputs");
		if ("*".equals(targetDecisionName)) {
			return outputsObj;
		}
		if (outputsObj instanceof Map<?, ?> outputsMap) {
			if (!outputsMap.containsKey(targetDecisionName)) {
				throw new IllegalArgumentException(
						"Decision '" + targetDecisionName + "' not found in WASM outputs: " + outputsMap.keySet());
			}
			return outputsMap.get(targetDecisionName);
		}
		return outputsObj;
	}

	private static String sha256(byte[] bytes) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			return "sha256:" + HexFormat.of().formatHex(md.digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static final class WasmHandle {
		final Memory memory;
		final ExportFunction alloc;
		final ExportFunction dealloc;
		final ExportFunction evalJson;

		WasmHandle(WasmModule module) {
			Instance instance = Instance.builder(module).build();
			this.memory = instance.memory();
			this.alloc = instance.export("dmn_alloc");
			this.dealloc = instance.export("dmn_dealloc");
			this.evalJson = instance.export("dmn_eval_json");
		}
	}
}
