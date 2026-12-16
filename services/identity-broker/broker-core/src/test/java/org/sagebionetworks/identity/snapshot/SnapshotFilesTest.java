package org.sagebionetworks.identity.snapshot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sagebionetworks.identity.snapshot.SnapshotUser.OidcBinding;

public class SnapshotFilesTest {

	static SnapshotUser alice() {
		return new SnapshotUser("12", "alice", "alice@example.org", List.of("b@example.org", "alice@example.org"),
				List.of(new OidcBinding("ORCID", "0000-0001"), new OidcBinding("GOOGLE_OAUTH_2_0", "g-1")));
	}

	static SnapshotUser bob() {
		return new SnapshotUser("3", "bob", "bob@example.org", List.of("bob@example.org"), List.of());
	}

	static Snapshot snapshot(List<SnapshotUser> users) {
		return new Snapshot("2026-11-13T12:00:00.000Z", "synapse db dev", users);
	}

	@Test
	public void testSerializationIsCanonical() {
		byte[] a = SnapshotFiles.serialize(snapshot(List.of(alice(), bob())));
		byte[] b = SnapshotFiles.serialize(snapshot(List.of(bob(), alice())));
		assertArrayEquals(a, b);
		Snapshot back = SnapshotFiles.parse(a);
		assertEquals("3", back.users().get(0).synapseUserId());
		assertEquals(List.of("alice@example.org", "b@example.org"), back.users().get(1).emails());
		assertEquals("GOOGLE_OAUTH_2_0", back.users().get(1).oidcBindings().get(0).provider());
	}

	@Test
	public void testSha256OfBytes() {
		// Known vector: SHA-256 of "abc".
		assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
				SnapshotFiles.sha256Hex("abc".getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	public void testWriteAndReadVerified(@TempDir Path dir) throws Exception {
		Path out = dir.resolve("snapshot.json");
		String sha = SnapshotFiles.write(out, snapshot(List.of(alice(), bob())));

		assertEquals(sha + "\n", Files.readString(dir.resolve("snapshot.json.sha256")));
		assertEquals(sha, SnapshotFiles.sha256Hex(Files.readAllBytes(out)));
		SnapshotFiles.Verified v = SnapshotFiles.readVerified(out);
		assertEquals(sha, v.sha256());
		assertEquals(2, v.snapshot().users().size());
	}

	@Test
	public void testTamperedSnapshotRefused(@TempDir Path dir) throws Exception {
		Path out = dir.resolve("snapshot.json");
		SnapshotFiles.write(out, snapshot(List.of(alice())));
		String edited = Files.readString(out).replace("alice@example.org\"", "mallory@example.org\"");
		Files.writeString(out, edited);
		assertThrows(IllegalStateException.class, () -> SnapshotFiles.readVerified(out));
	}

	@Test
	public void testMissingShaRefused(@TempDir Path dir) throws Exception {
		Path out = dir.resolve("snapshot.json");
		SnapshotFiles.write(out, snapshot(List.of(alice())));
		Files.delete(dir.resolve("snapshot.json.sha256"));
		assertThrows(IllegalStateException.class, () -> SnapshotFiles.readVerified(out));
	}
}
