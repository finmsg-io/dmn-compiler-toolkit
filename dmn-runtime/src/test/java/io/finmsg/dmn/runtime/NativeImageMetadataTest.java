package io.finmsg.dmn.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * Verifies that {@code dmn-runtime} ships valid GraalVM Native Image
 * reachability metadata under
 * {@code META-INF/native-image/io.finmsg.dmn/dmn-runtime/} (R14-03 / IDEA-021
 * Phase 3).
 */
class NativeImageMetadataTest {

	private static final String BASE = "/META-INF/native-image/io.finmsg.dmn/dmn-runtime/";

	@Test
	void nativeImagePropertiesArePackagedAndInitializeRuntimeAtBuildTime() throws Exception {
		try (InputStream in = NativeImageMetadataTest.class.getResourceAsStream(BASE + "native-image.properties")) {
			assertNotNull(in, "Missing native-image.properties on classpath");
			Properties props = new Properties();
			props.load(in);
			String args = props.getProperty("Args", "");
			assertTrue(args.contains("--initialize-at-build-time="), "Expected build-time initialization flag");
			assertTrue(args.contains("io.finmsg.dmn.runtime"), "Expected io.finmsg.dmn.runtime in build-time init");
			assertTrue(args.contains("io.finmsg.dmn.ir"), "Expected io.finmsg.dmn.ir in build-time init");
		}
	}

	@Test
	void reachabilityMetadataJsonIsPackagedAndWellFormed() throws Exception {
		try (InputStream in = NativeImageMetadataTest.class.getResourceAsStream(BASE + "reachability-metadata.json")) {
			assertNotNull(in, "Missing reachability-metadata.json on classpath");
			String json = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
			assertTrue(json.startsWith("{") && json.endsWith("}"), "reachability-metadata.json must be a JSON object");
			assertTrue(json.contains("\"reflection\""), "Expected reflection section");
			assertTrue(json.contains("io.finmsg.dmn.runtime.ExternalJavaPolicy"),
					"Expected ExternalJavaPolicy metadata");
			assertTrue(json.contains("io.finmsg.dmn.runtime.RuntimeContextValue"),
					"Expected RuntimeContextValue metadata");
			assertTrue(json.contains("io.finmsg.dmn.runtime.RuntimeRangeValue"), "Expected RuntimeRangeValue metadata");
		}
	}
}
