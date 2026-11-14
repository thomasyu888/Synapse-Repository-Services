package org.sagebionetworks.identity.broker.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.broker.TestConfigs;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager.ProjectBucket;
import org.sagebionetworks.identity.broker.aws.ProjectKeyManager;
import org.sagebionetworks.identity.broker.dao.AuditDao;
import org.sagebionetworks.identity.broker.dao.MigrationWindowDao;

@ExtendWith(MockitoExtension.class)
public class MigrationWindowServiceTest {

	static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");
	static final String KEY = "arn:aws:kms:us-east-1:000000000000:key/k-100";
	static final String BUCKET = "sandbox-project-100";

	@Mock
	MigrationWindowDao windows;
	@Mock
	ProjectKeyManager keys;
	@Mock
	ProjectBucketManager buckets;
	@Mock
	AuditDao auditDao;

	MigrationWindowService service;

	@BeforeEach
	public void before() {
		service = new MigrationWindowService(windows, keys, buckets, new AuditRecorder(auditDao), TestConfigs.config(),
				Clock.fixed(NOW, ZoneOffset.UTC));
	}

	List<AuditEntry> auditRows(int count) {
		ArgumentCaptor<AuditEntry> rows = ArgumentCaptor.forClass(AuditEntry.class);
		verify(auditDao, org.mockito.Mockito.times(count)).append(rows.capture());
		return rows.getAllValues();
	}

	@Test
	public void testOpen() {
		when(windows.open("100", NOW)).thenReturn(true);
		when(keys.applyKeyPolicy("100")).thenReturn(KEY);
		when(buckets.ensureProjectBucket("100", KEY)).thenReturn(new ProjectBucket(BUCKET, false));
		when(buckets.bucketName("100")).thenReturn(BUCKET);
		when(windows.openedOn("100")).thenReturn(Optional.of(NOW));

		// call under test
		MigrationWindowService.WindowView view = service.open("100");

		assertEquals(new MigrationWindowService.WindowView("100", BUCKET, KEY, true, "2026-11-14T12:00:00.000Z",
				List.of("arn:aws:iam::000000000000:role/synapse-migration"), "synapse-migration"), view);
		// The window is recorded before the policies are written, since they read it.
		InOrder order = inOrder(windows, keys, buckets);
		order.verify(windows).open("100", NOW);
		order.verify(keys).applyKeyPolicy("100");
		order.verify(buckets).ensureProjectBucket("100", KEY);
		order.verify(buckets).applyPolicy("100");
		AuditEntry row = auditRows(1).get(0);
		assertEquals("MIGRATION_WINDOW", row.event());
		assertEquals("OPENED s3://" + BUCKET, row.outcome());
		assertEquals("100", row.projectId());
		assertEquals("syn100", row.entityId());
	}

	@Test
	public void testOpenCreatesTheBucket() {
		// A project nobody asked credentials in yet: the key and the bucket are made now.
		when(windows.open("100", NOW)).thenReturn(true);
		when(keys.applyKeyPolicy("100")).thenReturn(KEY);
		when(buckets.ensureProjectBucket("100", KEY)).thenReturn(new ProjectBucket(BUCKET, true));
		when(buckets.bucketName("100")).thenReturn(BUCKET);

		service.open("100");

		List<AuditEntry> rows = auditRows(2);
		assertEquals("BUCKET_CREATED", rows.get(0).event());
		assertEquals("CREATED s3://" + BUCKET, rows.get(0).outcome());
		assertEquals("MIGRATION_WINDOW", rows.get(1).event());
	}

	@Test
	public void testOpenWhenOpenWritesThePoliciesAgainWithoutARow() {
		when(windows.open("100", NOW)).thenReturn(false);
		when(keys.applyKeyPolicy("100")).thenReturn(KEY);
		when(buckets.ensureProjectBucket("100", KEY)).thenReturn(new ProjectBucket(BUCKET, false));
		when(buckets.bucketName("100")).thenReturn(BUCKET);

		service.open("100");

		verify(buckets).applyPolicy("100");
		verifyNoInteractions(auditDao);
	}

	@Test
	public void testOpenFailureLeavesNoWindow() {
		when(windows.open("100", NOW)).thenReturn(true);
		when(keys.applyKeyPolicy("100")).thenReturn(KEY);
		when(buckets.ensureProjectBucket("100", KEY)).thenThrow(new IllegalStateException("S3 down"));
		when(keys.findProjectKey("100")).thenReturn(Optional.of(KEY));

		BrokerException e = assertThrows(BrokerException.class, () -> service.open("100"));

		assertEquals(502, e.getStatus());
		assertEquals(BrokerException.UPSTREAM_UNAVAILABLE, e.getCode());
		assertTrue(e.getMessage().contains("S3 down"), e.getMessage());
		verify(windows).close("100");
		verifyNoInteractions(auditDao);
	}

	@Test
	public void testClose() {
		when(windows.close("100")).thenReturn(true);
		when(keys.findProjectKey("100")).thenReturn(Optional.of(KEY));
		when(buckets.bucketName("100")).thenReturn(BUCKET);
		when(windows.openedOn("100")).thenReturn(Optional.empty());

		// call under test
		MigrationWindowService.WindowView view = service.close("100");

		assertFalse(view.open());
		assertNull(view.openedOn());
		InOrder order = inOrder(windows, keys, buckets);
		order.verify(windows).close("100");
		order.verify(keys).applyKeyPolicy("100");
		order.verify(buckets).applyPolicy("100");
		AuditEntry row = auditRows(1).get(0);
		assertEquals("MIGRATION_WINDOW", row.event());
		assertEquals("CLOSED s3://" + BUCKET, row.outcome());
	}

	@Test
	public void testCloseWhenClosedRepeatsThePoliciesWithoutARow() {
		when(windows.close("100")).thenReturn(false);
		when(keys.findProjectKey("100")).thenReturn(Optional.of(KEY));
		when(buckets.bucketName("100")).thenReturn(BUCKET);

		service.close("100");

		verify(keys).applyKeyPolicy("100");
		verify(buckets).applyPolicy("100");
		verifyNoInteractions(auditDao);
	}

	@Test
	public void testCloseOfAProjectWithoutAKeyCreatesNothing() {
		when(windows.close("100")).thenReturn(false);
		when(keys.findProjectKey("100")).thenReturn(Optional.empty());
		when(buckets.bucketName("100")).thenReturn(BUCKET);

		MigrationWindowService.WindowView view = service.close("100");

		assertNull(view.kmsKeyArn());
		verify(keys, never()).applyKeyPolicy(any());
		verify(buckets, never()).applyPolicy(any());
	}

	@Test
	public void testProjectIdMustBeNumeric() {
		for (String bad : new String[] { null, "syn100", "", "1;DROP" }) {
			BrokerException e = assertThrows(BrokerException.class, () -> service.open(bad));
			assertEquals(400, e.getStatus());
		}
		verifyNoInteractions(windows, keys, buckets);
	}
}
