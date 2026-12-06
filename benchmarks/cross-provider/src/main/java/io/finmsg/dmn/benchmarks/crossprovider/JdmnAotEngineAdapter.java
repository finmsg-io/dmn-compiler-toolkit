package io.finmsg.dmn.benchmarks.crossprovider;

import com.gs.dmn.dialect.JavaTimeDMNDialectDefinition;
import com.gs.dmn.log.NopBuildLogger;
import com.gs.dmn.runtime.ExecutionContext;
import com.gs.dmn.runtime.ExecutionContextBuilder;
import com.gs.dmn.serialization.DefaultTypeDeserializationConfigurer;
import com.gs.dmn.transformation.DMNToNativeTransformer;
import com.gs.dmn.transformation.InputParameters;
import com.gs.dmn.transformation.NopDMNTransformer;
import com.gs.dmn.transformation.lazy.NopLazyEvaluationDetector;
import com.gs.dmn.transformation.template.TreeTemplateProvider;
import com.gs.dmn.validation.NopDMNValidator;
import io.finmsg.dmn.benchmark.parity.CrossProviderWorkload;
import io.finmsg.dmn.benchmark.parity.DmnBenchmarkEngine;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Goldman Sachs jDMN 10.2.0 AOT-compiled Java adapter for R14-02
 * apples-to-apples compiler comparison against {@code toolkit-generated-java}.
 */
public final class JdmnAotEngineAdapter implements DmnBenchmarkEngine {

	@Override
	public String engineId() {
		return "goldmansachs-jdmn-aot-10.2.0";
	}

	@Override
	public Category category() {
		return Category.COMPILER;
	}

	@Override
	public PreparedWorkload prepare(CrossProviderWorkload workload) throws Exception {
		Path workDir = Files.createTempDirectory("jdmn-aot-" + workload.id() + "-");
		Path inputDir = workDir.resolve("input");
		Path srcDir = workDir.resolve("src");
		Path classesDir = workDir.resolve("classes");
		Files.createDirectories(inputDir);
		Files.createDirectories(srcDir);
		Files.createDirectories(classesDir);

		Path dmnFile = inputDir.resolve(workload.id() + ".dmn");
		try (InputStream is = getClass().getClassLoader().getResourceAsStream(workload.resourcePath())) {
			if (is == null) {
				throw new IllegalArgumentException("Missing resource: " + workload.resourcePath());
			}
			Files.write(dmnFile, is.readAllBytes());
		}

		String pkg = "jdmn.gen." + workload.id().replace('-', '_');
		InputParameters params = new InputParameters(Map.of("javaRootPackage", pkg));
		JavaTimeDMNDialectDefinition dialect = new JavaTimeDMNDialectDefinition();
		DMNToNativeTransformer transformer = dialect.createDMNToNativeTransformer(
				new NopDMNValidator(),
				new NopDMNTransformer<>(),
				new TreeTemplateProvider(),
				new NopLazyEvaluationDetector(),
				new DefaultTypeDeserializationConfigurer(),
				params,
				new NopBuildLogger());

		try {
			transformer.transform(dmnFile.toFile(), srcDir.toFile());
		} catch (RuntimeException e) {
			throw new UnsupportedWorkloadException("jDMN AOT codegen failed: " + e.getMessage());
		}

		List<Path> javaFiles;
		try (Stream<Path> walk = Files.walk(srcDir)) {
			javaFiles = walk.filter(p -> p.toString().endsWith(".java")).toList();
		}
		if (javaFiles.isEmpty()) {
			throw new UnsupportedWorkloadException("jDMN AOT produced no Java sources for " + workload.id());
		}

		JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
		try (StandardJavaFileManager fm = javac.getStandardFileManager(null, null, null)) {
			var units = fm.getJavaFileObjectsFromPaths(javaFiles);
			List<String> opts = List.of("-d", classesDir.toString(), "-classpath", System.getProperty("java.class.path"));
			Boolean ok = javac.getTask(null, fm, null, opts, null, units).call();
			if (!Boolean.TRUE.equals(ok)) {
				throw new UnsupportedWorkloadException("jDMN AOT javac compilation failed for " + workload.id());
			}
		}

		String expectedSimpleName = toPascalCase(workload.targetDecision());
		URLClassLoader loader = new URLClassLoader(new URL[] { classesDir.toUri().toURL() },
				getClass().getClassLoader());
		Class<?> decisionClass = findDecisionClass(classesDir, expectedSimpleName, loader);
		Object instance = decisionClass.getDeclaredConstructor().newInstance();

		// Prefer direct typed apply(..., ExecutionContext) over applyMap(Map<String, String>, ...)
		Method typedApply = findTypedApply(decisionClass, workload);
		ExecutionContext execCtx = ExecutionContextBuilder.executionContext().build();

		if (typedApply != null) {
			List<String> paramOrder = inputParamOrder(workload);
			return inputs -> {
				Object[] args = new Object[paramOrder.size() + 1];
				for (int i = 0; i < paramOrder.size(); i++) {
					args[i] = inputs.get(paramOrder.get(i));
				}
				args[paramOrder.size()] = execCtx;
				return typedApply.invoke(instance, args);
			};
		}

		// Fallback to applyMap(Map<String, String>, ExecutionContext) for structured types (e.g. Ch. 11)
		Method applyMap = decisionClass.getMethod("applyMap", Map.class, ExecutionContext.class);
		return inputs -> {
			Map<String, String> jsonInputs = new LinkedHashMap<>();
			for (var e : inputs.entrySet()) {
				jsonInputs.put(e.getKey(), toJsonString(e.getValue()));
			}
			return applyMap.invoke(instance, jsonInputs, execCtx);
		};
	}

	private static Method findTypedApply(Class<?> cls, CrossProviderWorkload workload) {
		if (workload == CrossProviderWorkload.BIG_CH11_LOAN_ORIGINATION) {
			return null; // Uses jDMN-generated POJO types; invoke via applyMap
		}
		int expectedParams = inputParamOrder(workload).size() + 1;
		for (Method m : cls.getMethods()) {
			if ("apply".equals(m.getName()) && m.getParameterCount() == expectedParams) {
				Class<?>[] pts = m.getParameterTypes();
				if (pts[pts.length - 1] == ExecutionContext.class) {
					return m;
				}
			}
		}
		return null;
	}

	private static List<String> inputParamOrder(CrossProviderWorkload workload) {
		return switch (workload) {
			case SMALL_TRAFFIC_VIOLATION -> List.of("Speed", "SpeedLimit");
			case MEDIUM_ABIGONE -> List.of("input_1", "input_2", "input_3", "input_4", "input_5",
					"input_6", "input_7", "input_8", "input_9", "input_10");
			case BIG_CH11_LOAN_ORIGINATION -> List.of("Applicant data", "Bureau data", "Requested product",
					"Supporting documents");
		};
	}

	private static Class<?> findDecisionClass(Path classesDir, String simpleName, ClassLoader loader) throws Exception {
		try (Stream<Path> walk = Files.walk(classesDir)) {
			Path match = walk.filter(p -> p.getFileName().toString().equals(simpleName + ".class"))
					.findFirst()
					.orElseThrow(() -> new UnsupportedWorkloadException("Missing generated jDMN class: " + simpleName));
			String rel = classesDir.relativize(match).toString();
			String fqcn = rel.substring(0, rel.length() - 6).replace('\\', '.').replace('/', '.');
			return Class.forName(fqcn, true, loader);
		}
	}

	private static String toPascalCase(String name) {
		StringBuilder sb = new StringBuilder();
		for (String part : name.split("[^A-Za-z0-9]+")) {
			if (!part.isEmpty()) {
				sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
			}
		}
		return sb.toString();
	}

	private static String toJsonString(Object val) {
		if (val == null) {
			return "null";
		}
		if (val instanceof String s) {
			return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
		}
		if (val instanceof Number || val instanceof Boolean) {
			return val.toString();
		}
		if (val instanceof Map<?, ?> map) {
			StringBuilder sb = new StringBuilder("{");
			boolean first = true;
			for (var e : map.entrySet()) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				sb.append(toJsonString(String.valueOf(e.getKey()))).append(':').append(toJsonString(e.getValue()));
			}
			return sb.append('}').toString();
		}
		return toJsonString(val.toString());
	}
}
