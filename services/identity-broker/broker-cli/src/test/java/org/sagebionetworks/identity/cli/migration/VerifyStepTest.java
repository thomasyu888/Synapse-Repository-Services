package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sagebionetworks.identity.cli.migration.Fixtures.BUCKET;
import static org.sagebionetworks.identity.cli.migration.Fixtures.KMS;
import static org.sagebionetworks.identity.cli.migration.Fixtures.LEGACY;
import static org.sagebionetworks.identity.cli.migration.Fixtures.NOW;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.cli.migration.CopyStep.CopyReport;
import org.sagebionetworks.identity.cli.migration.VerifyStep.VerifyReport;

public class VerifyStepTest {

	Manifest m;
	InMemoryObjectStore store;
	CopyReport copy;

	@BeforeEach
	public void before() {
		m = Fixtures.manifest();
		store = Fixtures.storeWithLegacyObjects(m);
		copy = new CopyStep(store).run(m, "sha", BUCKET, KMS, NOW);
	}

	VerifyReport verify() {
		return new VerifyStep(store, 1.0).run(m, "sha", copy, "copysha", NOW);
	}

	String key(int i) {
		return m.files().get(i).targetKey();
	}

	@Test
	public void testVerified() {
		// call under test
		VerifyReport r = verify();

		assertTrue(r.ok(), r.problems().toString());
		assertEquals(2, r.objects());
		assertEquals(m.summary().bytes(), r.bytes());
		assertEquals(2, r.reread());
		assertEquals(VerifyStep.MATCH, r.checked().get(0).content());
		// The legacy object's single-part ETag is Synapse's MD5; the SSE-KMS copy's ETag is not, and is not used.
		assertEquals(true, r.checked().get(0).sourceETagIsMd5());
		assertFalse(store.get(BUCKET, key(0)).eTag.equals(m.files().get(0).contentMd5()));
	}

	@Test
	public void testChangedContent() {
		// Same size, other bytes.
		byte[] bytes = store.get(BUCKET, key(0)).bytes;
		bytes[0] = (byte) (bytes[0] ^ 1);

		VerifyReport r = verify();

		assertFalse(r.ok());
		assertTrue(r.problems().get(0).contains("the copy's MD5 is"), r.problems().toString());
	}

	@Test
	public void testWrongSizeKeyAndTags() {
		InMemoryObjectStore.Obj o = store.get(BUCKET, key(1));
		o.bytes = "short".getBytes(StandardCharsets.UTF_8);
		o.kmsKeyId = "arn:aws:kms:us-east-1:000000000000:key/other";
		o.tags.remove("fileHandleId");

		VerifyReport r = verify();

		assertFalse(r.ok());
		String all = String.join("\n", r.problems());
		assertTrue(all.contains("bytes, Synapse says"), all);
		assertTrue(all.contains("not the project's key"), all);
		assertTrue(all.contains("tags do not name its file handle"), all);
	}

	@Test
	public void testLegacyObjectNotWhatSynapseRecorded() {
		store.get(LEGACY, m.files().get(0).key()).eTag = "0".repeat(32);

		VerifyReport r = verify();

		assertFalse(r.ok());
		assertTrue(r.problems().get(0).contains("is not Synapse's contentMd5"), r.problems().toString());
	}

	@Test
	public void testMissingCopyAndCounts() {
		store.objects.remove(InMemoryObjectStore.path(BUCKET, key(1)));

		VerifyReport r = verify();

		assertFalse(r.ok());
		assertTrue(r.problems().get(0).contains("the copy is missing"), r.problems().toString());
	}

	@Test
	public void testCopyOfAnotherManifest() {
		VerifyReport r = new VerifyStep(store, 1.0).run(m, "othersha", copy, "copysha", NOW);

		assertFalse(r.ok());
		assertTrue(r.problems().get(0).contains("of another manifest"), r.problems().toString());
	}

	@Test
	public void testSampling() {
		// A multipart legacy object's ETag says nothing about its MD5: its copy is always read back.
		store.get(LEGACY, m.files().get(0).key()).eTag = "abc-2";

		VerifyReport r = new VerifyStep(store, 0.0).run(m, "sha", copy, "copysha", NOW);

		assertTrue(r.ok(), r.problems().toString());
		assertEquals(1, r.reread());
		assertEquals(null, r.checked().get(0).sourceETagIsMd5());
		assertEquals(VerifyStep.MATCH, r.checked().get(0).content());
		assertEquals(VerifyStep.NOT_SAMPLED, r.checked().get(1).content());
		VerifyStep half = new VerifyStep(store, 0.5);
		assertEquals(half.sampled("500"), half.sampled("500"));
	}

	@Test
	public void testSameKey() {
		assertTrue(VerifyStep.sameKey("k-100", KMS));
		assertTrue(VerifyStep.sameKey(KMS, KMS));
		assertFalse(VerifyStep.sameKey("k-200", KMS));
		assertFalse(VerifyStep.sameKey(null, KMS));
	}
}
