package org.sagebionetworks.identity.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.http.BrokerAdminClient;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.idp.IdentityProviderAdmin;
import org.sagebionetworks.identity.idp.LegacyUserSpec;
import org.sagebionetworks.identity.snapshot.Snapshot;
import org.sagebionetworks.identity.snapshot.SnapshotFiles;
import org.sagebionetworks.identity.snapshot.SnapshotUser;

@ExtendWith(MockitoExtension.class)
public class SnapshotImportTest {

	static final String SHA = "ab".repeat(32);

	@Mock
	IdentityProviderAdmin idp;
	@Mock
	BrokerAdminClient broker;

	static JsonHttp.Response ok() {
		return new JsonHttp.Response(201, "{}", Map.of());
	}

	@Test
	public void testImport() {
		SnapshotUser researcher = new SnapshotUser("3350001", "Researcher", "researcher@example.org",
				List.of("researcher@example.org"), List.of());
		SnapshotUser gwen = new SnapshotUser("3350002", "gwen", "gwen@mock-google.example",
				List.of("gwen@mock-google.example"),
				List.of(new SnapshotUser.OidcBinding("GOOGLE_OAUTH_2_0", "0a000000-0000-4000-8000-000000000001"),
						new SnapshotUser.OidcBinding("ORCID", "0000-0001")));
		SnapshotUser noEmail = new SnapshotUser("3350003", "noemail", null, List.of(), List.of());
		Snapshot s = new Snapshot("2026-11-13T12:00:00.000Z", "synapse db dev", List.of(researcher, gwen, noEmail));

		when(idp.createLegacyUser(new LegacyUserSpec("Researcher", "researcher@example.org", "3350001"))).thenReturn("kc-1");
		when(idp.createLegacyUser(new LegacyUserSpec("gwen", "gwen@mock-google.example", "3350002"))).thenReturn("kc-2");
		when(broker.createBinding(anyString(), anyString(), eq("SNAPSHOT"), eq(SHA))).thenReturn(ok());
		when(broker.appendAudit(any())).thenReturn(ok());

		SnapshotImport.Result r = new SnapshotImport(idp, broker, "google").run(new SnapshotFiles.Verified(s, SHA));

		assertEquals(2, r.imported);
		assertEquals(1, r.skipped);
		assertEquals(0, r.failed);
		verify(broker).createBinding("kc-1", "3350001", "SNAPSHOT", SHA);
		verify(broker).createBinding("kc-2", "3350002", "SNAPSHOT", SHA);
		verify(idp).linkFederatedIdentity("kc-2", "google", "0a000000-0000-4000-8000-000000000001", "gwen@mock-google.example");
		verify(idp, never()).linkFederatedIdentity(any(), any(), eq("0000-0001"), any());

		@SuppressWarnings("unchecked")
		ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);
		verify(broker).appendAudit(row.capture());
		assertEquals("SNAPSHOT_IMPORT", row.getValue().get("event"));
		assertEquals(SHA, row.getValue().get("snapshotSha256"));
	}

	@Test
	public void testImportLinksRasLikeGoogle() {
		SnapshotUser nora = new SnapshotUser("3350004", "nora", "nora@mock-ras.example",
				List.of("nora@mock-ras.example"),
				List.of(new SnapshotUser.OidcBinding("NIH_RESEARCHER_AUTH_SERVICE", "0b000000-0000-4000-8000-000000000001")));
		SnapshotUser gwen = new SnapshotUser("3350002", "gwen", "gwen@mock-google.example", List.of(),
				List.of(new SnapshotUser.OidcBinding("GOOGLE_OAUTH_2_0", "0a000000-0000-4000-8000-000000000001")));
		when(idp.createLegacyUser(new LegacyUserSpec("nora", "nora@mock-ras.example", "3350004"))).thenReturn("kc-4");
		when(idp.createLegacyUser(new LegacyUserSpec("gwen", "gwen@mock-google.example", "3350002"))).thenReturn("kc-2");
		when(broker.createBinding(anyString(), anyString(), eq("SNAPSHOT"), eq(SHA))).thenReturn(ok());
		when(broker.appendAudit(any())).thenReturn(ok());

		SnapshotImport.Result r = new SnapshotImport(idp, broker,
				Map.of(SnapshotImport.GOOGLE_PROVIDER, "google", SnapshotImport.RAS_PROVIDER, "ras"))
				.run(new SnapshotFiles.Verified(new Snapshot("t", "s", List.of(nora, gwen)), SHA));

		assertEquals(2, r.imported);
		assertEquals(0, r.failed);
		verify(idp).linkFederatedIdentity("kc-4", "ras", "0b000000-0000-4000-8000-000000000001", "nora@mock-ras.example");
		verify(idp).linkFederatedIdentity("kc-2", "google", "0a000000-0000-4000-8000-000000000001", "gwen@mock-google.example");
		verify(broker).createBinding("kc-4", "3350004", "SNAPSHOT", SHA);
	}

	@Test
	public void testRasNotLinkedWithoutItsAlias() {
		// The Google-only constructor, as before RAS: a RAS binding is left out, the user is still imported.
		SnapshotUser nora = new SnapshotUser("3350004", "nora", "nora@mock-ras.example", List.of(),
				List.of(new SnapshotUser.OidcBinding("NIH_RESEARCHER_AUTH_SERVICE", "0b000000-0000-4000-8000-000000000001")));
		when(idp.createLegacyUser(any())).thenReturn("kc-4");
		when(broker.createBinding(any(), any(), any(), any())).thenReturn(ok());
		when(broker.appendAudit(any())).thenReturn(ok());

		SnapshotImport.Result r = new SnapshotImport(idp, broker, "google")
				.run(new SnapshotFiles.Verified(new Snapshot("t", "s", List.of(nora)), SHA));

		assertEquals(1, r.imported);
		verify(idp, never()).linkFederatedIdentity(any(), any(), any(), any());
		verify(broker).createBinding("kc-4", "3350004", "SNAPSHOT", SHA);
	}

	@Test
	public void testBrokerConflictCountsAsFailure() {
		SnapshotUser researcher = new SnapshotUser("3350001", "researcher", "r@example.org", List.of(), List.of());
		when(idp.createLegacyUser(any())).thenReturn("kc-1");
		when(broker.createBinding(any(), any(), any(), any()))
				.thenReturn(new JsonHttp.Response(409, "{\"code\":\"ALREADY_LINKED\"}", Map.of()));
		when(broker.appendAudit(any())).thenReturn(ok());
		SnapshotImport.Result r = new SnapshotImport(idp, broker, "google")
				.run(new SnapshotFiles.Verified(new Snapshot("t", "s", List.of(researcher)), SHA));
		assertEquals(1, r.failed);
	}
}
