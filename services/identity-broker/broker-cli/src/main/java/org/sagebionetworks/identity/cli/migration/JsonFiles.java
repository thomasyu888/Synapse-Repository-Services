package org.sagebionetworks.identity.cli.migration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * The migration's files: pretty JSON, written whole (a temporary file, then a rename), and the manifest with a
 * {@code .sha256} beside it, as SnapshotFiles does for the identity snapshot.
 */
public final class JsonFiles {

	public static final String SHA256_SUFFIX = ".sha256";

	static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

	private JsonFiles() {
	}

	public static ObjectMapper mapper() {
		return MAPPER;
	}

	public static byte[] serialize(Object value) {
		try {
			return (MAPPER.writeValueAsString(value) + "\n").getBytes(StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** @return the SHA-256 of the bytes written */
	public static String write(Path file, Object value) {
		byte[] bytes = serialize(value);
		try {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.write(tmp, bytes);
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			throw new UncheckedIOException("Could not write " + file, e);
		}
		return sha256Hex(bytes);
	}

	/** Writes the file and {@code file.sha256}; @return the SHA-256 */
	public static String writeWithSha256(Path file, Object value) {
		String sha = write(file, value);
		try {
			Files.writeString(sha256Path(file), sha + "\n", StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException("Could not write " + sha256Path(file), e);
		}
		return sha;
	}

	public static <T> T read(Path file, Class<T> type) {
		try {
			return MAPPER.readValue(Files.readAllBytes(file), type);
		} catch (IOException e) {
			throw new IllegalStateException("Could not read " + file + ": " + e.getMessage(), e);
		}
	}

	/** A file read back with the SHA-256 of its bytes. */
	public record Verified<T>(T value, String sha256) {
	}

	/**
	 * Reads a file and checks it against its {@code .sha256}.
	 *
	 * @throws IllegalStateException when it was changed after it was written
	 */
	public static <T> Verified<T> readVerified(Path file, Class<T> type) {
		try {
			if (!Files.exists(file)) {
				throw new IllegalStateException("Missing " + file + ": run index first");
			}
			byte[] bytes = Files.readAllBytes(file);
			String actual = sha256Hex(bytes);
			Path shaFile = sha256Path(file);
			if (!Files.exists(shaFile)) {
				throw new IllegalStateException("Missing " + shaFile);
			}
			String recorded = Files.readString(shaFile, StandardCharsets.UTF_8).trim().split("\\s+")[0].toLowerCase();
			if (!recorded.equals(actual)) {
				throw new IllegalStateException(file + " does not match its SHA-256: recorded " + recorded + ", actual "
						+ actual + ". Run index again rather than editing it.");
			}
			return new Verified<>(MAPPER.readValue(bytes, type), actual);
		} catch (IOException e) {
			throw new IllegalStateException("Could not read " + file + ": " + e.getMessage(), e);
		}
	}

	public static Path sha256Path(Path file) {
		return file.resolveSibling(file.getFileName().toString() + SHA256_SUFFIX);
	}

	public static String sha256Hex(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
