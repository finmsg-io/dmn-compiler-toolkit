package io.finmsg.dmn.compiler.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Verifies that {@code dmn-compiler} packages GraalVM Native Image metadata for
 * the standalone {@code dmnc} CLI ({@code R14-04} / {@code IDEA-021} Phase 1).
 */
class DmncNativeMetadataTest {

	@Test
	void nativeImageMetadataIsPackagedAndEnforcesNoFallback() throws Exception {
		String base = "/META-INF/native-image/io.finmsg.dmn/dmn-compiler/";
		try (InputStream propsIn = getClass().getResourceAsStream(base + "native-image.properties");
				InputStream metaIn = getClass().getResourceAsStream(base + "reachability-metadata.json")) {
			assertThat(propsIn).as("native-image.properties on classpath").isNotNull();
			assertThat(metaIn).as("reachability-metadata.json on classpath").isNotNull();

			String props = new String(propsIn.readAllBytes(), StandardCharsets.UTF_8);
			assertThat(props).contains("--no-fallback");

			String meta = new String(metaIn.readAllBytes(), StandardCharsets.UTF_8);
			assertThat(meta).contains("io.finmsg.dmn.compiler.cli.DmnDslCli");
		}
	}
}
