package org.sagebionetworks.identity.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Writes and reads {@code snapshot.json} and {@code snapshot.json.sha256}.
 * The bytes are deterministic for a given set of users (users sorted by id,
 * emails and bindings sorted), and the SHA-256 is of the exact file bytes.
 */
public final class SnapshotFiles {

	public static final String SHA256_SUFFIX = ".sha256";

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.enable(SerializationFeature.INDENT_OUTPUT)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

	private SnapshotFiles() {
	}

	/** The users in a canonical order, so the same data always gives the same bytes. */
	public static Snapshot canonical(Snapshot s) {
		List<SnapshotUser> users = new ArrayList<>();
		for (SnapshotUser u : s.users()) {
			List<String> emails = u.emails() == null ? List.of() : u.emails().stream().sorted().toList();
			List<SnapshotUser.OidcBinding> bindings = u.oidcBindings() == null ? List.of()
					: u.oidcBindings().stream()
							.sorted(Comparator.comparing(SnapshotUser.OidcBinding::provider)
									.thenComparing(SnapshotUser.OidcBinding::subject))
							.toList();
			users.add(new SnapshotUser(u.synapseUserId(), u.userName(), u.primaryEmail(), emails, bindings));
		}
		users.sort(Comparator.comparing((SnapshotUser u) -> Long.parseLong(u.synapseUserId())));
		return new Snapshot(s.createdOn(), s.source(), users);
	}

	public static byte[] serialize(Snapshot s) {
		try {
			String json = MAPPER.writeValueAsString(canonical(s)) + "\n";
			return json.getBytes(StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	public static Snapshot parse(byte[] bytes) {
		try {
			return MAPPER.readValue(bytes, Snapshot.class);
		} catch (IOException e) {
			throw new IllegalArgumentException("Not a snapshot file: " + e.getMessage(), e);
		}
	}

	public static String sha256Hex(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * Write {@code out} and {@code out.sha256}.
	 *
	 * @return the SHA-256 hex of the written bytes
	 */
	public static String write(Path out, Snapshot s) throws IOException {
		byte[] bytes = serialize(s);
		String sha = sha256Hex(bytes);
		Files.write(out, bytes);
		Files.writeString(sha256Path(out), sha + "\n", StandardCharsets.UTF_8);
		return sha;
	}

	public static Path sha256Path(Path snapshot) {
		return snapshot.resolveSibling(snapshot.getFileName().toString() + SHA256_SUFFIX);
	}

	/** A snapshot read back, with the SHA-256 of its bytes. */
	public record Verified(Snapshot snapshot, String sha256) {
	}

	/**
	 * Read a snapshot and check it against its {@code .sha256} file.
	 *
	 * @throws IllegalStateException when the file was changed after export
	 */
	public static Verified readVerified(Path snapshot) throws IOException {
		byte[] bytes = Files.readAllBytes(snapshot);
		String actual = sha256Hex(bytes);
		Path shaFile = sha256Path(snapshot);
		if (!Files.exists(shaFile)) {
			throw new IllegalStateException("Missing " + shaFile);
		}
		String recorded = Files.readString(shaFile, StandardCharsets.UTF_8).trim().split("\\s+")[0].toLowerCase();
		if (!recorded.equals(actual)) {
			throw new IllegalStateException("Snapshot " + snapshot + " does not match its SHA-256: recorded " + recorded
					+ ", actual " + actual);
		}
		return new Verified(parse(bytes), actual);
	}
}
