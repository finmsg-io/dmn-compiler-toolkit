package io.finmsg.dmn.integration.kafkastreams;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Lock-free, thread-safe hot-reloadable {@link Supplier} of
 * {@link DmnKafkaStreamsEvaluator} instances (ADR-0023).
 *
 * <p>
 * Backed by an {@link AtomicReference}, allowing a Kafka Streams topology to
 * atomically swap between compiled models (e.g., {@code DmnRuntime},
 * {@link DmnWasmEvaluator}, {@link DmnRustFfmEvaluator}, or Generated Java)
 * from a compacted policy topic, config store, or file watcher without
 * restarting the stream threads or dropping records. Each emitted record
 * automatically carries the new evaluator's {@code dmn.model.digest} and
 * {@code dmn.model.version} headers.
 */
public final class DmnReloadableEvaluator implements Supplier<DmnKafkaStreamsEvaluator> {

	private final AtomicReference<DmnKafkaStreamsEvaluator> current;

	private DmnReloadableEvaluator(DmnKafkaStreamsEvaluator initial) {
		this.current = new AtomicReference<>(Objects.requireNonNull(initial, "initial"));
	}

	/**
	 * Creates a reloadable evaluator initialized with {@code initial}.
	 */
	public static DmnReloadableEvaluator of(DmnKafkaStreamsEvaluator initial) {
		return new DmnReloadableEvaluator(initial);
	}

	/**
	 * Returns the currently active immutable {@link DmnKafkaStreamsEvaluator}.
	 */
	@Override
	public DmnKafkaStreamsEvaluator get() {
		return current.get();
	}

	/**
	 * Atomically replaces the active evaluator and returns the previous instance.
	 */
	public DmnKafkaStreamsEvaluator reload(DmnKafkaStreamsEvaluator next) {
		return current.getAndSet(Objects.requireNonNull(next, "next"));
	}

	/**
	 * Convenience method returning the active canonical model digest.
	 */
	public String currentModelDigest() {
		return current.get().modelDigest();
	}

	/**
	 * Convenience method returning the active model version string.
	 */
	public String currentModelVersion() {
		return current.get().modelVersion();
	}
}
