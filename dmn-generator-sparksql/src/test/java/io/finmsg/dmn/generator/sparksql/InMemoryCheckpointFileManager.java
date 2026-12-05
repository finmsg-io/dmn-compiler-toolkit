package io.finmsg.dmn.generator.sparksql;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.fs.FSDataInputStream;
import org.apache.hadoop.fs.FileStatus;
import org.apache.hadoop.fs.Path;
import org.apache.hadoop.fs.PathFilter;
import org.apache.hadoop.fs.PositionedReadable;
import org.apache.hadoop.fs.Seekable;
import org.apache.spark.sql.execution.streaming.checkpointing.CheckpointFileManager;

/**
 * Pure-Java in-memory {@link CheckpointFileManager} for local Structured
 * Streaming tests so tests run deterministically on Windows/Linux/macOS without
 * requiring Hadoop {@code winutils.exe}.
 */
public final class InMemoryCheckpointFileManager implements CheckpointFileManager {

	private static final Map<String, byte[]> FILES = new ConcurrentHashMap<>();
	private static final Set<String> DIRS = ConcurrentHashMap.newKeySet();

	private final Path rootPath;

	public InMemoryCheckpointFileManager(Path path, Configuration hadoopConfiguration) {
		this.rootPath = path;
	}

	private static String norm(Path p) {
		String s = p.toUri().getPath();
		if (s == null || s.isEmpty()) {
			s = p.toString();
		}
		s = s.replace('\\', '/');
		while (s.length() > 1 && s.endsWith("/")) {
			s = s.substring(0, s.length() - 1);
		}
		return s;
	}

	@Override
	public CancellableFSDataOutputStream createAtomic(Path path, boolean overwriteIfPossible) {
		String key = norm(path);
		if (!overwriteIfPossible && FILES.containsKey(key)) {
			throw new UncheckedIOException(new IOException("File already exists: " + key));
		}
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		return new CancellableFSDataOutputStream(buffer) {
			private boolean cancelled;

			@Override
			public void cancel() {
				this.cancelled = true;
			}

			@Override
			public void close() throws IOException {
				super.close();
				if (!cancelled) {
					Path parent = path.getParent();
					if (parent != null) {
						mkdirs(parent);
					}
					FILES.put(key, buffer.toByteArray());
				}
			}
		};
	}

	@Override
	public FSDataInputStream open(Path path) {
		byte[] data = FILES.get(norm(path));
		if (data == null) {
			throw new UncheckedIOException(new FileNotFoundException(path.toString()));
		}
		return new FSDataInputStream(new SeekableByteArrayInputStream(data));
	}

	@Override
	public FileStatus[] list(Path path, PathFilter filter) {
		String dir = norm(path);
		String prefix = dir.endsWith("/") ? dir : dir + "/";
		List<FileStatus> statuses = new ArrayList<>();
		for (var entry : FILES.entrySet()) {
			String k = entry.getKey();
			if (k.startsWith(prefix) && !k.substring(prefix.length()).contains("/")) {
				Path child = new Path(path, k.substring(prefix.length()));
				if (filter.accept(child)) {
					statuses.add(new FileStatus(entry.getValue().length, false, 1, 4096, 0L, child));
				}
			}
		}
		for (String d : DIRS) {
			if (d.startsWith(prefix) && !d.substring(prefix.length()).contains("/")) {
				Path child = new Path(path, d.substring(prefix.length()));
				if (filter.accept(child)) {
					statuses.add(new FileStatus(0L, true, 1, 4096, 0L, child));
				}
			}
		}
		return statuses.toArray(FileStatus[]::new);
	}

	@Override
	public void mkdirs(Path path) {
		Path cur = path;
		while (cur != null) {
			DIRS.add(norm(cur));
			cur = cur.getParent();
		}
	}

	@Override
	public boolean exists(Path path) {
		String key = norm(path);
		return FILES.containsKey(key) || DIRS.contains(key);
	}

	@Override
	public void delete(Path path) {
		String key = norm(path);
		FILES.remove(key);
		DIRS.remove(key);
		String prefix = key + "/";
		FILES.keySet().removeIf(k -> k.startsWith(prefix));
		DIRS.removeIf(d -> d.startsWith(prefix));
	}

	@Override
	public boolean isLocal() {
		return true;
	}

	@Override
	public Path createCheckpointDirectory() {
		mkdirs(rootPath);
		return rootPath;
	}

	private static final class SeekableByteArrayInputStream extends InputStream
			implements
				Seekable,
				PositionedReadable {

		private final byte[] buf;
		private int pos;

		private SeekableByteArrayInputStream(byte[] buf) {
			this.buf = buf;
		}

		@Override
		public int read() {
			return pos < buf.length ? (buf[pos++] & 0xFF) : -1;
		}

		@Override
		public int read(byte[] b, int off, int len) {
			if (pos >= buf.length) {
				return -1;
			}
			int n = Math.min(len, buf.length - pos);
			System.arraycopy(buf, pos, b, off, n);
			pos += n;
			return n;
		}

		@Override
		public void seek(long pos) throws IOException {
			if (pos < 0 || pos > buf.length) {
				throw new IOException("Invalid seek position: " + pos);
			}
			this.pos = (int) pos;
		}

		@Override
		public long getPos() {
			return pos;
		}

		@Override
		public boolean seekToNewSource(long targetPos) {
			return false;
		}

		@Override
		public int read(long position, byte[] buffer, int offset, int length) {
			if (position < 0 || position >= buf.length) {
				return -1;
			}
			int n = (int) Math.min(length, buf.length - position);
			System.arraycopy(buf, (int) position, buffer, offset, n);
			return n;
		}

		@Override
		public void readFully(long position, byte[] buffer, int offset, int length) throws IOException {
			if (position < 0 || position + length > buf.length) {
				throw new IOException("EOF");
			}
			System.arraycopy(buf, (int) position, buffer, offset, length);
		}

		@Override
		public void readFully(long position, byte[] buffer) throws IOException {
			readFully(position, buffer, 0, buffer.length);
		}
	}
}
