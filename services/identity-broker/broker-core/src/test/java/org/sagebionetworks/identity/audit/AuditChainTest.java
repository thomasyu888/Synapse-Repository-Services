package org.sagebionetworks.identity.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class AuditChainTest {

	static final Instant T0 = Instant.parse("2026-11-13T12:00:00Z");

	List<AuditEntry> chain;

	@BeforeEach
	public void before() {
		chain = new ArrayList<>();
		AuditEntry prev = null;
		List<AuditEntry> drafts = List.of(
				AuditEntry.draft(AuditEvent.SNAPSHOT_IMPORT, null, null, null, null, null, "IMPORTED", null, null,
						"ab".repeat(32)),
				AuditEntry.draft(AuditEvent.CREDENTIALS, "kc-1", "3350001", "100", "syn101", "read_write", "ALLOWED",
						null, "arn:aws:sts::000000000000:assumed-role/synapse-user-data/u3350001-p100", null),
				AuditEntry.draft(AuditEvent.DENIED, "kc-2", "3350002", "100", "syn101", "read_only", "DENIED",
						"PERMISSION_DENIED", null, null));
		for (int i = 0; i < drafts.size(); i++) {
			prev = AuditChain.seal(drafts.get(i), prev, T0.plusSeconds(i));
			chain.add(prev);
		}
	}

	@Test
	public void testCanonicalJson() {
		AuditEntry first = chain.get(0);
		assertEquals("{\"at\":\"2026-11-13T12:00:00.000Z\",\"code\":null,\"entityId\":null,\"event\":\"SNAPSHOT_IMPORT\","
				+ "\"id\":1,\"loginSub\":null,\"outcome\":\"IMPORTED\",\"permission\":null,\"prevHash\":\""
				+ AuditChain.GENESIS + "\",\"projectId\":null,\"sessionArn\":null,\"snapshotSha256\":\""
				+ "ab".repeat(32) + "\",\"synapseUserId\":null}", AuditChain.canonicalJson(first));
		assertEquals(AuditChain.sha256Hex(AuditChain.GENESIS + "\n" + AuditChain.canonicalJson(first)), first.hash());
	}

	@Test
	public void testChainLinks() {
		assertEquals(AuditChain.GENESIS, chain.get(0).prevHash());
		assertEquals(chain.get(0).hash(), chain.get(1).prevHash());
		assertEquals(3L, chain.get(2).id());
		assertTrue(AuditChain.verify(chain).valid());
		assertTrue(AuditChain.verify(List.of()).valid());
	}

	@Test
	public void testTamperedFieldDetected() {
		AuditEntry e = chain.get(1);
		chain.set(1, new AuditEntry(e.id(), e.at(), e.event(), e.loginSub(), "3350099", e.projectId(), e.entityId(),
				e.permission(), e.outcome(), e.code(), e.sessionArn(), e.snapshotSha256(), e.prevHash(), e.hash()));
		AuditChain.Verification v = AuditChain.verify(chain);
		assertFalse(v.valid());
		assertEquals(2L, v.firstBadId());
	}

	@Test
	public void testRehashedRowStillBreaksNext() {
		// Editing a row and recomputing its hash breaks the next row's link.
		AuditEntry e = chain.get(1);
		AuditEntry edited = new AuditEntry(e.id(), e.at(), e.event(), e.loginSub(), e.synapseUserId(), "999",
				e.entityId(), e.permission(), e.outcome(), e.code(), e.sessionArn(), e.snapshotSha256(), e.prevHash(),
				null);
		chain.set(1, edited.withHash(AuditChain.computeHash(edited)));
		AuditChain.Verification v = AuditChain.verify(chain);
		assertFalse(v.valid());
		assertEquals(3L, v.firstBadId());
	}

	@Test
	public void testDeletedRowDetected() {
		chain.remove(1);
		assertFalse(AuditChain.verify(chain).valid());
	}

	@Test
	public void testDeletedFirstRowDetected() {
		chain.remove(0);
		AuditChain.Verification v = AuditChain.verify(chain);
		assertFalse(v.valid());
		assertEquals(2L, v.firstBadId());
	}

	@Test
	public void testReorderDetected() {
		AuditEntry a = chain.get(1);
		chain.set(1, chain.get(2));
		chain.set(2, a);
		assertFalse(AuditChain.verify(chain).valid());
	}
}
