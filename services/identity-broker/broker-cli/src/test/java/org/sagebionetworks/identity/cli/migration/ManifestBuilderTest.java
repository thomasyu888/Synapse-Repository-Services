package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sagebionetworks.identity.cli.migration.Fixtures.LEGACY;
import static org.sagebionetworks.identity.cli.migration.Fixtures.NOW;
import static org.sagebionetworks.identity.cli.migration.Fixtures.legacyFile;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.cli.migration.IndexRows.ContainerSetting;
import org.sagebionetworks.identity.cli.migration.IndexRows.FileRef;
import org.sagebionetworks.identity.cli.migration.IndexRows.FileRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.OtherRevision;
import org.sagebionetworks.identity.cli.migration.IndexRows.RevisionRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.TableColumn;
import org.sagebionetworks.identity.cli.migration.IndexRows.WikiFile;
import org.sagebionetworks.identity.cli.migration.Manifest.LegacyFile;
import org.sagebionetworks.identity.cli.migration.Manifest.Version;

public class ManifestBuilderTest {

	static Manifest build(IndexRows rows) {
		return ManifestBuilder.build(rows, LEGACY, Set.of(1L), NOW);
	}

	@Test
	public void testProjectFiles() {
		// call under test
		Manifest m = build(Fixtures.rows());

		assertEquals("100", m.projectId());
		assertEquals("2026-11-14T12:00:00.000Z", m.createdOn());
		assertEquals("synapse db devsbx", m.source());
		assertEquals(LEGACY, m.legacyBucket());
		assertEquals(2, m.files().size());
		LegacyFile a = m.files().get(0);
		assertEquals("500", a.fileHandleId());
		assertEquals("7", a.createdBy());
		assertEquals("participants.csv", a.fileName());
		assertEquals("1500", a.previewId());
		// One file handle, two versions: one copy, one new file handle, swapped onto both.
		assertEquals(List.of(new Version("syn102", 1, "syn101"), new Version("syn102", 2, "syn101")), a.versions());
		assertTrue(a.retireLegacyObject());
		assertTrue(Manifest.OtherUses.none(a.otherUses()));
		assertEquals(new Manifest.Summary(3, 2, a.contentSize() + m.files().get(1).contentSize(), 0, 2, 0, 0, 0), m.summary());
	}

	@Test
	public void testTargetKeyIsTheCreatorsAndStable() {
		FileRow f = legacyFile(500, 7, "participants.csv", "x");

		String key = ManifestBuilder.targetKey(100, f);

		// {createdBy}/{uuid}/{fileName}: the creator's folder, which a user-signed file handle's key must start with.
		assertTrue(key.matches("7/[0-9a-f-]{36}/participants\\.csv"), key);
		assertEquals(key, ManifestBuilder.targetKey(100, f));
		// Another project migrating the same file handle gets its own copy.
		assertFalse(key.equals(ManifestBuilder.targetKey(200, f)));
		assertTrue(ManifestBuilder.targetKey(100, legacyFile(500, 7, "a/b.csv", "x")).endsWith("/a_b.csv"));
	}

	@Test
	public void testSkipReasons() {
		IndexRows rows = Fixtures.rows();
		rows.revisions().add(new RevisionRow(103, 2, 600));
		rows.revisions().add(new RevisionRow(103, 3, 601));
		rows.revisions().add(new RevisionRow(103, 4, 602));
		rows.revisions().add(new RevisionRow(103, 5, 603));
		rows.revisions().add(new RevisionRow(103, 6, 604));
		rows.revisions().add(new RevisionRow(103, 7, 605));
		rows.files().add(new FileRow(600, 7, "EXTERNAL", "text/csv", 1L, "aa", null, "x", "https://x", null, "AVAILABLE", null));
		rows.files().add(new FileRow(601, 7, "S3", "text/csv", 1L, "aa", "sandbox-project-100", "x", "7/u/x", 9L, "AVAILABLE", null));
		rows.files().add(new FileRow(602, 7, "S3", "text/csv", 1L, "aa", LEGACY, "x", "sts/7/x", 5L, "AVAILABLE", null));
		rows.files().add(new FileRow(603, 7, "S3", "text/csv", 1L, "aa", LEGACY, "x", "7/u/x", 1L, "ARCHIVED", null));
		rows.files().add(new FileRow(604, 7, "S3", "text/csv", 1L, null, LEGACY, "x", "7/u/y", 1L, "AVAILABLE", null));

		// call under test
		Manifest m = build(rows);

		assertEquals(2, m.files().size());
		List<String> reasons = m.skipped().stream().map(Manifest.SkippedVersion::reason).toList();
		assertEquals(6, reasons.size());
		assertTrue(reasons.get(0).startsWith("not an S3 file handle (EXTERNAL)"), reasons.get(0));
		assertTrue(reasons.get(1).startsWith("not in the legacy bucket (s3://sandbox-project-100)"), reasons.get(1));
		assertTrue(reasons.get(2).startsWith("storage location 5 on the legacy bucket"), reasons.get(2));
		assertTrue(reasons.get(3).startsWith("file handle status ARCHIVED"), reasons.get(3));
		assertTrue(reasons.get(4).startsWith("no contentMd5"), reasons.get(4));
		assertEquals("its file handle is missing", reasons.get(5));
		assertEquals(6, m.summary().skippedVersions());
		// A file handle without a storage location is Synapse's default too.
		assertNull(ManifestBuilder.skipReason(new FileRow(1, 7, "S3", "t", 1L, "aa", LEGACY, "x", "k", null, "AVAILABLE",
				null), LEGACY, Set.of(1L)));
	}

	@Test
	public void testSharedWithAnotherProjectKeepsTheObject() {
		IndexRows rows = Fixtures.rows();
		rows.otherRevisions().add(new OtherRevision(900, 1, 500, 800L));

		// call under test
		Manifest m = build(rows);

		LegacyFile a = m.files().get(0);
		// It moves here (its own copy); the other project's version keeps the legacy object until it is migrated too.
		assertEquals(List.of("syn800"), a.otherUses().projects());
		assertFalse(a.retireLegacyObject());
		assertEquals(1, m.summary().sharedFileHandles());
		assertEquals(1, m.summary().legacyObjectsToRetire());
		assertEquals(1, m.summary().legacyObjectsKept());
	}

	@Test
	public void testOtherUsesKeepTheObject() {
		IndexRows rows = Fixtures.rows();
		rows.otherRevisions().add(new OtherRevision(950, 3, 500, null));
		rows.refs().add(new FileRef("WIKI_ATTACHMENT", 42, 500));
		rows.refs().add(new FileRef("SUBMISSION", 77, 501));

		Manifest m = build(rows);

		assertEquals(List.of("syn950.3"), m.files().get(0).otherUses().outsideProjects());
		assertEquals(List.of("wiki 42 (attachment)"), m.files().get(0).otherUses().wikis());
		assertEquals(List.of("submission 77"), m.files().get(1).otherUses().submissions());
		assertFalse(m.files().get(0).retireLegacyObject());
		assertFalse(m.files().get(1).retireLegacyObject());
	}

	@Test
	public void testOtherFileHandleOnTheSameObject() {
		IndexRows rows = Fixtures.rows();
		FileRow a = rows.files().get(0);
		// A profile picture or a message made from the same object, which this project does not move.
		rows.sameKey().add(a);
		rows.sameKey().add(new FileRow(777, 9, "S3", "text/csv", a.contentSize(), a.contentMd5(), LEGACY, "copy.csv",
				a.key(), 1L, "AVAILABLE", null));

		Manifest m = build(rows);

		assertEquals(List.of("777"), m.files().get(0).otherUses().fileHandlesOnSameKey());
		assertFalse(m.files().get(0).retireLegacyObject());
		assertTrue(m.files().get(1).retireLegacyObject());
	}

	@Test
	public void testTwoMovingFileHandlesOnOneObject() {
		IndexRows rows = Fixtures.rows();
		FileRow a = rows.files().get(0);
		FileRow copy = new FileRow(502, 8, "S3", "text/csv", a.contentSize(), a.contentMd5(), LEGACY, "copy.csv", a.key(),
				1L, "AVAILABLE", null);
		rows.files().add(copy);
		rows.revisions().add(new RevisionRow(103, 2, 502));
		rows.sameKey().add(a);
		rows.sameKey().add(copy);

		Manifest m = build(rows);

		// Both move, each to its creator's folder: the object goes once nothing else needs it.
		assertEquals(3, m.files().size());
		assertTrue(m.files().get(0).retireLegacyObject());
		assertTrue(m.files().get(2).retireLegacyObject());
		assertTrue(m.files().get(2).targetKey().startsWith("8/"));
		// Two objects: 500's (with 502 on it) and 501's.
		assertEquals(2, m.summary().legacyObjectsToRetire());
	}

	@Test
	public void testOneMovingFileHandleWithAnotherUseKeepsTheSharedObject() {
		IndexRows rows = Fixtures.rows();
		FileRow a = rows.files().get(0);
		FileRow copy = new FileRow(502, 8, "S3", "text/csv", a.contentSize(), a.contentMd5(), LEGACY, "copy.csv", a.key(),
				1L, "AVAILABLE", null);
		rows.files().add(copy);
		rows.revisions().add(new RevisionRow(103, 2, 502));
		rows.sameKey().add(a);
		rows.sameKey().add(copy);
		rows.otherRevisions().add(new OtherRevision(900, 1, 502, 800L));

		Manifest m = build(rows);

		// 500 has no other use, but 502 on the same object has.
		assertTrue(Manifest.OtherUses.none(m.files().get(0).otherUses()));
		assertFalse(m.files().get(0).retireLegacyObject());
		assertFalse(m.files().get(2).retireLegacyObject());
	}

	@Test
	public void testSecondPassAndStorage() {
		IndexRows rows = Fixtures.rows();
		rows.ownWikiFiles().add(new WikiFile(100, 30, 700, "WIKI_MARKDOWN"));
		rows.ownWikiFiles().add(new WikiFile(100, 30, 701, "WIKI_ATTACHMENT"));
		rows.ownWikiFiles().add(new WikiFile(100, 31, 702, "WIKI_MARKDOWN"));
		rows.files().add(legacyFile(700, 7, "markdown.txt.gz", "# hi"));
		rows.files().add(legacyFile(701, 7, "figure.png", "png"));
		rows.files().add(new FileRow(702, 7, "S3", "text/plain", 1L, "aa", "elsewhere", "m", "k", 9L, "AVAILABLE", null));
		rows.tableColumns().add(new TableColumn(104, "attachment"));
		rows.tableColumns().add(new TableColumn(104, "image"));
		rows.settings().add(new ContainerSetting(100, "{\"concreteType\":\"x\",\"locations\":[42]}"));
		rows.settings().add(new ContainerSetting(101, "not json"));

		Manifest m = build(rows);

		assertEquals(2, m.secondPass().size());
		Manifest.SecondPass wiki = m.secondPass().get(0);
		assertEquals("WIKI", wiki.kind());
		assertEquals("syn100", wiki.ownerId());
		// Only what is in the legacy bucket.
		assertEquals(List.of("700", "701"), wiki.fileHandleIds());
		Manifest.SecondPass table = m.secondPass().get(1);
		assertEquals("TABLE", table.kind());
		assertEquals("syn104", table.ownerId());
		assertTrue(table.detail().contains("attachment, image"), table.detail());
		assertEquals(List.of(new Manifest.ContainerStorage("syn100", List.of(42L)),
				new Manifest.ContainerStorage("syn101", List.of())), m.containerStorage());
		// Wiki files are not FileEntity versions: they do not move in this pass.
		assertEquals(2, m.files().size());
	}

	@Test
	public void testDeterministicBytes() {
		assertEquals(JsonFiles.sha256Hex(JsonFiles.serialize(build(Fixtures.rows()))),
				JsonFiles.sha256Hex(JsonFiles.serialize(build(Fixtures.rows()))));
	}
}
