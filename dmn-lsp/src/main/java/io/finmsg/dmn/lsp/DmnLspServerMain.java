package io.finmsg.dmn.lsp;

import java.io.IOException;

/**
 * Entry point for the standalone {@code dmn-lsp} stdio Language Server.
 */
public final class DmnLspServerMain {

	private DmnLspServerMain() {
	}

	public static void main(String[] args) throws IOException {
		int exitCode = new DmnLspServer(System.in, System.out).run();
		if (exitCode != 0) {
			System.exit(exitCode);
		}
	}
}
