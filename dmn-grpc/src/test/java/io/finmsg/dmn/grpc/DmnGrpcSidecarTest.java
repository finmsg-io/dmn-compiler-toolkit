package io.finmsg.dmn.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import io.finmsg.dmn.compiler.DmnSource;
import io.finmsg.dmn.compiler.DmnSourceId;
import io.finmsg.dmn.compiler.FilesystemDmnModelResolver;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.dmnir.codec.DmnIrCanonicalizer;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end tests for {@link DmnGrpcSidecarMain} and
 * {@link DmnGrpcEvaluationService} over real loopback Netty HTTP/2 gRPC.
 */
class DmnGrpcSidecarTest {

	private static Path catalogDir() {
		Path candidate = Path.of("examples", "pattern-catalog");
		if (Files.isDirectory(candidate)) {
			return candidate;
		}
		return Path.of("..", "examples", "pattern-catalog").normalize();
	}

	@Test
	void servesMultiFileDecisionModelOverLoopbackNettyHttp2() throws Exception {
		Path modelPath = catalogDir().resolve("payment-routing-and-fees.decision");
		var models = DmnGrpcSidecarMain.loadModels(List.of(modelPath));
		var service = new DmnGrpcEvaluationService(models);

		Server server = DmnGrpcSidecarMain.startServer("127.0.0.1", 0, service);
		ManagedChannel channel = NettyChannelBuilder.forAddress("127.0.0.1", server.getPort()).usePlaintext().build();
		try {
			var stub = DmnEvaluationServiceGrpc.newBlockingStub(channel);
			Value order = DmnGrpcValueConverter.toProtoValue(Map.of("Amount", new BigDecimal("200000"), "Currency",
					"USD", "Country", "US", "Segment", "CORPORATE"));
			DmnEvaluationResponse response = stub
					.evaluate(DmnEvaluationRequest.newBuilder().putInputs("Order", order).build());

			assertThat(response.getErrorsList()).isEmpty();
			assertThat(DmnGrpcValueConverter.toJavaObject(response.getOutputsOrThrow("RoutingChannel")))
					.isEqualTo("SWIFT_WIRE");
			assertThat((BigDecimal) DmnGrpcValueConverter.toJavaObject(response.getOutputsOrThrow("SettlementFee")))
					.isEqualByComparingTo("300");

			// Unknown model returns structured error without crashing Netty
			DmnEvaluationResponse missing = stub
					.evaluate(DmnEvaluationRequest.newBuilder().setModelName("NoSuchModel").build());
			assertThat(missing.getErrorsList()).hasSize(1);
			assertThat(missing.getErrors(0).getCode()).isEqualTo("MODEL_NOT_FOUND");
		} finally {
			channel.shutdownNow();
			channel.awaitTermination(5, TimeUnit.SECONDS);
			server.shutdownNow();
			server.awaitTermination(5, TimeUnit.SECONDS);
		}
	}

	@Test
	void servesPortableDmnIrV1ArtifactAndPassesSelfTest(@TempDir Path tempDir) throws Exception {
		Path dir = catalogDir();
		Path dslPath = dir.resolve("tiered-fee-schedule.decision");
		DmnSource source = new DmnSource(DmnSourceId.of(dslPath.toUri().toString()), Files.readAllBytes(dslPath));
		var produced = new DmnIrScalarProducer().produce(source, new FilesystemDmnModelResolver(dir));
		Path dmnirPath = tempDir.resolve("tiered-fee-schedule.dmnir");
		Files.write(dmnirPath, DmnIrCanonicalizer.canonicalBytes(produced.artifact()));

		// 1. CLI --self-test against portable .dmnir returns exit code 0
		assertThat(DmnGrpcSidecarMain.run(new String[]{"--model", dmnirPath.toString(), "--self-test"})).isEqualTo(0);

		// 2. Real loopback Netty HTTP/2 evaluation of portable .dmnir
		var models = DmnGrpcSidecarMain.loadModels(List.of(dmnirPath));
		Server server = DmnGrpcSidecarMain.startServer("127.0.0.1", 0, new DmnGrpcEvaluationService(models));
		ManagedChannel channel = NettyChannelBuilder.forAddress("127.0.0.1", server.getPort()).usePlaintext().build();
		try {
			var stub = DmnEvaluationServiceGrpc.newBlockingStub(channel);
			DmnEvaluationResponse response = stub.evaluate(DmnEvaluationRequest.newBuilder()
					.putInputs("Amount", DmnGrpcValueConverter.toProtoValue(new BigDecimal("200000")))
					.putInputs("Segment", DmnGrpcValueConverter.toProtoValue("CORPORATE")).build());
			assertThat(response.getErrorsList()).isEmpty();
			assertThat((BigDecimal) DmnGrpcValueConverter.toJavaObject(response.getOutputsOrThrow("FinalFee")))
					.isEqualByComparingTo("300");
		} finally {
			channel.shutdownNow();
			channel.awaitTermination(5, TimeUnit.SECONDS);
			server.shutdownNow();
			server.awaitTermination(5, TimeUnit.SECONDS);
		}
	}
}
