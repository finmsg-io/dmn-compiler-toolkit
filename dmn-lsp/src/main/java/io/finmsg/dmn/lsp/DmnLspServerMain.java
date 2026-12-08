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

		// Capture the protocol stdout stream before redirecting System.out to
		// System.err
		// so stray log writes from compiler internals cannot corrupt JSON-RPC framing.
		java.io.PrintStream protocolOut = System.out;
		System.setOut(System.err);

		int exitCode = mcpMode
				? new DmnMcpServer(System.in, protocolOut, workspace, allowWrite).run()
				: new DmnLspServer(System.in, protocolOut).run();
		if (exitCode != 0) {
			System.exit(exitCode);
		}
	}
}
