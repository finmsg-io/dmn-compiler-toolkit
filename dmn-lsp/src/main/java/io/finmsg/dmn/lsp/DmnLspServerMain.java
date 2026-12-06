package io.finmsg.dmn.lsp;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Entry point for the standalone {@code dmn-lsp} stdio Language Server and
 * bounded Model Context Protocol (MCP) server ({@code --mcp}).
 */
public final class DmnLspServerMain {

	private DmnLspServerMain() {
	}

	public static void main(String[] args) throws IOException {
		boolean mcpMode = false;
		boolean allowWrite = false;
		Path workspace = Path.of(".").toAbsolutePath().normalize();

		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
				case "--mcp" -> mcpMode = true;
				case "--allow-write" -> allowWrite = true;
				case "--workspace" -> {
					if (i + 1 >= args.length) {
						System.err.println("Missing path after --workspace");
						System.exit(2);
					}
					workspace = Path.of(args[++i]).toAbsolutePath().normalize();
				}
				default -> {
					System.err.println("Unknown argument: " + args[i]);
					System.exit(2);
				}
			}
		}

		int exitCode = mcpMode
				? new DmnMcpServer(System.in, System.out, workspace, allowWrite).run()
				: new DmnLspServer(System.in, System.out).run();
		if (exitCode != 0) {
			System.exit(exitCode);
		}
	}
}
