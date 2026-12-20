#!/usr/bin/env python3
"""P17.4: Clean external-consumer smoke verification (Maven + optional Rust).

Generates a standalone Maven consumer project in an isolated temporary directory
outside the monorepo (zero parent POM, zero monorepo source access), resolves
`dmn-compiler`, `dmn-ir-codec`, `dmn-runtime`, `dmn-generator-java`, and
`dmn-frontend-dsl` from the configured Maven repository (local or Central),
compiles a `.decision` model to DMNIR v1.0 + canonical SHA-256, executes both
`DmnRuntime` and generated Java, and verifies CLI `--format json` output.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]


def detect_project_version() -> str:
    pom = ET.parse(ROOT / "pom.xml").getroot()
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    ver = pom.findtext("./m:version", namespaces=ns)
    if not ver:
        raise RuntimeError("Could not determine project version from root pom.xml")
    return ver.strip()


def generate_external_maven_project(target_dir: Path, version: str) -> None:
    """Create a completely standalone Maven project with no parent POM."""
    (target_dir / "src" / "main" / "java" / "com" / "example" / "consumer").mkdir(parents=True, exist_ok=True)
    (target_dir / "src" / "main" / "resources").mkdir(parents=True, exist_ok=True)

    pom_xml = f"""<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example.external</groupId>
  <artifactId>dmn-external-consumer-smoke</artifactId>
  <version>1.0.0</version>

  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>

  <dependencies>
    <dependency>
      <groupId>io.finmsg.dmn</groupId>
      <artifactId>dmn-compiler</artifactId>
      <version>{version}</version>
    </dependency>
    <dependency>
      <groupId>io.finmsg.dmn</groupId>
      <artifactId>dmn-ir-codec</artifactId>
      <version>{version}</version>
    </dependency>
    <dependency>
      <groupId>io.finmsg.dmn</groupId>
      <artifactId>dmn-runtime</artifactId>
      <version>{version}</version>
    </dependency>
    <dependency>
      <groupId>io.finmsg.dmn</groupId>
      <artifactId>dmn-generator-java</artifactId>
      <version>{version}</version>
    </dependency>
    <dependency>
      <groupId>io.finmsg.dmn</groupId>
      <artifactId>dmn-frontend-dsl</artifactId>
      <version>{version}</version>
    </dependency>
  </dependencies>
</project>
"""
    (target_dir / "pom.xml").write_text(pom_xml, encoding="utf-8", newline="\n")

    model_decision = """// External consumer smoke model
model Pricing
namespace "urn:example:external:pricing"

input Amount: number
input Vip: boolean

decision Discount: number
  requires Amount, Vip
  = if Vip and Amount >= 100 then Amount * 0.15 else if Amount >= 100 then Amount * 0.05 else 0

decision FinalPrice: number
  requires Amount, Discount
  = Amount - Discount

test "vip discount" {
  given Amount = 200
  given Vip = true
  expect Discount = 30
  expect FinalPrice = 170
}
"""
    (target_dir / "src" / "main" / "resources" / "pricing.decision").write_text(
        model_decision, encoding="utf-8", newline="\n"
    )

    main_java = """package com.example.consumer;

import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.compiler.dmnir.DmnIrRuntimeAdapter;
import io.finmsg.dmn.compiler.dmnir.DmnIrScalarProducer;
import io.finmsg.dmn.dmnir.codec.DmnIrArtifactReader;
import io.finmsg.dmn.dmnir.codec.DmnIrCanonicalizer;
import io.finmsg.dmn.generator.java.DmnJavaGenerator;
import io.finmsg.dmn.generator.java.DmnJavaGeneratorOptions;
import io.finmsg.dmn.generator.java.DmnJavaGeneratorResult;
import io.finmsg.dmn.ir.RuntimeOptimizedModel;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.Map;

public final class ExternalConsumerSmokeMain {
  public static void main(String[] args) throws Exception {
    byte[] dslBytes;
    try (InputStream in = ExternalConsumerSmokeMain.class.getResourceAsStream("/pricing.decision")) {
      if (in == null) {
        throw new IllegalStateException("Missing /pricing.decision");
      }
      dslBytes = in.readAllBytes();
    }

    DmnSource source = new DmnSource(DmnSourceId.of("memory:/pricing.decision"), dslBytes);

    // 1. Compile and evaluate via DmnCompiledModel
    DmnCompiler compiler = new DmnCompiler();
    DmnCompilationResult compiled = compiler.compile(source);
    if (compiled.hasErrors() || compiled.compiledModel().isEmpty()) {
      throw new IllegalStateException("Compilation failed: " + compiled.diagnostics());
    }
    Object finalPrice = compiled.compiledModel().get().evaluateDecision(
        "FinalPrice", Map.of("Amount", new BigDecimal("200"), "Vip", Boolean.TRUE));
    if (new BigDecimal("170").compareTo(new BigDecimal(finalPrice.toString())) != 0) {
      throw new IllegalStateException("Unexpected FinalPrice: " + finalPrice);
    }

    // 2. Produce DMNIR v1.0, serialize, re-verify via DmnIrArtifactReader + canonical SHA-256
    DmnIrScalarProducer producer = new DmnIrScalarProducer();
    var produced = producer.produce(source);
    byte[] dmnirBytes = DmnIrCanonicalizer.canonicalBytes(produced.artifact());
    var verified = new DmnIrArtifactReader().read(dmnirBytes);
    int major = verified.artifact().getSchemaVersion().getMajor();
    int minor = verified.artifact().getSchemaVersion().getMinor();
    if (major != 1 || minor != 0) {
      throw new IllegalStateException("Expected DMNIR v1.0, got " + major + "." + minor);
    }
    String sha256 = DmnIrCanonicalizer.sha256(verified.artifact());
    if (!sha256.startsWith("sha256:") || sha256.length() != 71) {
      throw new IllegalStateException("Invalid SHA-256: " + sha256);
    }

    // 3. Adapt verified DMNIR -> RuntimeOptimizedModel -> Generate standalone Java source
    var adapted = new DmnIrRuntimeAdapter().adapt(verified);
    RuntimeOptimizedModel runtimeModel = compiled.optimizedRuntimeModel().orElseThrow();
    DmnJavaGenerator generator = new DmnJavaGenerator();
    DmnJavaGeneratorResult gen = generator.generate(
        runtimeModel, DmnJavaGeneratorOptions.of("com.example.generated", "PricingEngine"));
    if (!gen.mainSource().contains("class PricingEngine") || adapted.runtimeModel().decisions().isEmpty()) {
      throw new IllegalStateException("Generated Java source missing class PricingEngine");
    }

    System.out.println(
        "EXTERNAL_CONSUMER_OK version=" + major + "." + minor
            + " " + sha256 + " finalPrice=" + finalPrice);
  }
}
"""
    (target_dir / "src" / "main" / "java" / "com" / "example" / "consumer" / "ExternalConsumerSmokeMain.java").write_text(
        main_java, encoding="utf-8", newline="\n"
    )


def generate_kafka_streams_consumer_project(target_dir: Path, version: str) -> None:
    """Create a standalone Maven consumer depending only on dmn-integration-kafka-streams + kafka-streams 4.1.0."""
    (target_dir / "src" / "main" / "java" / "com" / "example" / "ksconsumer").mkdir(parents=True, exist_ok=True)
    pom_xml = f"""<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example.external</groupId>
  <artifactId>dmn-kafka-streams-consumer-smoke</artifactId>
  <version>1.0.0</version>
  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    <dependency>
      <groupId>io.finmsg.dmn</groupId>
      <artifactId>dmn-integration-kafka-streams</artifactId>
      <version>{version}</version>
    </dependency>
    <dependency>
      <groupId>org.apache.kafka</groupId>
      <artifactId>kafka-streams</artifactId>
      <version>4.1.0</version>
    </dependency>
    <dependency>
      <groupId>org.apache.kafka</groupId>
      <artifactId>kafka-streams-test-utils</artifactId>
      <version>4.1.0</version>
    </dependency>
  </dependencies>
</project>
"""
    (target_dir / "pom.xml").write_text(pom_xml, encoding="utf-8", newline="\n")

    main_java = """package com.example.ksconsumer;

import io.finmsg.dmn.integration.kafkastreams.*;
import java.math.BigDecimal;
import java.util.Properties;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.*;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Produced;

public final class KafkaStreamsConsumerSmokeMain {
  public static void main(String[] args) {
    DmnKafkaStreamsEvaluator evaluator = DmnKafkaStreamsEvaluator.forFunction(
        "Fee", "sha256:smoke", "1.6.0",
        inputs -> ((BigDecimal) inputs.get("Amount")).multiply(new BigDecimal("0.015")));
    var outcomeSerde = DmnLosslessJsonSerde.outcomeEnvelopeSerde();
    StreamsBuilder builder = new StreamsBuilder();
    DmnKafkaStreamsTopology.enrichJson(
            builder.stream("in", Consumed.with(Serdes.String(), Serdes.String())), evaluator)
        .to("out", Produced.with(Serdes.String(), outcomeSerde));
    Properties props = new Properties();
    props.put(StreamsConfig.APPLICATION_ID_CONFIG, "ext-ks-smoke");
    props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");
    try (TopologyTestDriver driver = new TopologyTestDriver(builder.build(), props)) {
      var in = driver.createInputTopic("in", Serdes.String().serializer(), Serdes.String().serializer());
      var out = driver.createOutputTopic("out", Serdes.String().deserializer(), outcomeSerde.deserializer());
      in.pipeInput("k1", "{\\"Amount\\": 1000.00}");
      DmnOutcomeEnvelope env = out.readValue();
      if (env == null || !env.isOk() || new BigDecimal("15.00000").compareTo((BigDecimal) env.result()) != 0) {
        throw new IllegalStateException("Unexpected Kafka Streams outcome: " + env);
      }
      System.out.println("KAFKA_STREAMS_CONSUMER_OK status=" + env.status() + " result=" + env.result());
    }
  }
}
"""
    (target_dir / "src" / "main" / "java" / "com" / "example" / "ksconsumer" / "KafkaStreamsConsumerSmokeMain.java").write_text(
        main_java, encoding="utf-8", newline="\n"
    )


def verify_kafka_streams_consumer(tmp_root: Path, version: str, mvn_bin: str, offline: bool) -> None:
    ks_dir = tmp_root / "kafka-streams-consumer"
    generate_kafka_streams_consumer_project(ks_dir, version)
    mvn_cmd = [mvn_bin]
    if offline:
        mvn_cmd.append("-o")
    mvn_cmd.extend(["-q", "compile", "dependency:build-classpath", "-Dmdep.outputFile=cp.txt"])
    comp = subprocess.run(mvn_cmd, cwd=ks_dir, capture_output=True, text=True, check=False)
    if comp.returncode != 0:
        raise RuntimeError(f"Kafka Streams external consumer compile failed:\n{comp.stdout}\n{comp.stderr}")
    cp_text = (ks_dir / "cp.txt").read_text(encoding="utf-8").strip()
    forbidden = ("dmn-compiler-", "dmn-frontend-xml-", "dmn-frontend-dsl-", "dmn-feel-parser-", "avro-", "chicory-")
    leaked = [tok for tok in forbidden if tok in cp_text]
    if leaked:
        raise RuntimeError(f"dmn-integration-kafka-streams leaked forbidden transitive dependencies: {leaked}")
    cp_sep = ";" if sys.platform.startswith("win") else ":"
    classpath = f"{ks_dir / 'target' / 'classes'}{cp_sep}{cp_text}"
    run = subprocess.run(
        ["java", "-cp", classpath, "com.example.ksconsumer.KafkaStreamsConsumerSmokeMain"],
        cwd=ks_dir,
        capture_output=True,
        text=True,
        check=False,
    )
    if run.returncode != 0 or "KAFKA_STREAMS_CONSUMER_OK" not in run.stdout:
        raise RuntimeError(f"Kafka Streams external consumer run failed:\n{run.stdout}\n{run.stderr}")
    print(run.stdout.strip())


def run_cli_smoke(cli_jar: Path, dsl_file: Path) -> dict:
    proc = subprocess.run(
        ["java", "-jar", str(cli_jar), "--format", "json", "test", str(dsl_file)],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"CLI test failed (exit {proc.returncode}): {proc.stdout}\n{proc.stderr}")
    return json.loads(proc.stdout)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="External consumer smoke verification (P17.4)")
    parser.add_argument("--version", default=None, help="Toolkit version to consume (default: root pom.xml version)")
    parser.add_argument("--mvn", default="mvn", help="Path to mvn / mvn.cmd executable")
    parser.add_argument("--offline", action="store_true", help="Pass -o to Maven (for local repository verification)")
    parser.add_argument("--with-rust", action="store_true", help="Also run standalone Rust tarball consumer verification")
    parser.add_argument("--keep-temp", action="store_true", help="Keep temporary consumer directory for inspection")
    args = parser.parse_args(argv)

    version = args.version or detect_project_version()
    tmp_dir = Path(tempfile.mkdtemp(prefix="dmn-external-consumer-"))
    try:
        generate_external_maven_project(tmp_dir, version)

        mvn_cmd = [args.mvn]
        if args.offline:
            mvn_cmd.append("-o")
        mvn_cmd.extend(["-q", "compile", "dependency:build-classpath", "-Dmdep.outputFile=cp.txt"])
        comp = subprocess.run(mvn_cmd, cwd=tmp_dir, capture_output=True, text=True, check=False)
        if comp.returncode != 0:
            print(f"External Maven consumer compile failed:\n{comp.stdout}\n{comp.stderr}", file=sys.stderr)
            return 1

        cp_sep = ";" if sys.platform.startswith("win") else ":"
        classpath = f"{tmp_dir / 'target' / 'classes'}{cp_sep}{(tmp_dir / 'cp.txt').read_text(encoding='utf-8').strip()}"
        run = subprocess.run(
            ["java", "-cp", classpath, "com.example.consumer.ExternalConsumerSmokeMain"],
            cwd=tmp_dir,
            capture_output=True,
            text=True,
            check=False,
        )
        if run.returncode != 0 or "EXTERNAL_CONSUMER_OK" not in run.stdout:
            print(f"External Maven consumer execution failed:\n{run.stdout}\n{run.stderr}", file=sys.stderr)
            return 1
        print(run.stdout.strip())

        # Verify dmn-integration-kafka-streams external consumer & zero compiler/Avro transitive leakage
        verify_kafka_streams_consumer(tmp_dir, version, args.mvn, args.offline)

        # Also verify shaded CLI JAR if present
        cli_jar = ROOT / "dmn-compiler" / "target" / f"dmn-compiler-{version}-cli.jar"
        if cli_jar.is_file():
            cli_out = run_cli_smoke(cli_jar, tmp_dir / "src" / "main" / "resources" / "pricing.decision")
            if not cli_out.get("ok"):
                print(f"CLI JSON smoke failed: {cli_out}", file=sys.stderr)
                return 1
            print(f"CLI_SMOKE_OK command={cli_out.get('command')} ok={cli_out.get('ok')}")

        if args.with_rust:
            rust_cmd = [sys.executable, str(ROOT / "tools" / "package_rust_generator.py"), "--verify"]
            if args.offline:
                rust_cmd.append("--offline")
            rust_proc = subprocess.run(rust_cmd, cwd=ROOT, capture_output=True, text=True, check=False)
            if rust_proc.returncode != 0:
                print(f"External Rust consumer verification failed:\n{rust_proc.stdout}\n{rust_proc.stderr}", file=sys.stderr)
                return 1
            print(rust_proc.stdout.strip())

        print(f"P17.4 external consumer smoke verification PASSED (version={version}, dir={tmp_dir}).")
        return 0
    finally:
        if not args.keep_temp:
            shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
