package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.sagebionetworks.identity.cli.migration.Fixtures.BUCKET;
import static org.sagebionetworks.identity.cli.migration.Fixtures.KMS;
import static org.sagebionetworks.identity.cli.migration.Fixtures.LEGACY;
import static org.sagebionetworks.identity.cli.migration.Fixtures.NOW;

import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.sagebionetworks.identity.cli.migration.CopyStep.CopyReport;
import org.sagebionetworks.identity.cli.migration.SynapseAdmin.UploadDestination;
import org.sagebionetworks.identity.cli.migration.VerifyStep.VerifyReport;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class RepointStepTest {

	static final String USER_SIGNED = "org.sagebionetworks.repo.model.file.UserSignedS3UploadDestination";

	@Mock
	SynapseAdmin synapse;
	@TempDir
	Path dir;

	Manifest m;
	InMemoryObjectStore store;
	CopyReport copy;
	VerifyReport verify;
	Journal journal;
	RepointStep step;

	@BeforeEach
	public void before() {
		m = Fixtures.manifest();
		store = Fixtures.storeWithLegacyObjects(m);
		copy = new CopyStep(store).run(m, "sha", BUCKET, KMS, NOW);
		verify = new VerifyStep(store, 1.0).run(m, "sha", copy, "copysha", NOW);
		journal = new Journal(dir.resolve("repoint.jsonl"));
		step = new RepointStep(synapse, journal, Clock.fixed(NOW, ZoneOffset.UTC));
		when(synapse.defaultUploadDestination("syn101")).thenReturn(new UploadDestination(USER_SIGNED, BUCKET, 42L));
		when(synapse.createUserSignedFileHandle(any())).thenAnswer(i -> "9" + ((SynapseAdmin.NewFileHandle) i.getArgument(0))
				.key().charAt(0));
	}

	@Test
	public void testRepoint() {
		// call under test
		RepointStep.Result r = step.repoint(m, "sha", copy, verify);

		assertTrue(r.ok(), r.failures().toString());
		assertEquals(2, r.fileHandlesCreated());
		assertEquals(3, r.swapped());
		ArgumentCaptor<SynapseAdmin.NewFileHandle> made = ArgumentCaptor.forClass(SynapseAdmin.NewFileHandle.class);
		verify(synapse, times(2)).createUserSignedFileHandle(made.capture());
		Manifest.LegacyFile a = m.files().get(0);
		// Created by the original creator, on the copy, in the container's user-signed storage location, same MD5.
		assertEquals(new SynapseAdmin.NewFileHandle("7", BUCKET, a.targetKey(), 42L, "participants.csv", "text/csv",
				a.contentMd5(), a.contentSize()), made.getAllValues().get(0));
		verify(synapse).swapFileHandle("syn102", 1, "500", "97");
		verify(synapse).swapFileHandle("syn102", 2, "500", "97");
		verify(synapse).swapFileHandle("syn103", 1, "501", "98");
		// The migration table, for the rollback.
		assertEquals(List.of(Journal.HANDLE_CREATED, Journal.SWAPPED, Journal.SWAPPED, Journal.HANDLE_CREATED, Journal.SWAPPED),
				new Journal(dir.resolve("repoint.jsonl")).entries().stream().map(Journal.Entry::action).toList());
	}

	@Test
	public void testRunAgainChangesNothing() {
		step.repoint(m, "sha", copy, verify);

		// call under test: a new process reads the journal back
		RepointStep.Result again = new RepointStep(synapse, new Journal(dir.resolve("repoint.jsonl")),
				Clock.fixed(NOW, ZoneOffset.UTC)).repoint(m, "sha", copy, verify);

		assertEquals(0, again.fileHandlesCreated());
		assertEquals(0, again.swapped());
		assertEquals(3, again.alreadyDone());
		verify(synapse, times(2)).createUserSignedFileHandle(any());
		verify(synapse, times(3)).swapFileHandle(anyString(), anyLong(), anyString(), anyString());
	}

	@Test
	public void testStoppedBetweenSwapAndJournal() {
		// The swap happened, its journal line did not: Synapse answers 409, and the version already has the copy.
		journal.handleCreated(NOW, "500", "97");
		doThrow(new SynapseAdmin.ConflictException("409")).when(synapse).swapFileHandle("syn102", 1, "500", "97");
		when(synapse.versionFileHandleId("syn102", 1)).thenReturn("97");

		RepointStep.Result r = step.repoint(m, "sha", copy, verify);

		assertTrue(r.ok(), r.failures().toString());
		assertEquals(1, r.fileHandlesCreated());
		assertEquals(Journal.SWAPPED, journal.stateByVersion().get("syn102.1").action());
	}

	@Test
	public void testVersionChangedSinceTheIndex() {
		doThrow(new SynapseAdmin.ConflictException("409")).when(synapse).swapFileHandle("syn103", 1, "501", "98");
		when(synapse.versionFileHandleId("syn103", 1)).thenReturn("555");

		RepointStep.Result r = step.repoint(m, "sha", copy, verify);

		assertFalse(r.ok());
		assertTrue(r.failures().get(0).contains("syn103.1: it has file handle 555, not 501"), r.failures().toString());
		assertEquals(1, journal.failures().size());
		assertEquals(null, journal.stateByVersion().get("syn103.1"));
	}

	@Test
	public void testNotVerified() {
		VerifyReport failed = new VerifyReport(1, "100", "sha", "copysha", "t", false, 2, 0, 0, List.of("bad"), List.of());

		assertThrows(IllegalStateException.class, () -> step.repoint(m, "sha", copy, failed));
		assertThrows(IllegalStateException.class, () -> step.repoint(m, "othersha", copy, verify));
		verifyNoMoreInteractions(synapse);
	}

	@Test
	public void testNewUploadsFirst() {
		// The project still uploads to Synapse's bucket: the broker would refuse to sign downloads of the copies.
		when(synapse.defaultUploadDestination("syn101")).thenReturn(new UploadDestination(
				"org.sagebionetworks.repo.model.file.S3UploadDestination", LEGACY, 1L));

		IllegalStateException e = assertThrows(IllegalStateException.class, () -> step.repoint(m, "sha", copy, verify));

		assertTrue(e.getMessage().startsWith("New uploads first"), e.getMessage());
		assertTrue(e.getMessage().contains("Nothing was changed"), e.getMessage());
		verify(synapse, never()).createUserSignedFileHandle(any());
		verify(synapse, never()).swapFileHandle(anyString(), anyLong(), anyString(), anyString());
	}

	@Test
	public void testRollback() {
		step.repoint(m, "sha", copy, verify);

		// call under test
		RepointStep.Result r = step.rollback(m, store);

		assertTrue(r.ok(), r.failures().toString());
		assertEquals(3, r.swapped());
		verify(synapse).swapFileHandle("syn102", 1, "97", "500");
		verify(synapse).swapFileHandle("syn102", 2, "97", "500");
		verify(synapse).swapFileHandle("syn103", 1, "98", "501");
		Journal.Entry e = journal.stateByVersion().get("syn102.1");
		assertEquals(Journal.ROLLED_BACK, e.action());
		// Old and new keep their meaning in the journal.
		assertEquals("500", e.oldFileHandleId());
		assertEquals("97", e.newFileHandleId());

		// Again: nothing left to roll back.
		RepointStep.Result again = step.rollback(m, store);
		assertEquals(0, again.swapped());
		assertEquals(3, again.alreadyDone());
	}

	@Test
	public void testRollbackNeedsTheLegacyObject() {
		step.repoint(m, "sha", copy, verify);
		store.objects.remove(InMemoryObjectStore.path(LEGACY, m.files().get(1).key()));

		RepointStep.Result r = step.rollback(m, store);

		assertFalse(r.ok());
		assertEquals(2, r.swapped());
		assertTrue(r.failures().get(0).contains("syn103.1: the legacy object"), r.failures().toString());
		verify(synapse, never()).swapFileHandle("syn103", 1, "98", "501");
		assertEquals(Journal.SWAPPED, journal.stateByVersion().get("syn103.1").action());
	}

	@Test
	public void testRepointAfterRollback() {
		step.repoint(m, "sha", copy, verify);
		step.rollback(m, store);

		// The file handles made the first time are used again.
		RepointStep.Result r = step.repoint(m, "sha", copy, verify);

		assertEquals(0, r.fileHandlesCreated());
		assertEquals(3, r.swapped());
		verify(synapse, times(2)).createUserSignedFileHandle(any());
	}
}
