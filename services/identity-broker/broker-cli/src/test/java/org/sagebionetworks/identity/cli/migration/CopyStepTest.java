package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sagebionetworks.identity.cli.migration.Fixtures.BUCKET;
import static org.sagebionetworks.identity.cli.migration.Fixtures.KMS;
import static org.sagebionetworks.identity.cli.migration.Fixtures.NOW;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.cli.migration.CopyStep.CopyReport;

public class CopyStepTest {

	@Test
	public void testCopy() {
		Manifest m = Fixtures.manifest();
		InMemoryObjectStore store = Fixtures.storeWithLegacyObjects(m);

		// call under test
		CopyReport r = new CopyStep(store).run(m, "sha", BUCKET, KMS, NOW);

		assertEquals(List.of(CopyStep.COPIED, CopyStep.COPIED), r.objects().stream().map(CopyStep.CopiedObject::outcome).toList());
		assertEquals("sha", r.manifestSha256());
		assertEquals("arn:aws:sts::000000000000:assumed-role/synapse-migration/migration-p100", r.sessionArn());
		assertEquals(m.summary().bytes(), r.bytes());
		ObjectStore.CopyRequest first = store.copies.get(0);
		Manifest.LegacyFile f = m.files().get(0);
		assertEquals(new ObjectStore.CopyRequest(f.bucket(), f.key(), f.contentSize(), BUCKET, f.targetKey(), KMS, "100",
				ObjectTags.forCopy(f, "2026-11-14T12:00:00.000Z")), first);
		InMemoryObjectStore.Obj copy = store.get(BUCKET, f.targetKey());
		assertEquals("aws:kms", copy.sse);
		assertEquals("500", copy.tags.get("fileHandleId"));
	}

	@Test
	public void testRunAgainKeepsCopies() {
		Manifest m = Fixtures.manifest();
		InMemoryObjectStore store = Fixtures.storeWithLegacyObjects(m);
		new CopyStep(store).run(m, "sha", BUCKET, KMS, NOW);

		// call under test
		CopyReport again = new CopyStep(store).run(m, "sha", BUCKET, KMS, NOW.plusSeconds(60));

		assertEquals(List.of(CopyStep.ALREADY_COPIED, CopyStep.ALREADY_COPIED),
				again.objects().stream().map(CopyStep.CopiedObject::outcome).toList());
		assertEquals(2, store.copies.size());
	}

	@Test
	public void testFailureIsRecorded() {
		Manifest m = Fixtures.manifest();
		InMemoryObjectStore store = new InMemoryObjectStore();
		store.putLegacy(Fixtures.LEGACY, m.files().get(0).key(), Fixtures.CONTENT_A);

		CopyReport r = new CopyStep(store).run(m, "sha", BUCKET, KMS, NOW);

		assertEquals(1, r.failures());
		CopyStep.CopiedObject failed = r.objects().get(1);
		assertEquals(CopyStep.FAILED, failed.outcome());
		assertTrue(failed.reason().contains("NoSuchKey"), failed.reason());
	}
}
