package io.finmsg.dmn.benchmark.parity;

import java.math.BigDecimal;
import java.util.*;
import net.datafaker.Faker;

/**
 * Vendor-neutral 3-tier DMN 1.3 benchmark workloads for R14-01 / R14-02
 * (IDEA-016):
 * <ul>
 * <li>{@link #SMALL_TRAFFIC_VIOLATION}: Small decision-table workload</li>
 * <li>{@link #MEDIUM_ABIGONE}: Apache KIE {@code abigone.dmn} (86.5 KB, 21
 * decisions, 10 inputs)</li>
 * <li>{@link #BIG_CH11_LOAN_ORIGINATION}: OMG DMN Chapter 11 Loan Origination
 * (162 KB, 11 decisions, 10 BKMs)</li>
 * </ul>
 */
public enum CrossProviderWorkload {

	SMALL_TRAFFIC_VIOLATION("small-traffic-violation", "models/cross-provider/small-traffic-violation.dmn",
			"Violation Points"), MEDIUM_ABIGONE("medium-abigone", "models/cross-provider/medium-abigone.dmn",
					"rootDecision"), BIG_CH11_LOAN_ORIGINATION("big-ch11-loan-origination",
							"models/cross-provider/big-ch11-loan-origination.dmn", "Routing");

	private final String id;
	private final String resourcePath;
	private final String targetDecision;

	CrossProviderWorkload(String id, String resourcePath, String targetDecision) {
		this.id = id;
		this.resourcePath = resourcePath;
		this.targetDecision = targetDecision;
	}

	public String id() {
		return id;
	}

	public String resourcePath() {
		return resourcePath;
	}

	public String targetDecision() {
		return targetDecision;
	}

	public List<Map<String, Object>> generatePayloads(long seed, int count) {
		Faker faker = new Faker(new Random(seed));
		List<Map<String, Object>> payloads = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			payloads.add(switch (this) {
				case SMALL_TRAFFIC_VIOLATION -> generateTrafficPayload(faker);
				case MEDIUM_ABIGONE -> generateAbigonePayload(faker);
				case BIG_CH11_LOAN_ORIGINATION -> generateCh11Payload(faker);
			});
		}
		return payloads;
	}

	private static Map<String, Object> generateTrafficPayload(Faker faker) {
		int speedLimit = faker.options().option(30, 50, 65, 70, 80);
		int delta = faker.number().numberBetween(-10, 45);
		Map<String, Object> inputs = new LinkedHashMap<>();
		inputs.put("Speed", BigDecimal.valueOf(speedLimit + delta));
		inputs.put("SpeedLimit", BigDecimal.valueOf(speedLimit));
		return inputs;
	}

	private static Map<String, Object> generateAbigonePayload(Faker faker) {
		Map<String, Object> inputs = new LinkedHashMap<>();
		for (int idx = 1; idx <= 10; idx++) {
			inputs.put("input_" + idx, faker.bool().bool());
		}
		return inputs;
	}

	private static Map<String, Object> generateCh11Payload(Faker faker) {
		Map<String, Object> monthly = new LinkedHashMap<>();
		monthly.put("Income", BigDecimal.valueOf(faker.number().numberBetween(3000, 18000)));
		monthly.put("Repayments", BigDecimal.valueOf(faker.number().numberBetween(0, 3000)));
		monthly.put("Expenses", BigDecimal.valueOf(faker.number().numberBetween(1000, 5000)));

		Map<String, Object> applicant = new LinkedHashMap<>();
		applicant.put("Age", BigDecimal.valueOf(faker.number().numberBetween(18, 72)));
		applicant.put("MartitalStatus", faker.options().option("S", "M"));
		applicant.put("EmploymentStatus", faker.options().option("EMPLOYED", "SELF-EMPLOYED", "STUDENT", "UNEMPLOYED"));
		applicant.put("ExistingCustomer", faker.bool().bool());
		applicant.put("Monthly", monthly);

		Map<String, Object> bureau = new LinkedHashMap<>();
		bureau.put("Bankrupt", faker.number().numberBetween(0, 10) == 0);
		bureau.put("CreditScore", BigDecimal.valueOf(faker.number().numberBetween(500, 820)));

		Map<String, Object> product = new LinkedHashMap<>();
		product.put("ProductType", faker.options().option("STANDARD LOAN", "SPECIAL LOAN"));
		product.put("Rate", BigDecimal.valueOf(faker.number().numberBetween(25, 85), 3));
		product.put("Term", BigDecimal.valueOf(faker.options().option(12, 24, 36, 48, 60)));
		product.put("Amount", BigDecimal.valueOf(faker.number().numberBetween(10000, 500000)));

		Map<String, Object> inputs = new LinkedHashMap<>();
		inputs.put("Applicant data", applicant);
		inputs.put("Bureau data", bureau);
		inputs.put("Requested product", product);
		inputs.put("Supporting documents", faker.options().option("YES", "NO"));
		return inputs;
	}
}
