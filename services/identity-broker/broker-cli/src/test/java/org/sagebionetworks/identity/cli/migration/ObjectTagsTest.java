package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

public class ObjectTagsTest {

	@Test
	public void testForCopy() {
		Manifest.LegacyFile f = Fixtures.manifest().files().get(0);

		Map<String, String> tags = ObjectTags.forCopy(f, "2026-11-14T12:00:00.000Z");

		assertEquals(Map.of("fileHandleId", "500", "createdBy", "7", "sourceBucket", "devdata.sagebase.org", "sourceKey",
				f.key(), "migratedAt", "2026-11-14T12:00:00.000Z"), tags);
	}

	@Test
	public void testValues() {
		assertEquals("7/0b1c-uuid/participants file.csv", ObjectTags.value("7/0b1c-uuid/participants file.csv"));
		// Characters S3 refuses in a tag value, or a value too long: the key's SHA-256, the manifest has it in full.
		String odd = ObjectTags.value("7/u/data (final), v2.csv");
		assertTrue(odd.matches("sha256:[0-9a-f]{64}"), odd);
		assertTrue(ObjectTags.value("x".repeat(257)).startsWith("sha256:"));
		assertEquals("x".repeat(256), ObjectTags.value("x".repeat(256)));
	}

	@Test
	public void testLegacyObjectTags() {
		Map<String, String> existing = new LinkedHashMap<>(Map.of("owner", "synapse"));

		Map<String, String> marked = ObjectTags.markMigrated(existing, "sandbox-project-100", "2026-11-14");
		assertEquals(Map.of("owner", "synapse", "synapse-migrated-to", "sandbox-project-100", "synapse-migrated-on",
				"2026-11-14"), marked);

		Map<String, String> retired = ObjectTags.markRetired(marked);
		assertEquals("archive", retired.get("synapse-status"));

		assertEquals(Map.of("owner", "synapse"), ObjectTags.unmark(retired, true));
		// An archive tag Synapse set itself (an unlinked file handle) is not the migration's to remove.
		assertEquals(Map.of("owner", "synapse", "synapse-status", "archive"), ObjectTags.unmark(retired, false));
	}
}
