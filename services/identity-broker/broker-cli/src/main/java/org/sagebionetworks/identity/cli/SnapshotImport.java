package org.sagebionetworks.identity.cli;

import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;

import org.sagebionetworks.identity.http.BrokerAdminClient;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.idp.IdentityProviderAdmin;
import org.sagebionetworks.identity.idp.KeycloakIdentityProviderAdmin;
import org.sagebionetworks.identity.idp.LegacyUserSpec;
import org.sagebionetworks.identity.snapshot.SnapshotFiles;
import org.sagebionetworks.identity.snapshot.SnapshotUser;

/**
 * Loads a verified snapshot into the login service and the broker.
 *
 * <pre>
 * java -cp identity-broker-cli.jar org.sagebionetworks.identity.cli.SnapshotImport \
 *   --snapshot snapshot.json --keycloak-url http://127.0.0.1:8180 \
 *   --broker-url http://127.0.0.1:8190/identity-broker/v1 \
 *   [--realm synapse-id] [--keycloak-admin admin] [--keycloak-password admin] \
 *   [--broker-admin-password broker-admin] [--google-alias google] [--ras-alias ras]
 *   [--legacy-provider synapse-legacy]
 * </pre>
 *
 * For each user it creates the login-service user (lower-case user name, the
 * snapshot's primary email unverified, attribute synapseUserId, federation
 * link to synapse-legacy), links a Google binding as identity provider
 * {@code google} and an NIH Researcher Auth Service binding as {@code ras}, so
 * that the user's first sign-in there lands on that user, and posts the broker
 * binding with the login-service user id. It ends with a SNAPSHOT_IMPORT audit row carrying the snapshot's
 * SHA-256. Re-running it is safe: existing users and bindings that match are
 * kept.
 */
public class SnapshotImport {

	public static final String GOOGLE_PROVIDER = "GOOGLE_OAUTH_2_0";
	/** Synapse's provider name for NIH's Researcher Auth Service, an OIDC login like Google's. */
	public static final String RAS_PROVIDER = "NIH_RESEARCHER_AUTH_SERVICE";

	public static void main(String[] argv) throws Exception {
		Args args = new Args(argv);
		SnapshotFiles.Verified snapshot = SnapshotFiles.readVerified(Path.of(args.required("snapshot")));
		JsonHttp http = new JsonHttp();
		IdentityProviderAdmin idp = new KeycloakIdentityProviderAdmin(http, args.required("keycloak-url"),
				args.get("realm", "synapse-id"), args.get("keycloak-admin", "admin"),
				args.get("keycloak-password", "admin"), args.get("legacy-provider", "synapse-legacy"),
				Clock.systemUTC());
		BrokerAdminClient broker = new BrokerAdminClient(http, args.required("broker-url"),
				args.get("broker-admin-password", "broker-admin"));
		Result r = new SnapshotImport(idp, broker, Map.of(GOOGLE_PROVIDER, args.get("google-alias", "google"),
				RAS_PROVIDER, args.get("ras-alias", "ras"))).run(snapshot);
		System.out.println("Imported " + r.imported + " users, skipped " + r.skipped + ", failed " + r.failed
				+ "; snapshot SHA-256 " + snapshot.sha256());
		if (r.failed > 0) {
			System.exit(1);
		}
	}

	private final IdentityProviderAdmin idp;
	private final BrokerAdminClient broker;
	/** Synapse's OIDC provider name to the login service's identity provider alias. */
	private final Map<String, String> providerAliases;

	public SnapshotImport(IdentityProviderAdmin idp, BrokerAdminClient broker, String googleAlias) {
		this(idp, broker, Map.of(GOOGLE_PROVIDER, googleAlias));
	}

	public SnapshotImport(IdentityProviderAdmin idp, BrokerAdminClient broker, Map<String, String> providerAliases) {
		this.idp = idp;
		this.broker = broker;
		this.providerAliases = Map.copyOf(providerAliases);
	}

	static final class Result {
		int imported;
		int skipped;
		int failed;
	}

	Result run(SnapshotFiles.Verified snapshot) {
		Result result = new Result();
		String sha = snapshot.sha256();
		for (SnapshotUser u : snapshot.snapshot().users()) {
			if (u.primaryEmail() == null) {
				System.err.println("Skipping " + u.userName() + " (" + u.synapseUserId()
						+ "): no verified email to send the code to");
				result.skipped++;
				continue;
			}
			try {
				String loginSub = idp.createLegacyUser(new LegacyUserSpec(u.userName(), u.primaryEmail(), u.synapseUserId()));
				for (SnapshotUser.OidcBinding b : u.oidcBindings()) {
					String alias = providerAliases.get(b.provider());
					if (alias != null) {
						idp.linkFederatedIdentity(loginSub, alias, b.subject(), u.primaryEmail());
					} else {
						System.err.println("Not linking " + b.provider() + " for " + u.userName()
								+ ": no such provider in the sandbox login service");
					}
				}
				JsonHttp.Response r = broker.createBinding(loginSub, u.synapseUserId(), "SNAPSHOT", sha);
				if (!r.isSuccess()) {
					throw new IllegalStateException("broker binding answered " + r.status() + ": " + r.body());
				}
				result.imported++;
			} catch (RuntimeException e) {
				System.err.println("Failed " + u.userName() + " (" + u.synapseUserId() + "): " + e.getMessage());
				result.failed++;
			}
		}
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("event", "SNAPSHOT_IMPORT");
		row.put("snapshotSha256", sha);
		row.put("outcome", "IMPORTED " + result.imported + " SKIPPED " + result.skipped + " FAILED " + result.failed);
		JsonHttp.Response audit = broker.appendAudit(row);
		if (!audit.isSuccess()) {
			throw new IllegalStateException("broker audit answered " + audit.status() + ": " + audit.body());
		}
		return result;
	}
}
