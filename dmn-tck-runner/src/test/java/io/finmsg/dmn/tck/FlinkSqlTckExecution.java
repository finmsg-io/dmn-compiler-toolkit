package io.finmsg.dmn.tck;

import io.finmsg.dmn.compiler.DmnCompilationResult;
import io.finmsg.dmn.generator.flinksql.DmnFlinkSqlGenerator;
import io.finmsg.dmn.generator.flinksql.DmnFlinkSqlGeneratorOptions;
import io.finmsg.dmn.generator.flinksql.DmnFlinkSqlGeneratorResult;
import io.finmsg.dmn.generator.flinksql.FlinkSqlDecisionFunction;
import io.finmsg.dmn.generator.flinksql.FlinkSqlFeelValueCodec;
import io.finmsg.dmn.generator.flinksql.FlinkSqlModelFunction;
import io.finmsg.dmn.generator.flinksql.FlinkSqlNativeCodec;
import io.finmsg.dmn.generator.sparksql.SparkSqlInvocationPlan;
import io.finmsg.dmn.ir.RuntimeDecision;
import io.finmsg.dmn.ir.RuntimeField;
import io.finmsg.dmn.ir.RuntimeInput;
import io.finmsg.dmn.ir.RuntimeModel;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import io.finmsg.dmn.ir.RuntimeType;
import io.finmsg.dmn.ir.RuntimeTypeKind;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.configuration.RestOptions;
import org.apache.flink.runtime.minicluster.MiniCluster;
import org.apache.flink.runtime.minicluster.MiniClusterConfiguration;
import org.apache.flink.table.api.EnvironmentSettings;
import org.apache.flink.table.api.TableEnvironment;
import org.apache.flink.types.Row;
import org.apache.flink.util.CloseableIterator;

/**
 * Executes official OMG DMN TCK test cases through real Apache Flink 2.3.1
 * Table API / SQL ({@link DmnFlinkSqlGenerator}), recording exact per-case
 * {@code NATIVE} vs. {@code FALLBACK} routing with strict static routing (no
 * runtime exception-to-fallback retry) and zero silent exclusions.
 */
final class FlinkSqlTckExecution {

	private static final DmnFlinkSqlGenerator GENERATOR = new DmnFlinkSqlGenerator();
	private static final AtomicInteger VIEW_COUNTER = new AtomicInteger(1);
	private static final int MAX_NATIVE_BATCH_ROWS = 100;
	private static final int MAX_DECISIONS_PER_QUERY = 40;
	private static final int WORKER_COUNT = Math.min(8, Math.max(2, Runtime.getRuntime().availableProcessors()));
	private static final MiniCluster SHARED_CLUSTER = startSharedMiniCluster();
	private static final int SHARED_REST_PORT = resolveRestPort(SHARED_CLUSTER);
	private static final ExecutorService FLINK_EXECUTOR = Executors.newFixedThreadPool(WORKER_COUNT, r -> {
		Thread t = new Thread(r, "flink-tck-worker-" + VIEW_COUNTER.getAndIncrement());
		t.setDaemon(true);
		return t;
	});
	private static final ThreadLocal<TableEnvironment> WORKER_ENV = ThreadLocal.withInitial(() -> {
		Configuration conf = new Configuration();
		conf.setString("execution.target", "remote");
		conf.setString("rest.address", "127.0.0.1");
		conf.set(RestOptions.PORT, SHARED_REST_PORT);
		conf.setString("table.exec.resource.default-parallelism", "1");
		conf.setString("pipeline.object-reuse", "true");
		conf.setString("table.optimizer.reuse-subplan-enabled", "false");
		return TableEnvironment.create(EnvironmentSettings.newInstance().inBatchMode().withConfiguration(conf).build());
	});

	private static MiniCluster startSharedMiniCluster() {
		try {
			Configuration clusterConf = new Configuration();
			clusterConf.set(RestOptions.BIND_PORT, "0");
			clusterConf.setString("rest.address", "127.0.0.1");
			MiniClusterConfiguration cfg = new MiniClusterConfiguration.Builder().setNumTaskManagers(1)
					.setNumSlotsPerTaskManager(WORKER_COUNT * 2).setConfiguration(clusterConf).build();
			MiniCluster cluster = new MiniCluster(cfg);
			cluster.start();
			Runtime.getRuntime().addShutdownHook(new Thread(() -> {
				try {
					cluster.close();
				} catch (Exception ignored) {
				}
			}, "flink-tck-minicluster-shutdown"));
			return cluster;
		} catch (Exception ex) {
			throw new IllegalStateException("Failed to start shared Flink MiniCluster", ex);
		}
	}

	private static int resolveRestPort(MiniCluster cluster) {
		try {
			return cluster.getRestAddress().get().getPort();
		} catch (Exception ex) {
			throw new IllegalStateException("Failed to resolve shared Flink MiniCluster REST port", ex);
		}
	}
	private static final ThreadLocal<Set<String>> WORKER_FUNCTIONS = ThreadLocal
			.withInitial(() -> ConcurrentHashMap.newKeySet());

	private static final Map<String, CompletableFuture<Map<String, BatchCaseResult>>> ENTRY_BATCH_CACHE = new ConcurrentHashMap<>();

	record ExecutionOutcome(Map<String, Object> results, String route) {
	}

	private record BatchCaseResult(ExecutionOutcome outcome, Throwable error) {
	}

	static ExecutionOutcome execute(TckCatalogueEntry entry, DmnCompilationResult compilation, TckTestCase testCase,
			RuntimeModel rawModel) throws Exception {
		if (entry != null && entry.testCases().size() > 1 && canBatchCase(compilation, testCase, rawModel)) {
			CompletableFuture<Map<String, BatchCaseResult>> batchFuture = ENTRY_BATCH_CACHE.computeIfAbsent(entry.id(),
					id -> CompletableFuture.supplyAsync(() -> executeEntryBatch(entry, compilation, rawModel),
							FLINK_EXECUTOR));
			Map<String, BatchCaseResult> batchResults = batchFuture.get();
			BatchCaseResult caseRes = batchResults.get(testCase.id());
			if (caseRes != null) {
				if (caseRes.error() != null) {
					if (caseRes.error() instanceof Exception e) {
						throw e;
					}
					if (caseRes.error() instanceof Error err) {
						throw err;
					}
					throw new RuntimeException(caseRes.error());
				}
				return caseRes.outcome();
			}
		}
		return executeSingle(compilation, testCase, rawModel);
	}

	private static boolean canBatchCase(DmnCompilationResult compilation, TckTestCase testCase, RuntimeModel rawModel) {
		if (testCase.invocableName().isPresent()) {
			return false;
		}
		DmnToolkitTckEngine.RuntimeNames names = DmnToolkitTckEngine.getRuntimeNames(compilation);
		Set<Integer> decSlots = new HashSet<>();
		for (RuntimeDecision dec : rawModel.decisions()) {
			decSlots.add(dec.resultSlot());
		}
		for (TckTestCase.NamespacedInput in : testCase.namespacedInputs()) {
			Integer slot = names.resolveInputSlot(in.namespace().orElse(null), in.name());
			if (slot != null && decSlots.contains(slot)) {
				return false;
			}
		}
		return true;
	}

	private static Map<String, BatchCaseResult> executeEntryBatch(TckCatalogueEntry entry,
			DmnCompilationResult compilation, RuntimeModel model) {
		Map<String, BatchCaseResult> out = new ConcurrentHashMap<>();
		DmnToolkitTckEngine.RuntimeNames names = DmnToolkitTckEngine.getRuntimeNames(compilation);
		Map<String, Integer> decisionSlots = names.decisionSlots();
		Map<Integer, String> slotNames = buildSlotNames(names, null);

		String viewName = "tck_batch_" + VIEW_COUNTER.getAndIncrement();
		DmnFlinkSqlGeneratorOptions opts = new DmnFlinkSqlGeneratorOptions(viewName, java.util.Optional.empty(),
				List.of("__case_id"), slotNames, true, OfficialExternalJavaPolicy.POLICY,
				DmnFlinkSqlGeneratorOptions.DEFAULT_DECIMAL_PRECISION,
				DmnFlinkSqlGeneratorOptions.DEFAULT_DECIMAL_SCALE);
		DmnFlinkSqlGeneratorResult generated = GENERATOR
				.generate(new RuntimeOptimizedModel(model, List.of(), List.of(), List.of()), opts);
		Set<Integer> inputFreeDecisions = DmnFlinkSqlGenerator.findInputFreeDecisions(model);

		List<TckTestCase> nativeCases = new ArrayList<>();
		List<TckTestCase> fallbackCases = new ArrayList<>();
		Map<String, Map<Integer, Object>> caseInputs = new LinkedHashMap<>();
		Map<String, List<String>> caseRequested = new LinkedHashMap<>();

		for (TckTestCase tc : entry.testCases()) {
			if (!canBatchCase(compilation, tc, model)) {
				continue;
			}
			Map<Integer, Object> feelInputs = extractFeelInputs(model, names, tc, null);
			caseInputs.put(tc.id(), feelInputs);

			List<String> reqAll = new ArrayList<>(new LinkedHashSet<>(tc.expectedResults().keySet()));
			for (String errName : tc.expectedErrorResults()) {
				if (!reqAll.contains(errName)) {
					reqAll.add(errName);
				}
			}
			caseRequested.put(tc.id(), reqAll);

			boolean isNative = !reqAll.isEmpty();
			boolean anyInputDependent = false;
			if (isNative) {
				for (String req : reqAll) {
					Integer slot = decisionSlots.get(req);
					if (slot == null) {
						isNative = false;
						break;
					}
					RuntimeDecision dec = findDecisionBySlot(model, slot);
					if (generated.routes().get(dec.id()) != DmnFlinkSqlGeneratorResult.DecisionRoute.NATIVE) {
						isNative = false;
						break;
					}
					if (!inputFreeDecisions.contains(dec.id())) {
						anyInputDependent = true;
					}
				}
			}
			if (isNative && anyInputDependent && !allNativeInputs(model, feelInputs)) {
				isNative = false;
			}
			if (isNative) {
				if (anyInputDependent
						&& model.inputs().stream().anyMatch(in -> in.type().kind() == RuntimeTypeKind.ANY)) {
					// Run input-dependent ANY-typed cases individually so each case binds its exact
					// runtime SQL type.
					continue;
				}
				nativeCases.add(tc);
			} else {
				fallbackCases.add(tc);
			}
		}

		TableEnvironment flink = WORKER_ENV.get();

		// 1. Execute NATIVE cases in fast batched pure-CTE Flink SQL queries (0 UDFs!)
		if (!nativeCases.isEmpty()) {
			List<TckTestCase> constantCases = new ArrayList<>();
			List<TckTestCase> inputCases = new ArrayList<>();
			for (TckTestCase tc : nativeCases) {
				boolean allConst = caseRequested.get(tc.id()).stream().allMatch(
						req -> inputFreeDecisions.contains(findDecisionBySlot(model, decisionSlots.get(req)).id()));
				if (allConst) {
					constantCases.add(tc);
				} else {
					inputCases.add(tc);
				}
			}

			// 1a. Constant (input-free) cases: evaluate up to 40 decisions per single 1-row
			// Flink query!
			if (!constantCases.isEmpty()) {
				LinkedHashSet<Integer> allConstDecIds = new LinkedHashSet<>();
				for (TckTestCase tc : constantCases) {
					for (String req : caseRequested.get(tc.id())) {
						allConstDecIds.add(findDecisionBySlot(model, decisionSlots.get(req)).id());
					}
				}
				List<Integer> decIdList = new ArrayList<>(allConstDecIds);
				Map<Integer, Object> constValuesBySlot = new HashMap<>();
				Throwable constErr = null;
				try {
					flink.executeSql("CREATE TEMPORARY VIEW `" + viewName + "` AS SELECT 'const' AS `__case_id`");
					try {
						for (int i = 0; i < decIdList.size(); i += MAX_DECISIONS_PER_QUERY) {
							Set<Integer> batchIds = new LinkedHashSet<>(
									decIdList.subList(i, Math.min(decIdList.size(), i + MAX_DECISIONS_PER_QUERY)));
							String sql = GENERATOR.generateSubsetQuery(
									new RuntimeOptimizedModel(model, List.of(), List.of(), List.of()), opts, batchIds);
							Row row = collectSingleRow(flink, sql);
							for (Integer decId : batchIds) {
								RuntimeDecision dec = model.decisions().stream().filter(d -> d.id() == decId)
										.findFirst().orElseThrow();
								String colName = slotNames.get(dec.resultSlot());
								constValuesBySlot.put(dec.resultSlot(),
										FlinkSqlNativeCodec.fromFlinkValue(row.getField(colName), dec.type()));
							}
						}
					} finally {
						flink.executeSql("DROP TEMPORARY VIEW IF EXISTS `" + viewName + "`");
					}
				} catch (Throwable t) {
					constErr = t;
				}
				for (TckTestCase tc : constantCases) {
					if (constErr != null) {
						out.put(tc.id(), new BatchCaseResult(null, constErr));
					} else {
						Map<String, Object> results = new LinkedHashMap<>();
						for (String req : caseRequested.get(tc.id())) {
							results.put(req, constValuesBySlot.get(decisionSlots.get(req)));
						}
						out.put(tc.id(), new BatchCaseResult(new ExecutionOutcome(results, "NATIVE"), null));
					}
				}
			}

			// 1b. Input-dependent cases: batch up to 100 rows and 40 decisions per Flink
			// query!
			if (!inputCases.isEmpty()) {
				LinkedHashSet<Integer> allInputDecIds = new LinkedHashSet<>();
				for (TckTestCase tc : inputCases) {
					for (String req : caseRequested.get(tc.id())) {
						allInputDecIds.add(findDecisionBySlot(model, decisionSlots.get(req)).id());
					}
				}
				List<Integer> decIdList = new ArrayList<>(allInputDecIds);
				for (int start = 0; start < inputCases.size(); start += MAX_NATIVE_BATCH_ROWS) {
					List<TckTestCase> chunk = inputCases.subList(start,
							Math.min(inputCases.size(), start + MAX_NATIVE_BATCH_ROWS));
					try {
						registerNativeBatchView(flink, viewName, model, slotNames, chunk, caseInputs);
						try {
							Map<String, Map<Integer, Object>> valuesByCaseAndSlot = new LinkedHashMap<>();
							for (TckTestCase tc : chunk) {
								valuesByCaseAndSlot.put(tc.id(), new HashMap<>());
							}
							for (int i = 0; i < decIdList.size(); i += MAX_DECISIONS_PER_QUERY) {
								Set<Integer> batchIds = new LinkedHashSet<>(
										decIdList.subList(i, Math.min(decIdList.size(), i + MAX_DECISIONS_PER_QUERY)));
								String sql = GENERATOR.generateSubsetQuery(
										new RuntimeOptimizedModel(model, List.of(), List.of(), List.of()), opts,
										batchIds);
								List<Row> rows = collectAllRows(flink, sql);
								for (Row r : rows) {
									String cid = (String) r.getField("__case_id");
									Map<Integer, Object> caseMap = valuesByCaseAndSlot.get(cid);
									if (caseMap != null) {
										for (Integer decId : batchIds) {
											RuntimeDecision dec = model.decisions().stream()
													.filter(d -> d.id() == decId).findFirst().orElseThrow();
											String colName = slotNames.get(dec.resultSlot());
											caseMap.put(dec.resultSlot(), FlinkSqlNativeCodec
													.fromFlinkValue(r.getField(colName), dec.type()));
										}
									}
								}
							}
							for (TckTestCase tc : chunk) {
								Map<Integer, Object> caseMap = valuesByCaseAndSlot.get(tc.id());
								Map<String, Object> results = new LinkedHashMap<>();
								for (String req : caseRequested.get(tc.id())) {
									results.put(req, caseMap.get(decisionSlots.get(req)));
								}
								out.put(tc.id(), new BatchCaseResult(new ExecutionOutcome(results, "NATIVE"), null));
							}
						} finally {
							flink.executeSql("DROP TEMPORARY VIEW IF EXISTS `" + viewName + "`");
						}
					} catch (Throwable t) {
						for (TckTestCase tc : chunk) {
							out.put(tc.id(), new BatchCaseResult(null, t));
						}
					}
				}
			}
		}

		// 2. Execute FALLBACK cases via FlinkSqlModelFunction
		if (!fallbackCases.isEmpty()) {
			String modelFnName = "dmn_flink_model_" + VIEW_COUNTER.getAndIncrement();
			flink.createTemporarySystemFunction(modelFnName,
					new FlinkSqlModelFunction(modelFnName, model, OfficialExternalJavaPolicy.POLICY));
			WORKER_FUNCTIONS.get().add(modelFnName);

			StringJoiner valuesRows = new StringJoiner(", ");
			Map<String, List<String>> requestedByCase = new LinkedHashMap<>();
			int rowCount = 0;
			for (TckTestCase tc : fallbackCases) {
				List<String> req = caseRequested.get(tc.id());
				requestedByCase.put(tc.id(), req);
				if (req.isEmpty()) {
					out.put(tc.id(), new BatchCaseResult(new ExecutionOutcome(Map.of(), "FALLBACK"), null));
					continue;
				}
				String enc = FlinkSqlFeelValueCodec.encodeSlotMap(caseInputs.get(tc.id())).replace("'", "''");
				String cid = tc.id().replace("'", "''");
				for (String decName : req) {
					Integer slot = decisionSlots.get(decName);
					if (slot == null) {
						out.put(tc.id(), new BatchCaseResult(null,
								new IllegalArgumentException("No runtime decision for TCK result " + decName)));
						continue;
					}
					RuntimeDecision dec = findDecisionBySlot(model, slot);
					valuesRows.add(
							"('" + cid + "', '" + decName.replace("'", "''") + "', '" + enc + "', " + dec.id() + ")");
					rowCount++;
				}
			}

			if (rowCount > 0) {
				try {
					String sql = "SELECT t.`__case_id`, t.`__dec_name`, " + modelFnName
							+ "(t.`__enc`, t.`__dec_id`) FROM (VALUES " + valuesRows
							+ ") AS t(`__case_id`, `__dec_name`, `__enc`, `__dec_id`)";
					List<Row> rows = collectAllRows(flink, sql);
					Map<String, Map<String, String>> rawByCase = new HashMap<>();
					for (Row r : rows) {
						rawByCase.computeIfAbsent((String) r.getField(0), k -> new LinkedHashMap<>())
								.put((String) r.getField(1), (String) r.getField(2));
					}
					for (TckTestCase tc : fallbackCases) {
						if (out.containsKey(tc.id())) {
							continue;
						}
						Map<String, String> caseRaw = rawByCase.get(tc.id());
						if (caseRaw == null) {
							out.put(tc.id(), new BatchCaseResult(null,
									new IllegalStateException("Missing Flink fallback rows for case " + tc.id())));
							continue;
						}
						try {
							Map<String, Object> results = new LinkedHashMap<>();
							for (String decName : requestedByCase.get(tc.id())) {
								Object decoded = unwrapEncoded(
										FlinkSqlFeelValueCodec.decodeValue(caseRaw.get(decName)));
								results.put(decName, decoded);
							}
							out.put(tc.id(), new BatchCaseResult(new ExecutionOutcome(results, "FALLBACK"), null));
						} catch (Throwable caseErr) {
							out.put(tc.id(), new BatchCaseResult(null, caseErr));
						}
					}
				} catch (Throwable batchErr) {
					for (TckTestCase tc : fallbackCases) {
						out.putIfAbsent(tc.id(), new BatchCaseResult(null, batchErr));
					}
				}
			}
		}

		return out;
	}

	private static ExecutionOutcome executeSingle(DmnCompilationResult compilation, TckTestCase testCase,
			RuntimeModel rawModel) throws Exception {
		RuntimeModel originalModel = rawModel;
		SparkSqlInvocationPlan invocationPlan;
		if (testCase.invocableName().isPresent()) {
			int bkmSlot = Objects.requireNonNull(
					DmnToolkitTckEngine.getRuntimeBkmSlots(compilation).get(testCase.invocableName().get()));
			int bkmId = originalModel.businessKnowledgeModels().stream().filter(b -> b.resultSlot() == bkmSlot)
					.findFirst().orElseThrow().id();
			invocationPlan = SparkSqlInvocationPlan.create(originalModel, bkmId);
		} else {
			invocationPlan = null;
		}
		RuntimeModel baseModel = invocationPlan == null ? originalModel : invocationPlan.model();
		DmnToolkitTckEngine.RuntimeNames names = DmnToolkitTckEngine.getRuntimeNames(compilation);
		Map<String, Integer> decisionSlots = names.decisionSlots();

		Map<Integer, TckValue> suppliedBySlot = new LinkedHashMap<>();
		for (TckTestCase.NamespacedInput in : testCase.namespacedInputs()) {
			Integer slot = names.resolveInputSlot(in.namespace().orElse(null), in.name());
			if (slot != null) {
				suppliedBySlot.put(slot, in.value());
			}
		}

		RuntimeModel model = baseModel;
		if (invocationPlan == null) {
			Set<Integer> overriddenDecisionSlots = new LinkedHashSet<>();
			for (RuntimeDecision dec : baseModel.decisions()) {
				if (suppliedBySlot.containsKey(dec.resultSlot())) {
					overriddenDecisionSlots.add(dec.resultSlot());
				}
			}
			if (!overriddenDecisionSlots.isEmpty()) {
				List<RuntimeInput> mergedInputs = new ArrayList<>(baseModel.inputs());
				List<RuntimeDecision> remainingDecisions = new ArrayList<>();
				Set<Integer> overriddenIds = new LinkedHashSet<>();
				for (RuntimeDecision dec : baseModel.decisions()) {
					if (overriddenDecisionSlots.contains(dec.resultSlot())) {
						mergedInputs.add(new RuntimeInput(dec.id(), dec.resultSlot(), dec.type()));
						overriddenIds.add(dec.id());
					} else {
						remainingDecisions.add(dec);
					}
				}
				List<Integer> remainingOrder = baseModel.evaluationOrder().stream()
						.filter(id -> !overriddenIds.contains(id)).toList();
				model = new RuntimeModel(mergedInputs, remainingDecisions, baseModel.businessKnowledgeModels(),
						remainingOrder, baseModel.valueSlotCount());
			}
		}

		Map<Integer, String> slotNames = buildSlotNames(names, invocationPlan);
		Map<Integer, Object> feelInputs = extractFeelInputs(model, names, testCase, invocationPlan);

		String viewName = "tck_in_" + VIEW_COUNTER.getAndIncrement();
		DmnFlinkSqlGeneratorOptions opts = DmnFlinkSqlGeneratorOptions.hybrid(viewName, slotNames,
				OfficialExternalJavaPolicy.POLICY);
		DmnFlinkSqlGeneratorResult generated = GENERATOR
				.generate(new RuntimeOptimizedModel(model, List.of(), List.of(), List.of()), opts);

		List<String> requested = new ArrayList<>(new LinkedHashSet<>(testCase.expectedResults().keySet()));
		for (String errName : testCase.expectedErrorResults()) {
			if (!requested.contains(errName)) {
				requested.add(errName);
			}
		}

		boolean canRunPureNative = allNativeInputs(model, feelInputs);
		if (canRunPureNative) {
			if (invocationPlan != null) {
				if (generated.routes()
						.get(invocationPlan.decisionId()) != DmnFlinkSqlGeneratorResult.DecisionRoute.NATIVE) {
					canRunPureNative = false;
				}
			} else {
				for (String name : requested) {
					Integer slot = decisionSlots.get(name);
					if (slot == null) {
						canRunPureNative = false;
						break;
					}
					RuntimeDecision dec = findDecisionBySlot(model, slot);
					if (generated.routes().get(dec.id()) != DmnFlinkSqlGeneratorResult.DecisionRoute.NATIVE) {
						canRunPureNative = false;
						break;
					}
				}
			}
		}

		final boolean runPureNative = canRunPureNative;
		final RuntimeModel finalModel = model;
		final SparkSqlInvocationPlan finalInvocationPlan = invocationPlan;

		try {
			return FLINK_EXECUTOR.submit(() -> {
				TableEnvironment flink = WORKER_ENV.get();
				Map<String, Object> results = new LinkedHashMap<>();
				if (runPureNative) {
					registerNativeSingleView(flink, viewName, finalModel, slotNames, feelInputs);
					try {
						if (finalInvocationPlan != null) {
							int slot = finalInvocationPlan.resultSlot();
							RuntimeDecision dec = findDecisionBySlot(finalModel, slot);
							String sql = Objects.requireNonNull(generated.sqlFiles().get("NativeDecisions.sql"));
							Row row = collectSingleRow(flink, sql);
							String colName = slotNames.getOrDefault(slot, "decision_" + slot);
							Object decoded = FlinkSqlNativeCodec.fromFlinkValue(row.getField(colName), dec.type());
							for (String name : requested) {
								results.put(name, decoded instanceof Map<?, ?> ctx ? ctx.get(name) : decoded);
							}
						} else {
							for (String name : requested) {
								Integer slot = decisionSlots.get(name);
								RuntimeDecision dec = findDecisionBySlot(finalModel, slot);
								String sql = Objects
										.requireNonNull(generated.sqlFiles().get("Decision_" + slot + ".sql"));
								Row row = collectSingleRow(flink, sql);
								String colName = slotNames.getOrDefault(slot, name);
								results.put(name,
										FlinkSqlNativeCodec.fromFlinkValue(row.getField(colName), dec.type()));
							}
						}
					} finally {
						flink.executeSql("DROP TEMPORARY VIEW IF EXISTS `" + viewName + "`");
					}
					return new ExecutionOutcome(results, "NATIVE");
				}

				String encodedInputs = FlinkSqlFeelValueCodec.encodeSlotMap(feelInputs);
				String safeLiteral = "'" + encodedInputs.replace("'", "''") + "'";
				if (finalInvocationPlan != null) {
					int decId = finalInvocationPlan.decisionId();
					String fnName = ensureFunctionRegistered(flink, generated, finalModel, decId);
					Row row = collectSingleRow(flink, "SELECT " + fnName + "(" + safeLiteral + ")");
					Object decoded = unwrapEncoded(FlinkSqlFeelValueCodec.decodeValue((String) row.getField(0)));
					for (String name : requested) {
						results.put(name, decoded instanceof Map<?, ?> ctx ? ctx.get(name) : decoded);
					}
				} else if (!requested.isEmpty()) {
					StringJoiner selectCols = new StringJoiner(", ");
					for (int i = 0; i < requested.size(); i++) {
						String name = requested.get(i);
						Integer slot = decisionSlots.get(name);
						if (slot == null) {
							throw new IllegalArgumentException("No runtime decision for TCK result " + name);
						}
						RuntimeDecision dec = findDecisionBySlot(finalModel, slot);
						String fnName = ensureFunctionRegistered(flink, generated, finalModel, dec.id());
						selectCols.add(fnName + "(" + safeLiteral + ") AS `c_" + i + "`");
					}
					Row row = collectSingleRow(flink, "SELECT " + selectCols);
					for (int i = 0; i < requested.size(); i++) {
						Object decoded = unwrapEncoded(FlinkSqlFeelValueCodec.decodeValue((String) row.getField(i)));
						results.put(requested.get(i), decoded);
					}
				}
				return new ExecutionOutcome(results, "FALLBACK");
			}).get();
		} catch (java.util.concurrent.ExecutionException ex) {
			if (ex.getCause() instanceof Exception e) {
				throw e;
			}
			if (ex.getCause() instanceof Error err) {
				throw err;
			}
			throw new RuntimeException(ex.getCause());
		}
	}

	private static Map<Integer, String> buildSlotNames(DmnToolkitTckEngine.RuntimeNames names,
			SparkSqlInvocationPlan invocationPlan) {
		Map<Integer, String> slotNames = new LinkedHashMap<>();
		Set<String> usedNames = new HashSet<>();
		names.namespacedInputSlots().forEach((nsName, slot) -> {
			String col = usedNames.add(nsName.name()) ? nsName.name() : nsName.name() + "__slot_" + slot;
			slotNames.put(slot, col);
		});
		names.namespacedDecisionSlots().forEach((nsName, slot) -> {
			String col = usedNames.add(nsName.name()) ? nsName.name() : nsName.name() + "__slot_" + slot;
			slotNames.putIfAbsent(slot, col);
		});
		names.namespacedBkmSlots().forEach((nsName, slot) -> {
			String col = usedNames.add(nsName.name()) ? nsName.name() : nsName.name() + "__slot_" + slot;
			slotNames.putIfAbsent(slot, col);
		});
		if (invocationPlan != null) {
			invocationPlan.parameterNames().forEach((slot, paramName) -> {
				String col = usedNames.add(paramName) ? paramName : paramName + "__param_" + slot;
				slotNames.put(slot, col);
			});
		}
		return slotNames;
	}

	private static Map<Integer, Object> extractFeelInputs(RuntimeModel model, DmnToolkitTckEngine.RuntimeNames names,
			TckTestCase testCase, SparkSqlInvocationPlan invocationPlan) {
		Map<Integer, TckValue> suppliedBySlot = new LinkedHashMap<>();
		for (TckTestCase.NamespacedInput in : testCase.namespacedInputs()) {
			Integer slot = names.resolveInputSlot(in.namespace().orElse(null), in.name());
			if (slot != null) {
				suppliedBySlot.put(slot, in.value());
			}
		}
		Map<Integer, Object> feelInputs = new HashMap<>();
		for (RuntimeInput input : model.inputs()) {
			TckValue supplied;
			if (invocationPlan != null) {
				String paramName = invocationPlan.parameterNames().get(input.valueSlot());
				supplied = paramName != null
						? DmnToolkitTckEngine.resolveInvocableParam(testCase, paramName)
						: suppliedBySlot.get(input.valueSlot());
			} else {
				supplied = suppliedBySlot.get(input.valueSlot());
			}
			Object rawVal = supplied == null ? null : supplied.runtimeValue();
			feelInputs.put(input.valueSlot(), coerceInputValue(rawVal, input.type()));
		}
		return feelInputs;
	}

	private static Object coerceInputValue(Object val, RuntimeType type) {
		if (val == null || type == null || type.kind() == RuntimeTypeKind.ANY) {
			return val;
		}
		if (val instanceof List<?> list && list.size() == 1 && type.kind() != RuntimeTypeKind.LIST) {
			return coerceInputValue(list.get(0), type);
		}
		return switch (type.kind()) {
			case STRING -> val instanceof String ? val : null;
			case NUMBER -> val instanceof BigDecimal ? val : null;
			case BOOLEAN -> val instanceof Boolean ? val : null;
			case DATE -> val instanceof LocalDate ? val : null;
			default -> val;
		};
	}

	private static String ensureFunctionRegistered(TableEnvironment flink, DmnFlinkSqlGeneratorResult generated,
			RuntimeModel model, int decisionId) {
		Set<String> registered = WORKER_FUNCTIONS.get();
		for (var entry : generated.functions().entrySet()) {
			if (entry.getValue().decisionId() == decisionId) {
				if (registered.add(entry.getKey())) {
					flink.createTemporarySystemFunction(entry.getKey(), entry.getValue());
				}
				return entry.getKey();
			}
		}
		String fnName = "dmn_flink_direct_" + VIEW_COUNTER.getAndIncrement() + "_" + decisionId;
		FlinkSqlDecisionFunction fn = new FlinkSqlDecisionFunction(fnName, model, decisionId,
				OfficialExternalJavaPolicy.POLICY);
		flink.createTemporarySystemFunction(fnName, fn);
		registered.add(fnName);
		return fnName;
	}

	private static Object unwrapEncoded(Object decoded) {
		if (decoded instanceof FlinkSqlFeelValueCodec.EncodedError err) {
			throw new RuntimeException(err.message());
		}
		return decoded;
	}

	private static boolean allNativeInputs(RuntimeModel model, Map<Integer, Object> feelInputs) {
		for (RuntimeInput input : model.inputs()) {
			if (!isNativeInputValue(feelInputs.get(input.valueSlot()), input.type())) {
				return false;
			}
		}
		return true;
	}

	private static boolean isNativeInputValue(Object val, RuntimeType type) {
		if (type.kind() == RuntimeTypeKind.ANY) {
			return isNativeDynamicValue(val);
		}
		if (val == null) {
			return switch (type.kind()) {
				case BOOLEAN, NUMBER, STRING, DATE, TIME, DATE_TIME, DAYS_TIME_DURATION, YEARS_MONTHS_DURATION -> true;
				case LIST -> type.elementType() != null && isNativeTypeOnly(type.elementType());
				case CONTEXT -> !type.fieldLayout().isEmpty()
						&& type.fieldLayout().stream().allMatch(f -> isNativeTypeOnly(f.type()));
				default -> false;
			};
		}
		return switch (type.kind()) {
			case BOOLEAN -> val instanceof Boolean;
			case NUMBER -> val instanceof BigDecimal bd && bd.precision() <= 28 && bd.scale() >= 0 && bd.scale() <= 10;
			case STRING -> val instanceof String;
			case DATE -> val instanceof LocalDate d && d.getYear() >= 1 && d.getYear() <= 9999;
			case TIME -> val instanceof LocalTime;
			case DATE_TIME -> (val instanceof LocalDateTime ldt && ldt.getYear() >= 1 && ldt.getYear() <= 9999)
					|| (val instanceof OffsetDateTime odt && odt.getYear() >= 1 && odt.getYear() <= 9999)
					|| (val instanceof ZonedDateTime zdt && zdt.getYear() >= 1 && zdt.getYear() <= 9999);
			case DAYS_TIME_DURATION, DURATION -> val instanceof Duration;
			case YEARS_MONTHS_DURATION -> val instanceof Period;
			case LIST ->
				val instanceof List<?> list && type.elementType() != null && isNativeTypeOnly(type.elementType())
						&& list.stream().allMatch(e -> isNativeInputValue(e, type.elementType()));
			case CONTEXT -> val instanceof Map<?, ?> map && !type.fieldLayout().isEmpty()
					&& type.fieldLayout().stream().allMatch(f -> isNativeInputValue(map.get(f.name()), f.type()));
			default -> false;
		};
	}

	private static boolean isNativeDynamicValue(Object val) {
		if (val == null) {
			return true;
		}
		if (val instanceof Boolean || val instanceof String || val instanceof LocalTime) {
			return true;
		}
		if (val instanceof BigDecimal bd) {
			return bd.precision() <= 28 && bd.scale() >= 0 && bd.scale() <= 10;
		}
		if (val instanceof LocalDate d) {
			return d.getYear() >= 1 && d.getYear() <= 9999;
		}
		if (val instanceof LocalDateTime ldt) {
			return ldt.getYear() >= 1 && ldt.getYear() <= 9999;
		}
		if (val instanceof OffsetDateTime odt) {
			return odt.getYear() >= 1 && odt.getYear() <= 9999;
		}
		if (val instanceof ZonedDateTime zdt) {
			return zdt.getYear() >= 1 && zdt.getYear() <= 9999;
		}
		if (val instanceof List<?> list) {
			if (list.isEmpty()) {
				return true;
			}
			Class<?> firstClass = null;
			for (Object e : list) {
				if (!isNativeDynamicValue(e)) {
					return false;
				}
				if (e != null) {
					if (firstClass == null) {
						firstClass = e.getClass();
					} else if (!firstClass.equals(e.getClass())) {
						return false;
					}
				}
			}
			return true;
		}
		if (val instanceof Map<?, ?> map) {
			return !map.isEmpty() && map.values().stream().allMatch(FlinkSqlTckExecution::isNativeDynamicValue);
		}
		return false;
	}

	private static boolean isNativeTypeOnly(RuntimeType type) {
		return switch (type.kind()) {
			case BOOLEAN, NUMBER, STRING, DATE, TIME, DATE_TIME, DAYS_TIME_DURATION, YEARS_MONTHS_DURATION -> true;
			case LIST -> type.elementType() != null && isNativeTypeOnly(type.elementType());
			case CONTEXT ->
				!type.fieldLayout().isEmpty() && type.fieldLayout().stream().allMatch(f -> isNativeTypeOnly(f.type()));
			default -> false;
		};
	}

	private static void registerConstantBatchView(TableEnvironment flink, String viewName, List<TckTestCase> cases) {
		StringJoiner union = new StringJoiner("\nUNION ALL\n");
		for (TckTestCase tc : cases) {
			union.add("SELECT '" + tc.id().replace("'", "''") + "' AS `__case_id`");
		}
		flink.executeSql("CREATE TEMPORARY VIEW `" + viewName + "` AS " + union);
	}

	private static void registerNativeBatchView(TableEnvironment flink, String viewName, RuntimeModel model,
			Map<Integer, String> slotNames, List<TckTestCase> cases, Map<String, Map<Integer, Object>> caseInputs) {
		StringJoiner union = new StringJoiner("\nUNION ALL\n");
		for (TckTestCase tc : cases) {
			Map<Integer, Object> inputs = caseInputs.get(tc.id());
			StringBuilder rowSql = new StringBuilder("SELECT '").append(tc.id().replace("'", "''"))
					.append("' AS `__case_id`");
			for (RuntimeInput input : model.inputs()) {
				String col = "`" + slotNames.get(input.valueSlot()).replace("`", "``") + "`";
				rowSql.append(", ").append(toSqlLiteral(inputs.get(input.valueSlot()), input.type())).append(" AS ")
						.append(col);
			}
			union.add(rowSql.toString());
		}
		flink.executeSql("CREATE TEMPORARY VIEW `" + viewName + "` AS " + union);
	}

	private static void registerNativeSingleView(TableEnvironment flink, String viewName, RuntimeModel model,
			Map<Integer, String> slotNames, Map<Integer, Object> feelInputs) {
		if (model.inputs().isEmpty()) {
			flink.executeSql("CREATE TEMPORARY VIEW `" + viewName + "` AS SELECT 1 AS `_dummy`");
			return;
		}
		StringBuilder sql = new StringBuilder("CREATE TEMPORARY VIEW `").append(viewName).append("` AS SELECT ");
		for (int i = 0; i < model.inputs().size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			RuntimeInput input = model.inputs().get(i);
			String col = "`" + slotNames.get(input.valueSlot()).replace("`", "``") + "`";
			Object val = feelInputs.get(input.valueSlot());
			sql.append(toSqlLiteral(val, input.type())).append(" AS ").append(col);
		}
		flink.executeSql(sql.toString());
	}

	private static String toFlinkSqlType(RuntimeType type) {
		return switch (type.kind()) {
			case BOOLEAN -> "BOOLEAN";
			case NUMBER -> "DECIMAL(38, 10)";
			case STRING, ANY, NULL -> "STRING";
			case DATE -> "DATE";
			case TIME -> "TIME(3)";
			case DATE_TIME -> "TIMESTAMP(3)";
			case DAYS_TIME_DURATION, YEARS_MONTHS_DURATION, DURATION -> "DECIMAL(38, 10)";
			case LIST -> "ARRAY<" + toFlinkSqlType(type.elementType()) + ">";
			case CONTEXT -> {
				StringJoiner fields = new StringJoiner(", ", "ROW<", ">");
				for (RuntimeField f : type.fieldLayout()) {
					fields.add("`" + f.name().replace("`", "``") + "` " + toFlinkSqlType(f.type()));
				}
				yield fields.toString();
			}
			default -> "STRING";
		};
	}

	private static String toSqlLiteral(Object val, RuntimeType type) {
		if (val == null) {
			return "CAST(NULL AS " + toFlinkSqlType(type) + ")";
		}
		if (val instanceof Boolean b) {
			return b ? "TRUE" : "FALSE";
		}
		if (val instanceof BigDecimal bd) {
			return "CAST(" + bd.toPlainString() + " AS DECIMAL(38, 10))";
		}
		if (val instanceof LocalDate d) {
			return "DATE '" + d + "'";
		}
		if (val instanceof LocalTime t) {
			return "TIME '" + (t.getSecond() == 0 && t.getNano() == 0 ? t + ":00" : t) + "'";
		}
		if (val instanceof LocalDateTime ldt) {
			return "TIMESTAMP '" + formatTimestamp(ldt) + "'";
		}
		if (val instanceof OffsetDateTime odt) {
			return "TIMESTAMP '" + formatTimestamp(odt.toLocalDateTime()) + "'";
		}
		if (val instanceof ZonedDateTime zdt) {
			return "TIMESTAMP '" + formatTimestamp(zdt.toLocalDateTime()) + "'";
		}
		if (val instanceof Duration dur) {
			BigDecimal secs = BigDecimal.valueOf(dur.getSeconds()).add(BigDecimal.valueOf(dur.getNano(), 9));
			return "CAST(" + secs.toPlainString() + " AS DECIMAL(38, 10))";
		}
		if (val instanceof Period per) {
			return "CAST(" + per.toTotalMonths() + " AS DECIMAL(38, 10))";
		}
		if (val instanceof List<?> list) {
			if (type.kind() == RuntimeTypeKind.LIST && type.elementType() != null) {
				if (list.isEmpty()) {
					String et = toFlinkSqlType(type.elementType());
					return "ARRAY_REMOVE(ARRAY[CAST(NULL AS " + et + ")], CAST(NULL AS " + et + "))";
				}
				StringJoiner sj = new StringJoiner(", ", "ARRAY[", "]");
				for (Object elem : list) {
					sj.add(toSqlLiteral(elem, type.elementType()));
				}
				return sj.toString();
			}
			if (list.isEmpty()) {
				return "ARRAY_REMOVE(ARRAY[CAST(NULL AS STRING)], CAST(NULL AS STRING))";
			}
			StringJoiner sj = new StringJoiner(", ", "ARRAY[", "]");
			for (Object elem : list) {
				sj.add(toSqlLiteral(elem, RuntimeType.scalar(RuntimeTypeKind.ANY)));
			}
			return sj.toString();
		}
		if (val instanceof Map<?, ?> map) {
			if (type.kind() == RuntimeTypeKind.CONTEXT && !type.fieldLayout().isEmpty()) {
				StringJoiner sj = new StringJoiner(", ", "ROW(", ")");
				for (RuntimeField f : type.fieldLayout()) {
					sj.add(toSqlLiteral(map.get(f.name()), f.type()));
				}
				return "CAST(" + sj + " AS " + toFlinkSqlType(type) + ")";
			}
			StringJoiner vals = new StringJoiner(", ", "ROW(", ")");
			StringJoiner types = new StringJoiner(", ", "ROW<", ">");
			for (var e : map.entrySet()) {
				String k = String.valueOf(e.getKey());
				vals.add(toSqlLiteral(e.getValue(), RuntimeType.scalar(RuntimeTypeKind.ANY)));
				types.add("`" + k.replace("`", "``") + "` " + inferDynamicFlinkSqlType(e.getValue()));
			}
			return "CAST(" + vals + " AS " + types + ")";
		}
		return "'" + val.toString().replace("'", "''") + "'";
	}

	private static String inferDynamicFlinkSqlType(Object val) {
		if (val instanceof Boolean) {
			return "BOOLEAN";
		}
		if (val instanceof BigDecimal) {
			return "DECIMAL(38, 10)";
		}
		if (val instanceof LocalDate) {
			return "DATE";
		}
		if (val instanceof LocalTime) {
			return "TIME(3)";
		}
		if (val instanceof LocalDateTime || val instanceof OffsetDateTime || val instanceof ZonedDateTime) {
			return "TIMESTAMP(3)";
		}
		if (val instanceof List<?> list) {
			for (Object e : list) {
				if (e != null) {
					return "ARRAY<" + inferDynamicFlinkSqlType(e) + ">";
				}
			}
			return "ARRAY<STRING>";
		}
		if (val instanceof Map<?, ?> map) {
			StringJoiner fields = new StringJoiner(", ", "ROW<", ">");
			for (var e : map.entrySet()) {
				fields.add("`" + String.valueOf(e.getKey()).replace("`", "``") + "` "
						+ inferDynamicFlinkSqlType(e.getValue()));
			}
			return fields.toString();
		}
		return "STRING";
	}

	private static RuntimeDecision findDecisionBySlot(RuntimeModel model, int slot) {
		return model.decisions().stream().filter(d -> d.resultSlot() == slot).findFirst()
				.orElseThrow(() -> new IllegalArgumentException("No decision for slot " + slot));
	}

	private static Row collectSingleRow(TableEnvironment flink, String sql) throws Exception {
		List<Row> rows = collectAllRows(flink, sql);
		if (rows.size() != 1) {
			throw new IllegalStateException("Expected 1 Flink SQL result row, got " + rows.size());
		}
		return rows.get(0);
	}

	private static String formatTimestamp(LocalDateTime ldt) {
		String s = ldt.toString().replace('T', ' ');
		return (ldt.getSecond() == 0 && ldt.getNano() == 0) ? s + ":00" : s;
	}

	private static List<Row> collectAllRows(TableEnvironment flink, String sql) throws Exception {
		for (int attempt = 0; attempt < 2; attempt++) {
			List<Row> rows = new ArrayList<>();
			try (CloseableIterator<Row> it = flink.executeSql(sql).collect()) {
				while (it.hasNext()) {
					rows.add(it.next());
				}
				return rows;
			} catch (Throwable t) {
				if (attempt == 0 && isTransientRestInitError(t)) {
					Thread.sleep(200);
					continue;
				}
				if (Boolean.getBoolean("tck.debugFlinkSql")) {
					System.err
							.println("=== FLINK SQL ERROR ===\n" + t.getMessage() + "\n--- SQL ---\n" + sql + "\n===");
				}
				String preview = sql.length() > 800 ? sql.substring(0, 800) + "..." : sql;
				throw new IllegalStateException(t.getMessage() + " | SQL: " + preview.replace('\n', ' '), t);
			}
		}
		throw new IllegalStateException("Unreachable");
	}

	private static boolean isTransientRestInitError(Throwable t) {
		for (Throwable cur = t; cur != null; cur = cur.getCause()) {
			String msg = cur.getMessage();
			if (msg != null && (msg.contains("Error while waiting for job to be initialized")
					|| msg.contains("RestClientException"))) {
				return true;
			}
		}
		return false;
	}
}
