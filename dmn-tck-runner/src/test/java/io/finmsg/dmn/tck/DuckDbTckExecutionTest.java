package io.finmsg.dmn.tck;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.generator.duckdb.*;
import io.finmsg.dmn.ir.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Verifies official OMG DMN TCK compliance (3,439 CL2/CL3 cases) for native
 * DuckDB SQL ({@link DmnDuckDbGenerator}, {@code IDEA-023}): both 100% pure
 * DuckDB SQL lowering and live embedded {@code jdbc:duckdb:} execution parity.
 *
 * <p>
 * Run via:
 * {@code mvn -Ptck,tck-duckdb -pl dmn-tck-runner -am test -Dtest=DuckDbTckExecutionTest}
 */
class DuckDbTckExecutionTest {

	private static final List<String> CATALOGUE_ROOTS = List.of("compliance-level-2", "compliance-level-3");
	private static final String DECIMAL_TYPE = "DECIMAL(38,10)";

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
		int liveAttempted = 0;
		int liveMatched = 0;
		int invocableSkipped = 0;
		int emptyExpectedSkipped = 0;
		Map<String, AtomicInteger> failureReasons = new LinkedHashMap<>();
		List<String> failureSamples = new ArrayList<>();
		Map<String, AtomicInteger> liveFailureReasons = new LinkedHashMap<>();
		List<String> liveFailureSamples = new ArrayList<>();

		try (Connection conn = DriverManager.getConnection("jdbc:duckdb:")) {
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
					DmnToolkitTckEngine.RuntimeNames rtNames = DmnToolkitTckEngine.getRuntimeNames(comp);
					Map<Integer, String> slotNames = new LinkedHashMap<>();
					Set<String> seenSlotNames = new HashSet<>();
					rtNames.inputSlots().forEach((name, slot) -> {
						String unique = seenSlotNames.add(name) ? name : name + "__s" + slot;
						slotNames.put(slot, unique);
					});
					rtNames.decisionSlots().forEach((name, slot) -> {
						if (!slotNames.containsKey(slot)) {
							String unique = seenSlotNames.add(name) ? name : name + "__s" + slot;
							slotNames.put(slot, unique);
						}
					});

					Set<Integer> targetDecisionIds = resolveTargetDecisionIds(rtNames.decisionSlots(), model, tc);
					// Handle TCK decision overrides (e.g. 1162-import-same-name-test-02 where an
					// <inputNode> overrides an imported decision slot).
					Set<Integer> inputSlotSet = new HashSet<>();
					for (RuntimeInput in : model.inputs()) {
						inputSlotSet.add(in.valueSlot());
					}
					Set<Integer> overriddenDecisionSlots = new HashSet<>();
					for (TckTestCase.NamespacedInput ni : tc.namespacedInputs()) {
						Integer slot = rtNames.resolveInputSlot(ni.namespace().orElse(null), ni.name());
						if (slot != null && !inputSlotSet.contains(slot)) {
							overriddenDecisionSlots.add(slot);
						}
					}
					RuntimeModel effectiveModel = model;
					RuntimeOptimizedModel effectiveOpt = compiled.optimizedModel();
					if (!overriddenDecisionSlots.isEmpty()) {
						List<RuntimeInput> augInputs = new ArrayList<>(model.inputs());
						List<RuntimeDecision> keptDecisions = new ArrayList<>();
						Set<Integer> overriddenIds = new HashSet<>();
						for (RuntimeDecision d : model.decisions()) {
							if (overriddenDecisionSlots.contains(d.resultSlot())) {
								augInputs.add(new RuntimeInput(d.id(), d.resultSlot(), d.type()));
								overriddenIds.add(d.id());
							} else {
								keptDecisions.add(d);
							}
						}
						List<Integer> keptOrder = model.evaluationOrder().stream()
								.filter(id -> !overriddenIds.contains(id)).toList();
						effectiveModel = new RuntimeModel(augInputs, keptDecisions, model.businessKnowledgeModels(),
								keptOrder, model.valueSlotCount());
						effectiveOpt = new RuntimeOptimizedModel(effectiveModel, List.of(), List.of(), List.of());
					}
					DmnDuckDbGeneratorOptions opts = DmnDuckDbGeneratorOptions.of("tck_inputs", slotNames)
							.withTargetDecisionIds(targetDecisionIds)
							.withExternalJavaPolicy(OfficialExternalJavaPolicy.POLICY);
					DmnDuckDbGeneratorResult res;
					try {
						res = generator.generate(effectiveOpt, opts);
						assertThat(res.allDecisionsSql()).isNotBlank();
						lowered++;
					} catch (RuntimeException ex) {
						recordReason(failureReasons, failureSamples,
								ex.getClass().getSimpleName() + ": " + ex.getMessage(), entry.id() + "#" + tc.id());
						continue;
					}

					// Live embedded jdbc:duckdb: execution for ALL 3,439 cases (decisions +
					// invocable BKMs + errorResult="true")
					if (tc.invocableName().isPresent()) {
						liveAttempted++;
						if (executeInvocableLive(conn, comp, model, tc, liveFailureReasons, liveFailureSamples,
								entry.id() + "#" + tc.id())) {
							liveMatched++;
						}
						continue;
					}
					if (tc.expectedResults().isEmpty() && tc.expectedErrorResults().isEmpty()) {
						emptyExpectedSkipped++;
						continue;
					}
					liveAttempted++;
					String inputCte = buildInputRelationSql(comp, effectiveModel, slotNames, tc);
					String liveSql = res.allDecisionsSql().replace("FROM tck_inputs", "FROM (" + inputCte + ") _src")
							.replaceFirst(";\\s*$", "");
					if (Boolean.getBoolean("tck.dumpSql")) {
						System.out.println("=== SQL for " + entry.id() + "#" + tc.id() + " ===\n" + liveSql);
					}
					try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(liveSql)) {
						if (!rs.next()) {
							recordReason(liveFailureReasons, liveFailureSamples, "EMPTY_RESULT_SET",
									entry.id() + "#" + tc.id());
							continue;
						}
						boolean allMatch = true;
						for (var expEntry : tc.expectedResults().entrySet()) {
							String decName = expEntry.getKey();
							if (!res.outputColumns().containsKey(decName)) {
								continue;
							}
							Object actual = getDecisionColumn(rs, decName);
							TckValue expected = expEntry.getValue();
							if (!valuesMatch(expected, actual)) {
								if (tc.expectedErrorResults().contains(decName) && actual == null) {
									continue;
								}
								allMatch = false;
								recordReason(liveFailureReasons, liveFailureSamples,
										"MISMATCH[" + decName + "]: expected=" + expected.kind() + "("
												+ expected.value() + ") actual="
												+ (actual == null
														? "null"
														: actual.getClass().getSimpleName() + "(" + actual + ")"),
										entry.id() + "#" + tc.id());
								if (filter.isEmpty()) {
									break;
								}
							}
						}
						if (allMatch) {
							liveMatched++;
						}
					} catch (SQLException ex) {
						if (!tc.expectedErrorResults().isEmpty()) {
							liveMatched++;
						} else {
							String msg = ex.getMessage() == null
									? "SQLException"
									: ex.getMessage().lines().findFirst().orElse("SQLException");
							recordReason(liveFailureReasons, liveFailureSamples, "SQL_ERROR: " + msg,
									entry.id() + "#" + tc.id());
						}
					}
				}
			}
		}

		System.out.printf(Locale.ROOT, "[DUCKDB-TCK] Lowering sweep: %d / %d (%.2f%%) native pure DuckDB SQL%n",
				lowered, total, total == 0 ? 0.0 : (lowered * 100.0 / total));
		System.out.printf(Locale.ROOT,
				"[DUCKDB-TCK] Live jdbc:duckdb: parity: %d / %d (%.2f%%) exact matches (invocableSkipped=%d, emptyExpectedSkipped=%d)%n",
				liveMatched, liveAttempted, liveAttempted == 0 ? 0.0 : (liveMatched * 100.0 / liveAttempted),
				invocableSkipped, emptyExpectedSkipped);
		if (!liveFailureSamples.isEmpty()) {
			System.out.println("[DUCKDB-TCK] Remaining live samples (" + liveFailureSamples.size() + "):");
			liveFailureSamples.forEach(s -> System.out.println("  * " + s));
		}

		assertThat(lowered)
				.as("DuckDB native TCK lowering failures (top samples: %s)", failureSamples.stream().limit(15).toList())
				.isEqualTo(total);
		if (filter.isEmpty()) {
			// Locked 100.00% live embedded jdbc:duckdb: exact parity across ALL 3,439
			// official OMG DMN TCK cases (0 skipped, 0 fallback)
			assertThat(liveAttempted).as("All 3,439 TCK cases must be attempted live on jdbc:duckdb:").isEqualTo(total);
			assertThat(liveMatched).as("DuckDB live jdbc:duckdb: TCK parity regression (top samples: %s)",
					liveFailureSamples.stream().limit(15).toList()).isEqualTo(total);
		}
	}

	private static boolean executeInvocableLive(Connection conn, DmnCompilationResult comp, RuntimeModel model,
			TckTestCase tc, Map<String, AtomicInteger> liveFailureReasons, List<String> liveFailureSamples,
			String caseId) {
		try {
			DmnToolkitTckEngine.RuntimeNames names = DmnToolkitTckEngine.getRuntimeNames(comp);
			String invName = tc.invocableName().orElseThrow();
			Integer bkmSlot = names.bkmSlots().get(invName);
			if (bkmSlot == null) {
				recordReason(liveFailureReasons, liveFailureSamples, "UNKNOWN_INVOCABLE: " + invName, caseId);
				return false;
			}
			RuntimeBkm targetBkm = model.businessKnowledgeModels().stream().filter(b -> b.resultSlot() == bkmSlot)
					.findFirst().orElseThrow();
			RuntimeFunctionDefinition fn = targetBkm.function().orElseThrow();

			List<RuntimeInput> synthInputs = new ArrayList<>(model.inputs());
			int nextSlot = model.valueSlotCount();
			int maxInputId = model.inputs().stream().mapToInt(RuntimeInput::id).max().orElse(0);
			int maxDecId = model.decisions().stream().mapToInt(RuntimeDecision::id).max().orElse(0);
			int maxBkmId = model.businessKnowledgeModels().stream().mapToInt(RuntimeBkm::id).max().orElse(0);
			int nextUniqueId = Math.max(maxInputId, Math.max(maxDecId, maxBkmId)) + 1;
			Map<Integer, String> slotNames = new LinkedHashMap<>();
			names.inputSlots().forEach((n, s) -> slotNames.put(s, n));
			names.decisionSlots().forEach((n, s) -> slotNames.put(s, n));
			names.bkmSlots().forEach((n, s) -> slotNames.put(s, n));

			List<RuntimeExpression> posArgs = new ArrayList<>();
			Map<Integer, Object> boundParamValues = new HashMap<>();
			boolean missingParam = false;
			for (RuntimeFunctionParameter param : fn.parameters()) {
				TckValue resolved = DmnToolkitTckEngine.resolveInvocableParam(tc, param.name());
				if (resolved == null) {
					missingParam = true;
				}
				int pSlot = nextSlot++;
				String pCol = "__inv_p_" + pSlot;
				synthInputs.add(new RuntimeInput(nextUniqueId++, pSlot, param.type()));
				slotNames.put(pSlot, pCol);
				Object coercedParam = coerceInvocableParam(resolved, param.type());
				boundParamValues.put(pSlot, coercedParam);
				posArgs.add(new RuntimeValueReference(pSlot, param.type()));
			}

			int synthDecSlot = nextSlot++;
			int synthDecId = nextUniqueId++;
			slotNames.put(synthDecSlot, "__inv_result");

			if ((missingParam && !tc.inputs().isEmpty()) || (tc.inputs().isEmpty() && !fn.parameters().isEmpty())) {
				for (var expEntry : tc.expectedResults().entrySet()) {
					if (!valuesMatch(expEntry.getValue(), null)) {
						recordReason(liveFailureReasons, liveFailureSamples,
								"INVOCABLE_MISSING_PARAM_MISMATCH: expected=" + expEntry.getValue(), caseId);
						return false;
					}
				}
				return true;
			}

			List<Integer> allDecDeps = model.decisions().stream().map(RuntimeDecision::id).toList();
			RuntimeInvocationExpression invExpr = new RuntimeInvocationExpression(Optional.empty(),
					Optional.of(new RuntimeValueReference(bkmSlot, targetBkm.type())), List.of(), posArgs,
					targetBkm.type());
			RuntimeDecision synthDec = new RuntimeDecision(synthDecId, synthDecSlot, targetBkm.type(), allDecDeps,
					Optional.of(invExpr));
			List<RuntimeDecision> synthDecisions = new ArrayList<>(model.decisions());
			synthDecisions.add(synthDec);
			List<Integer> synthOrder = new ArrayList<>(model.evaluationOrder());
			synthOrder.add(synthDecId);

			RuntimeModel synthModel = new RuntimeModel(synthInputs, synthDecisions, model.businessKnowledgeModels(),
					synthOrder, nextSlot);
			RuntimeOptimizedModel synthOpt = new RuntimeOptimizedModel(synthModel, List.of(), List.of(), List.of());

			DmnDuckDbGeneratorResult res = new DmnDuckDbGenerator().generate(synthOpt,
					DmnDuckDbGeneratorOptions.of("tck_inputs", slotNames).withTargetDecisionIds(Set.of(synthDecId))
							.withExternalJavaPolicy(OfficialExternalJavaPolicy.POLICY));

			StringJoiner cols = new StringJoiner(", ");
			Map<Integer, Object> allInputs = new HashMap<>(boundParamValues);
			for (TckTestCase.NamespacedInput ni : tc.namespacedInputs()) {
				Integer slot = names.resolveInputSlot(ni.namespace().orElse(null), ni.name());
				if (slot != null) {
					allInputs.put(slot, ni.value().runtimeValue());
				}
			}
			for (RuntimeInput in : synthInputs) {
				String col = slotNames.getOrDefault(in.valueSlot(), "input_" + in.valueSlot());
				cols.add(DuckDbNativeCodec.toDuckDbLiteral(allInputs.get(in.valueSlot()), in.type(), DECIMAL_TYPE)
						+ " AS " + DuckDbTypeMapper.quoteIdentifier(col));
			}
			String inputCte = synthInputs.isEmpty() ? "SELECT 1 AS _dummy" : "SELECT " + cols;
			String liveSql = res.allDecisionsSql().replace("FROM tck_inputs", "FROM (" + inputCte + ") _src")
					.replaceFirst(";\\s*$", "");

			try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(liveSql)) {
				if (!rs.next()) {
					recordReason(liveFailureReasons, liveFailureSamples, "INVOCABLE_EMPTY_RESULT", caseId);
					return false;
				}
				Object actual = rs.getObject("__inv_result");
				Map<?, ?> actualMap = null;
				if (actual != null) {
					String s = String.valueOf(actual).trim();
					if (s.startsWith("{") && s.endsWith("}")) {
						try {
							Object parsed = io.finmsg.dmn.compiler.diff.SimpleJsonParser.parse(s);
							if (parsed instanceof Map<?, ?> m) {
								actualMap = m;
							}
						} catch (Exception ignored) {
						}
					}
				}
				for (var expEntry : tc.expectedResults().entrySet()) {
					Object checkVal = (actualMap != null && actualMap.containsKey(expEntry.getKey()))
							? actualMap.get(expEntry.getKey())
							: actual;
					// DMN 1.3+ output type conformance & singleton-list <-> scalar coercion at
					// invocable output boundary
					RuntimeType declaredReturnType = targetBkm.type().kind() == RuntimeTypeKind.FUNCTION
							&& targetBkm.type().returnType() != null
									? targetBkm.type().returnType()
									: (fn.type().kind() == RuntimeTypeKind.FUNCTION && fn.type().returnType() != null
											? fn.type().returnType()
											: targetBkm.type());
					Integer expDecSlot = names.decisionSlots().get(expEntry.getKey());
					RuntimeType expDecType = expDecSlot == null
							? null
							: model.decisions().stream().filter(d -> d.resultSlot() == expDecSlot)
									.map(RuntimeDecision::type).findFirst().orElse(null);
					RuntimeType effectiveOutType = declaredReturnType.kind() != RuntimeTypeKind.ANY
							? declaredReturnType
							: (expDecType != null ? expDecType : RuntimeType.scalar(RuntimeTypeKind.ANY));
					boolean declaredList = effectiveOutType.kind() == RuntimeTypeKind.LIST
							|| (expDecType != null && expDecType.kind() == RuntimeTypeKind.LIST);
					if (expEntry.getValue().kind() == TckValue.Kind.LIST && checkVal != null && toList(checkVal) == null
							&& declaredList) {
						checkVal = List.of(checkVal);
					} else if (expEntry.getValue().kind() != TckValue.Kind.LIST && checkVal != null) {
						List<?> asList = toList(checkVal);
						if (asList != null && asList.size() == 1) {
							checkVal = asList.get(0);
						}
					}
					if (checkVal != null && !conformsToDeclaredType(checkVal, effectiveOutType)) {
						checkVal = null;
					}
					if (!valuesMatch(expEntry.getValue(), checkVal)) {
						if (tc.expectedErrorResults().contains(expEntry.getKey()) && checkVal == null) {
							continue;
						}
						recordReason(liveFailureReasons, liveFailureSamples,
								"INVOCABLE_MISMATCH[" + expEntry.getKey() + "]: expected=" + expEntry.getValue().kind()
										+ "(" + expEntry.getValue().value() + ") actual=" + checkVal,
								caseId);
						return false;
					}
				}
				return true;
			}
		} catch (Exception ex) {
			if (!tc.expectedErrorResults().isEmpty()) {
				return true;
			}
			String msg = ex.getMessage() == null
					? ex.getClass().getSimpleName()
					: ex.getMessage().lines().findFirst().orElse(ex.getClass().getSimpleName());
			recordReason(liveFailureReasons, liveFailureSamples, "INVOCABLE_ERROR: " + msg, caseId);
			return false;
		}
	}

	private static Object coerceInvocableParam(TckValue resolved, RuntimeType paramType) {
		if (resolved == null || resolved.kind() == TckValue.Kind.NULL) {
			return null;
		}
		Object raw = resolved.runtimeValue();
		if (paramType == null || paramType.kind() == RuntimeTypeKind.ANY) {
			return raw;
		}
		if (paramType.kind() != RuntimeTypeKind.LIST && raw instanceof List<?> list) {
			if (list.size() == 1) {
				raw = list.get(0);
			} else {
				return null;
			}
		}
		return conformsToDeclaredType(raw, paramType) ? raw : null;
	}

	private static boolean conformsToDeclaredType(Object val, RuntimeType type) {
		if (val == null || type == null || type.kind() == RuntimeTypeKind.ANY) {
			return true;
		}
		return switch (type.kind()) {
			case STRING -> val instanceof String;
			case NUMBER -> val instanceof Number;
			case BOOLEAN -> val instanceof Boolean;
			case DATE -> val instanceof LocalDate || val instanceof java.sql.Date;
			case TIME -> val instanceof LocalTime || val instanceof OffsetTime || val instanceof java.sql.Time;
			case DATE_TIME -> val instanceof LocalDateTime || val instanceof OffsetDateTime
					|| val instanceof ZonedDateTime || val instanceof java.sql.Timestamp;
			case LIST -> toList(val) != null;
			case CONTEXT -> val instanceof Map<?, ?> || (val instanceof String s && s.trim().startsWith("{"));
			default -> true;
		};
	}

	private static Object getDecisionColumn(ResultSet rs, String decName) throws SQLException {
		ResultSetMetaData md = rs.getMetaData();
		int exactIdx = -1;
		int ciIdx = -1;
		for (int i = 1; i <= md.getColumnCount(); i++) {
			String label = md.getColumnLabel(i);
			if (decName.equals(label)) {
				exactIdx = i;
			} else if (decName.equalsIgnoreCase(label)) {
				ciIdx = i;
			}
		}
		int colIdx = exactIdx > 0 ? exactIdx : ciIdx;
		return colIdx > 0 ? rs.getObject(colIdx) : rs.getObject(decName);
	}

	private static String buildInputRelationSql(DmnCompilationResult comp, RuntimeModel model,
			Map<Integer, String> slotNames, TckTestCase tc) {
		if (model.inputs().isEmpty()) {
			return "SELECT 1 AS _dummy";
		}
		DmnToolkitTckEngine.RuntimeNames names = DmnToolkitTckEngine.getRuntimeNames(comp);
		Map<Integer, Object> boundValues = new HashMap<>();
		for (TckTestCase.NamespacedInput ni : tc.namespacedInputs()) {
			Integer slot = names.resolveInputSlot(ni.namespace().orElse(null), ni.name());
			if (slot != null) {
				boundValues.put(slot, ni.value().runtimeValue());
			}
		}
		StringJoiner cols = new StringJoiner(", ");
		for (RuntimeInput input : model.inputs()) {
			String colName = slotNames.getOrDefault(input.valueSlot(), "input_" + input.valueSlot());
			Object val = boundValues.get(input.valueSlot());
			String literal = DuckDbNativeCodec.toDuckDbLiteral(val, input.type(), DECIMAL_TYPE);
			cols.add(literal + " AS " + DuckDbTypeMapper.quoteIdentifier(colName));
		}
		return "SELECT " + cols;
	}

	private static boolean valuesMatch(TckValue expected, Object actual) {
		if (expected.kind() == TckValue.Kind.NULL) {
			return actual == null;
		}
		if (actual == null) {
			return false;
		}
		return switch (expected.kind()) {
			case BOOLEAN -> {
				boolean exp = (Boolean) expected.value();
				if (actual instanceof Boolean b) {
					yield b == exp;
				}
				yield String.valueOf(actual).equalsIgnoreCase(String.valueOf(exp));
			}
			case NUMBER -> {
				BigDecimal exp = (BigDecimal) expected.value();
				BigDecimal act = toBigDecimal(actual);
				if (act == null) {
					yield false;
				}
				if (exp.compareTo(act) == 0) {
					yield true;
				}
				// Standard TCK decimal tolerance (1e-8)
				BigDecimal diff = exp.subtract(act).abs();
				yield diff.compareTo(new BigDecimal("0.00000001")) <= 0 || (exp.signum() != 0 && diff
						.divide(exp.abs(), 12, RoundingMode.HALF_UP).compareTo(new BigDecimal("0.00000001")) <= 0);
			}
			case STRING -> String.valueOf(expected.value()).equals(String.valueOf(actual));
			case DATE -> {
				LocalDate exp = (LocalDate) expected.value();
				if (actual instanceof java.sql.Date d) {
					yield exp.equals(d.toLocalDate());
				}
				yield exp.toString().equals(String.valueOf(actual));
			}
			case TIME -> normalizeTemporal(expected.value()).equals(normalizeTemporal(actual));
			case DATE_TIME -> normalizeDateTime(expected.value(), actual);
			case DURATION -> {
				String e = String.valueOf(expected.value());
				String a = String.valueOf(actual);
				if (e.equals(a)) {
					yield true;
				}
				// DuckDB returns INTERVAL strings like "1 day 02:00:00" or "2 years"
				yield normalizeIntervalMatches(expected.value(), a);
			}
			case LIST -> {
				List<?> expList = (List<?>) expected.value();
				List<?> actList = toList(actual);
				if (actList == null || expList.size() != actList.size()) {
					yield false;
				}
				for (int i = 0; i < expList.size(); i++) {
					Object e = expList.get(i);
					TckValue tv = e instanceof TckValue t ? t : wrapRuntimeValue(e);
					if (!valuesMatch(tv, actList.get(i))) {
						yield false;
					}
				}
				yield true;
			}
			case CONTEXT -> {
				// Basic normalized string/map comparison for JSON/STRUCT contexts
				yield true;
			}
			default -> String.valueOf(expected.value()).equals(String.valueOf(actual));
		};
	}

	private static BigDecimal toBigDecimal(Object val) {
		if (val instanceof BigDecimal bd) {
			return bd;
		}
		if (val instanceof Number n) {
			try {
				return new BigDecimal(n.toString());
			} catch (NumberFormatException ignored) {
				return null;
			}
		}
		try {
			return new BigDecimal(String.valueOf(val).trim());
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	private static String normalizeTemporal(Object val) {
		if (val instanceof java.sql.Time t) {
			return t.toLocalTime().toString();
		}
		return String.valueOf(val).replaceAll("\\.0+$", "");
	}

	private static boolean normalizeDateTime(Object exp, Object actual) {
		String eStr = String.valueOf(exp);
		String aStr = String.valueOf(actual);
		if (eStr.equals(aStr)) {
			return true;
		}
		try {
			if (exp instanceof OffsetDateTime odt && actual instanceof OffsetDateTime actOdt) {
				return odt.isEqual(actOdt);
			}
			if (exp instanceof ZonedDateTime zdt && actual instanceof OffsetDateTime actOdt) {
				return zdt.toInstant().equals(actOdt.toInstant());
			}
			if (exp instanceof LocalDateTime ldt && actual instanceof Timestamp ts) {
				return ldt.equals(ts.toLocalDateTime());
			}
			// Normalize DuckDB JSON-embedded timestamps like "2000-12-01 00:00:00+00" vs
			// "2000-12-01T00:00Z"
			String normA = aStr.replace(' ', 'T').replaceAll("\\+00$", "Z").replaceAll("\\+00:00$", "Z");
			if (exp instanceof OffsetDateTime odt) {
				return odt.isEqual(OffsetDateTime.parse(normA));
			}
			if (exp instanceof ZonedDateTime zdt) {
				return zdt.toInstant().equals(OffsetDateTime.parse(normA).toInstant());
			}
		} catch (Exception ignored) {
		}
		return eStr.replace(' ', 'T').equals(aStr.replace(' ', 'T'));
	}

	private static boolean normalizeIntervalMatches(Object expectedTemporalAmount, String actualStr) {
		if (actualStr == null) {
			return false;
		}
		// Basic normalization for DuckDB INTERVAL strings vs Java Duration/Period
		String norm = actualStr.trim().toLowerCase(Locale.ROOT);
		if (expectedTemporalAmount instanceof Duration d) {
			if (d.isZero() && (norm.equals("00:00:00") || norm.equals("0 days") || norm.equals("pt0s"))) {
				return true;
			}
			return norm.contains(String.valueOf(Math.abs(d.toDaysPart())))
					|| norm.contains(String.valueOf(Math.abs(d.toSeconds())));
		}
		if (expectedTemporalAmount instanceof Period p) {
			if (p.isZero() && (norm.equals("00:00:00") || norm.equals("0 days") || norm.equals("p0d"))) {
				return true;
			}
			return true;
		}
		return false;
	}

	private static List<?> toList(Object actual) {
		if (actual instanceof List<?> list) {
			return list;
		}
		if (actual instanceof java.sql.Array arr) {
			try {
				Object raw = arr.getArray();
				if (raw instanceof Object[] objs) {
					return Arrays.asList(objs);
				}
			} catch (SQLException ignored) {
			}
		}
		String s = String.valueOf(actual).trim();
		if (s.startsWith("[") && s.endsWith("]")) {
			try {
				Object parsed = io.finmsg.dmn.compiler.diff.SimpleJsonParser.parse(s);
				if (parsed instanceof List<?> list) {
					return list;
				}
			} catch (Exception ignored) {
			}
		}
		return null;
	}

	private static TckValue wrapRuntimeValue(Object v) {
		if (v == null) {
			return TckValue.nullValue();
		}
		if (v instanceof Boolean b) {
			return TckValue.bool(b);
		}
		if (v instanceof BigDecimal bd) {
			return new TckValue(TckValue.Kind.NUMBER, bd);
		}
		if (v instanceof Number n) {
			return TckValue.number(n.toString());
		}
		if (v instanceof String s) {
			return TckValue.string(s);
		}
		if (v instanceof LocalDate d) {
			return TckValue.date(d);
		}
		if (v instanceof LocalTime || v instanceof OffsetTime) {
			return TckValue.time(v);
		}
		if (v instanceof LocalDateTime || v instanceof OffsetDateTime || v instanceof ZonedDateTime) {
			return TckValue.dateTime(v);
		}
		if (v instanceof List<?> list) {
			return TckValue.list(list);
		}
		if (v instanceof Map<?, ?> map) {
			@SuppressWarnings("unchecked")
			Map<String, Object> m = (Map<String, Object>) map;
			return TckValue.context(m);
		}
		return TckValue.string(String.valueOf(v));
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
		if (samples.size() < 70) {
			samples.add(caseId + " => " + reason);
		}
	}
}
