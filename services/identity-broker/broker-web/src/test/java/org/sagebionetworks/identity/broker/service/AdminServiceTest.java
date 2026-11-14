package org.sagebionetworks.identity.broker.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.audit.AuditChain;
import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.audit.AuditEvent;
import org.sagebionetworks.identity.broker.dao.AuditDao;
import org.sagebionetworks.identity.broker.dao.Binding;
import org.sagebionetworks.identity.broker.dao.BindingDao;

@ExtendWith(MockitoExtension.class)
public class AdminServiceTest {

	static final Instant NOW = Instant.parse("2026-11-13T12:00:00Z");
	static final String SHA = "ab".repeat(32);

	@Mock
	BindingDao bindings;
	@Mock
	AuditDao auditDao;

	AdminService admin;

	@BeforeEach
	public void before() {
		admin = new AdminService(bindings, auditDao, new AuditRecorder(auditDao), Clock.fixed(NOW, ZoneOffset.UTC));
		lenient().when(auditDao.append(any())).thenAnswer(inv -> inv.getArgument(0));
	}

	@Test
	public void testCreateBinding() {
		when(bindings.findByLoginSub("kc-1")).thenReturn(Optional.empty());
		when(bindings.findBySynapseUserId("3350001")).thenReturn(Optional.empty());
		AdminService.BindingResult r = admin.createBinding(new AdminService.BindingRequest("kc-1", "3350001", "SNAPSHOT", SHA));
		assertTrue(r.created());
		verify(bindings).create(new Binding("kc-1", "3350001", "SNAPSHOT", SHA, NOW));
		ArgumentCaptor<AuditEntry> row = ArgumentCaptor.forClass(AuditEntry.class);
		verify(auditDao).append(row.capture());
		assertEquals("LINK", row.getValue().event());
		assertEquals("LINKED_SNAPSHOT", row.getValue().outcome());
		assertEquals(SHA, row.getValue().snapshotSha256());
	}

	@Test
	public void testSameBindingAgainIsIdempotent() {
		when(bindings.findByLoginSub("kc-1")).thenReturn(Optional.of(new Binding("kc-1", "3350001", "SNAPSHOT", SHA, NOW)));
		assertFalse(admin.createBinding(new AdminService.BindingRequest("kc-1", "3350001", "SNAPSHOT", SHA)).created());
		verify(bindings, never()).create(any());
	}

	@Test
	public void testConflictingBinding() {
		when(bindings.findByLoginSub("kc-1")).thenReturn(Optional.empty());
		when(bindings.findBySynapseUserId("3350001")).thenReturn(Optional.of(new Binding("kc-9", "3350001", "SNAPSHOT", SHA, NOW)));
		BrokerException e = assertThrows(BrokerException.class,
				() -> admin.createBinding(new AdminService.BindingRequest("kc-1", "3350001", "SNAPSHOT", SHA)));
		assertEquals(409, e.getStatus());
		assertEquals(BrokerException.ALREADY_LINKED, e.getCode());
	}

	@Test
	public void testBindingValidation() {
		assertThrows(BrokerException.class, () -> admin.createBinding(new AdminService.BindingRequest("kc-1", "syn1", "SNAPSHOT", null)));
		// LINK bindings come only from /link with both logins.
		assertThrows(BrokerException.class, () -> admin.createBinding(new AdminService.BindingRequest("kc-1", "1", "LINK", null)));
		assertThrows(BrokerException.class, () -> admin.createBinding(new AdminService.BindingRequest("kc-1", "1", "PIPELINE", "XYZ")));
		assertThrows(BrokerException.class, () -> admin.createBinding(null));
	}

	@Test
	public void testOperatorAuditOnlyOperatorEvents() {
		AuditEntry e = admin.appendOperatorAudit(new AdminService.AuditRequest("MIGRATED", "kc-1", "3350001", "PASSWORD_MIGRATED",
				null, null, null, null));
		assertEquals("MIGRATED", e.event());
		// An admin cannot forge credential grants into the log.
		assertThrows(BrokerException.class, () -> admin.appendOperatorAudit(new AdminService.AuditRequest("CREDENTIALS", "kc-1",
				"1", null, null, null, null, null)));
		// Only the broker opens and closes a migration window.
		assertThrows(BrokerException.class, () -> admin.appendOperatorAudit(new AdminService.AuditRequest("MIGRATION_WINDOW",
				null, null, "OPENED", null, "100", "syn100", null)));
	}


	static final String SESSION = "arn:aws:sts::000000000000:assumed-role/synapse-migration/migration-p100";

	@Test
	public void testOperatorAuditMigrationStep() {
		// call under test
		AuditEntry e = admin.appendOperatorAudit(new AdminService.AuditRequest("MIGRATION_COPY", null, null,
				"COPIED 2 objects, 120 bytes, to s3://sandbox-project-100", SHA, "100", "syn100", SESSION));

		assertEquals("MIGRATION_COPY", e.event());
		assertEquals("100", e.projectId());
		assertEquals("syn100", e.entityId());
		assertEquals(SHA, e.snapshotSha256());
		assertEquals(SESSION, e.sessionArn());
		assertEquals("COPIED 2 objects, 120 bytes, to s3://sandbox-project-100", e.outcome());
	}

	@Test
	public void testOperatorAuditMigrationStepValidation() {
		// A migration step names its project.
		assertThrows(BrokerException.class, () -> admin.appendOperatorAudit(new AdminService.AuditRequest("MIGRATION_INDEX",
				null, null, "INDEXED", SHA, null, null, null)));
		assertThrows(BrokerException.class, () -> admin.appendOperatorAudit(new AdminService.AuditRequest("MIGRATION_INDEX",
				null, null, "INDEXED", SHA, "syn100", null, null)));
		assertThrows(BrokerException.class, () -> admin.appendOperatorAudit(new AdminService.AuditRequest("MIGRATION_INDEX",
				null, null, "INDEXED", SHA, "100", "100", null)));
		assertThrows(BrokerException.class, () -> admin.appendOperatorAudit(new AdminService.AuditRequest("MIGRATION_COPY",
				null, null, "COPIED", SHA, "100", "syn100", "not an arn")));
		assertThrows(BrokerException.class, () -> admin.appendOperatorAudit(new AdminService.AuditRequest("MIGRATION_COPY",
				null, null, "COPIED", "XYZ", "100", "syn100", SESSION)));
	}

	@Test
	public void testReadAuditVerifies() {
		List<AuditEntry> chain = new ArrayList<>();
		AuditEntry prev = null;
		for (int i = 0; i < 3; i++) {
			prev = AuditChain.seal(AuditEntry.draft(AuditEvent.LINK, "kc-" + i, "" + i, null, null, null, "LINKED_SNAPSHOT",
					null, null, null), prev, NOW.plusSeconds(i));
			chain.add(prev);
		}
		when(auditDao.listAll()).thenReturn(chain);
		AdminService.AuditView ok = admin.readAudit(true);
		assertEquals(Boolean.TRUE, ok.chainValid());
		assertEquals(3, ok.entries().size());

		AuditEntry e = chain.get(1);
		chain.set(1, new AuditEntry(e.id(), e.at(), e.event(), "kc-mallory", e.synapseUserId(), e.projectId(), e.entityId(),
				e.permission(), e.outcome(), e.code(), e.sessionArn(), e.snapshotSha256(), e.prevHash(), e.hash()));
		AdminService.AuditView bad = admin.readAudit(true);
		assertEquals(Boolean.FALSE, bad.chainValid());
		assertEquals(2L, bad.firstBadId());

		assertNull(admin.readAudit(false).chainValid());
	}
}
