package org.sagebionetworks.identity.cli;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.snapshot.Snapshot;
import org.sagebionetworks.identity.snapshot.SnapshotFiles;
import org.sagebionetworks.identity.snapshot.SnapshotUser;

/**
 * Freezes Synapse's identities into {@code snapshot.json} plus
 * {@code snapshot.json.sha256}. Run once by an operator with a read-only
 * database user; it only reads, inside one read-only consistent-snapshot
 * transaction.
 *
 * <pre>
 * java -cp identity-broker-cli.jar org.sagebionetworks.identity.cli.SnapshotExport \
 *   --jdbc-url jdbc:mysql://mysql8:3306/devdb --user reader --password ... --out snapshot.json
 * </pre>
 *
 * Reads USER_GROUP (individuals), PRINCIPAL_ALIAS (USER_NAME, USER_EMAIL),
 * NOTIFICATION_EMAIL (the primary email) and PRINCIPAL_OIDC_BINDING.
 * Bootstrap individuals (admin 1, anonymous 273950, the data-access
 * notification sender 3412389) are left out; {@code --exclude-ids} changes
 * the list.
 */
public class SnapshotExport {

	static final String DEFAULT_EXCLUDED = "1,273950,3412389";

	static final String SQL_INDIVIDUALS = "SELECT ID FROM USER_GROUP WHERE ISINDIVIDUAL = 1 ORDER BY ID";
	static final String SQL_ALIASES = "SELECT PRINCIPAL_ID, TYPE, ALIAS_DISPLAY FROM PRINCIPAL_ALIAS"
			+ " WHERE TYPE IN ('USER_NAME', 'USER_EMAIL') ORDER BY PRINCIPAL_ID, ID";
	static final String SQL_NOTIFICATION_EMAILS = "SELECT N.PRINCIPAL_ID, A.ALIAS_DISPLAY FROM NOTIFICATION_EMAIL N"
			+ " JOIN PRINCIPAL_ALIAS A ON A.ID = N.ALIAS_ID";
	static final String SQL_OIDC_BINDINGS = "SELECT PRINCIPAL_ID, PROVIDER, SUBJECT FROM PRINCIPAL_OIDC_BINDING"
			+ " ORDER BY PRINCIPAL_ID, ID";

	public static void main(String[] argv) throws Exception {
		Args args = new Args(argv);
		Path out = Path.of(args.get("out", "snapshot.json"));
		Set<Long> excluded = Arrays.stream(args.get("exclude-ids", DEFAULT_EXCLUDED).split(","))
				.map(String::trim).filter(s -> !s.isEmpty()).map(Long::valueOf).collect(Collectors.toSet());
		try (Connection c = DriverManager.getConnection(args.required("jdbc-url"), args.required("user"),
				args.get("password", ""))) {
			Snapshot s = export(c, excluded);
			String sha = SnapshotFiles.write(out, s);
			System.out.println("Wrote " + out + " (" + s.users().size() + " users), SHA-256 " + sha);
		}
	}

	static Snapshot export(Connection c, Set<Long> excluded) throws SQLException {
		c.setReadOnly(true);
		c.setAutoCommit(false);
		try (Statement st = c.createStatement()) {
			st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
		}
		try {
			Map<Long, Row> rows = new LinkedHashMap<>();
			try (PreparedStatement ps = c.prepareStatement(SQL_INDIVIDUALS); ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					long id = rs.getLong(1);
					if (!excluded.contains(id)) {
						rows.put(id, new Row());
					}
				}
			}
			try (PreparedStatement ps = c.prepareStatement(SQL_ALIASES); ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					Row r = rows.get(rs.getLong(1));
					if (r == null) {
						continue;
					}
					if ("USER_NAME".equals(rs.getString(2))) {
						r.userName = rs.getString(3);
					} else {
						r.emails.add(rs.getString(3));
					}
				}
			}
			try (PreparedStatement ps = c.prepareStatement(SQL_NOTIFICATION_EMAILS); ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					Row r = rows.get(rs.getLong(1));
					if (r != null) {
						r.notificationEmail = rs.getString(2);
					}
				}
			}
			try (PreparedStatement ps = c.prepareStatement(SQL_OIDC_BINDINGS); ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					Row r = rows.get(rs.getLong(1));
					if (r != null) {
						r.bindings.add(new SnapshotUser.OidcBinding(rs.getString(2), rs.getString(3)));
					}
				}
			}
			String schema = c.getCatalog();
			c.rollback();
			return toSnapshot(rows, schema, Instant.now());
		} catch (SQLException | RuntimeException e) {
			c.rollback();
			throw e;
		}
	}

	static final class Row {
		String userName;
		String notificationEmail;
		final Set<String> emails = new TreeSet<>();
		final List<SnapshotUser.OidcBinding> bindings = new ArrayList<>();
	}

	static Snapshot toSnapshot(Map<Long, Row> rows, String schema, Instant now) {
		List<SnapshotUser> users = new ArrayList<>();
		for (Map.Entry<Long, Row> e : rows.entrySet()) {
			Row r = e.getValue();
			if (r.userName == null) {
				continue; // not a real account
			}
			String primary = r.notificationEmail != null ? r.notificationEmail
					: r.emails.isEmpty() ? null : r.emails.iterator().next();
			users.add(new SnapshotUser(String.valueOf(e.getKey()), r.userName, primary, List.copyOf(r.emails),
					List.copyOf(r.bindings)));
		}
		return new Snapshot(AuditEntry.formatAt(now), "synapse db " + schema, users);
	}
}
