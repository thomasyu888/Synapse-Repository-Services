package org.sagebionetworks.identity.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.snapshot.Snapshot;
import org.sagebionetworks.identity.snapshot.SnapshotUser;

public class SnapshotExportTest {

	@Test
	public void testToSnapshot() {
		Map<Long, SnapshotExport.Row> rows = new LinkedHashMap<>();
		SnapshotExport.Row alice = new SnapshotExport.Row();
		alice.userName = "alice";
		alice.emails.add("z@example.org");
		alice.emails.add("alice@example.org");
		alice.notificationEmail = "z@example.org";
		alice.bindings.add(new SnapshotUser.OidcBinding("GOOGLE_OAUTH_2_0", "g-1"));
		rows.put(12L, alice);
		SnapshotExport.Row bob = new SnapshotExport.Row();
		bob.userName = "bob";
		bob.emails.add("bob@example.org");
		rows.put(13L, bob);
		SnapshotExport.Row nameless = new SnapshotExport.Row();
		rows.put(14L, nameless);

		Snapshot s = SnapshotExport.toSnapshot(rows, "devdb", Instant.parse("2026-11-13T12:00:00Z"));

		assertEquals("synapse db devdb", s.source());
		assertEquals("2026-11-13T12:00:00.000Z", s.createdOn());
		assertEquals(2, s.users().size());
		SnapshotUser a = s.users().get(0);
		assertEquals("12", a.synapseUserId());
		// The notification email is the primary one.
		assertEquals("z@example.org", a.primaryEmail());
		assertEquals(List.of("alice@example.org", "z@example.org"), a.emails());
		assertEquals("g-1", a.oidcBindings().get(0).subject());
		// Without a notification email, the first email.
		assertEquals("bob@example.org", s.users().get(1).primaryEmail());
	}

	@Test
	public void testQueriesOnlyRead() {
		for (String sql : List.of(SnapshotExport.SQL_INDIVIDUALS, SnapshotExport.SQL_ALIASES,
				SnapshotExport.SQL_NOTIFICATION_EMAILS, SnapshotExport.SQL_OIDC_BINDINGS)) {
			assertEquals(true, sql.startsWith("SELECT "), sql);
		}
	}
}
