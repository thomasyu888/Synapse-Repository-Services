package org.sagebionetworks.identity.cli.migration;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.sagebionetworks.identity.cli.migration.IndexRows.FileRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.NodeRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.RevisionRow;

/** A project syn100 with a folder syn101 holding syn102 (two versions, one file) and syn103 (one version). */
final class Fixtures {

	static final String LEGACY = "devdata.sagebase.org";
	static final String BUCKET = "sandbox-project-100";
	static final String KMS = "arn:aws:kms:us-east-1:000000000000:key/k-100";
	static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");
	static final String CONTENT_A = "participant,age\nT2-001,61\n";
	static final String CONTENT_B = "participant,assay\nT2-001,WGS\n";

	private Fixtures() {
	}

	static FileRow legacyFile(long id, long createdBy, String name, String content) {
		byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
		return new FileRow(id, createdBy, "S3", "text/csv", (long) bytes.length, InMemoryObjectStore.md5(bytes), LEGACY,
				name, createdBy + "/" + id + "-uuid/" + name, 1L, "AVAILABLE", id + 1000);
	}

	static List<NodeRow> nodes() {
		return new ArrayList<>(List.of(new NodeRow(100, "project", 4489L), new NodeRow(101, "folder", 100L),
				new NodeRow(102, "file", 101L), new NodeRow(103, "file", 101L), new NodeRow(104, "table", 100L)));
	}

	static IndexRows rows() {
		return new IndexRows(100, "devsbx", nodes(),
				new ArrayList<>(List.of(new RevisionRow(102, 1, 500), new RevisionRow(102, 2, 500),
						new RevisionRow(103, 1, 501))),
				new ArrayList<>(List.of(legacyFile(500, 7, "participants.csv", CONTENT_A),
						legacyFile(501, 8, "assay_summary.csv", CONTENT_B))),
				new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
				new ArrayList<>());
	}

	static Manifest manifest() {
		return ManifestBuilder.build(rows(), LEGACY, Set.of(1L), NOW);
	}

	/** The legacy objects of {@link #manifest()}. */
	static InMemoryObjectStore storeWithLegacyObjects(Manifest m) {
		InMemoryObjectStore store = new InMemoryObjectStore();
		store.putLegacy(LEGACY, m.files().get(0).key(), CONTENT_A);
		store.putLegacy(LEGACY, m.files().get(1).key(), CONTENT_B);
		return store;
	}
}
