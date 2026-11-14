package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class JsonFilesTest {

	@TempDir
	Path dir;

	@Test
	public void testRoundTripWithSha256() throws Exception {
		Manifest m = Fixtures.manifest();
		Path file = dir.resolve("syn100/manifest.json");

		String sha = JsonFiles.writeWithSha256(file, m);

		assertEquals(sha + "\n", Files.readString(JsonFiles.sha256Path(file)));
		assertEquals(sha, JsonFiles.sha256Hex(Files.readAllBytes(file)));
		JsonFiles.Verified<Manifest> read = JsonFiles.readVerified(file, Manifest.class);
		assertEquals(m, read.value());
		assertEquals(sha, read.sha256());
	}

	@Test
	public void testEditedManifestIsRefused() throws Exception {
		Path file = dir.resolve("manifest.json");
		JsonFiles.writeWithSha256(file, Fixtures.manifest());
		Files.writeString(file, Files.readString(file).replace("participants.csv", "other.csv"));

		IllegalStateException e = assertThrows(IllegalStateException.class, () -> JsonFiles.readVerified(file, Manifest.class));

		assertTrue(e.getMessage().contains("does not match its SHA-256"), e.getMessage());
	}

	@Test
	public void testMissingManifest() {
		IllegalStateException e = assertThrows(IllegalStateException.class,
				() -> JsonFiles.readVerified(dir.resolve("manifest.json"), Manifest.class));
		assertTrue(e.getMessage().contains("run index first"), e.getMessage());
	}
}
