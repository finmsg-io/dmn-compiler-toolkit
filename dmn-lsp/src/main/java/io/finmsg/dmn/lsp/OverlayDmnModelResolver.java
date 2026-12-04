package io.finmsg.dmn.lsp;

import io.finmsg.dmn.compiler.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * {@link DmnModelResolver} that checks unsaved in-memory editor overlays first
 * and falls back to workspace filesystem files for cross-file imports.
 */
final class OverlayDmnModelResolver implements DmnModelResolver {
	private final Map<DmnSourceId, DmnSource> overlays;
	private final Optional<FilesystemDmnModelResolver> fsFallback;

	OverlayDmnModelResolver(Map<DmnSourceId, DmnSource> overlays, Path workspaceDir) {
		this.overlays = Map.copyOf(overlays);
		this.fsFallback = workspaceDir != null && Files.isDirectory(workspaceDir)
				? Optional.of(new FilesystemDmnModelResolver(workspaceDir))
				: Optional.empty();
	}

	@Override
	public DmnResolutionResult resolve(DmnImportRequest request) {
		// 1. Direct resolved-location match in unsaved overlays
		if (request.resolvedLocation().isPresent()) {
			DmnSource hit = overlays.get(request.resolvedLocation().get());
			if (hit != null) {
				return DmnResolutionResult.resolved(request, hit);
			}
		}
		// 2. Relative URI resolution against importer URI in unsaved overlays
		if (request.location() != null && !request.location().isBlank()) {
			try {
				DmnSourceId resolved = request.importer().resolve(request.location());
				DmnSource hit = overlays.get(resolved);
				if (hit != null) {
					return DmnResolutionResult.resolved(request, hit);
				}
			} catch (IllegalArgumentException ignored) {
				// Non-URI sourceId; fall through
			}
		}
		// 3. Fallback to filesystem workspace directory
		if (fsFallback.isPresent()) {
			return fsFallback.get().resolve(request);
		}
		return DmnResolutionResult.missing(request);
	}
}
