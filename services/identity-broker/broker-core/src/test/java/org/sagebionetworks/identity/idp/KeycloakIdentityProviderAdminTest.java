package org.sagebionetworks.identity.idp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.testutil.FakeHttpServer;

import com.fasterxml.jackson.databind.JsonNode;

public class KeycloakIdentityProviderAdminTest {

	FakeHttpServer kc;
	KeycloakIdentityProviderAdmin admin;

	@BeforeEach
	public void before() throws Exception {
		kc = new FakeHttpServer();
		kc.on("POST /realms/master/protocol/openid-connect/token", 200, "{\"access_token\":\"adm\",\"expires_in\":60}");
		kc.on("GET /admin/realms/synapse-id/components", 200,
				"[{\"id\":\"synapse-legacy\",\"name\":\"synapse-legacy\",\"providerId\":\"synapse-legacy\"}]");
		admin = new KeycloakIdentityProviderAdmin(new JsonHttp(), kc.url(), "synapse-id", "admin", "admin",
				"synapse-legacy", Clock.systemUTC());
	}

	@AfterEach
	public void after() {
		kc.close();
	}

	@Test
	public void testCreateLegacyUser() throws Exception {
		kc.on("POST /admin/realms/synapse-id/users", 201, "",
				Map.of("Location", kc.url() + "/admin/realms/synapse-id/users/kc-uuid-1"));

		String id = admin.createLegacyUser(new LegacyUserSpec("Researcher", "researcher@example.org", "3350001"));

		assertEquals("kc-uuid-1", id);
		FakeHttpServer.Recorded create = kc.requests.stream()
				.filter(r -> r.method().equals("POST") && r.pathAndQuery().equals("/admin/realms/synapse-id/users"))
				.findFirst().orElseThrow();
		assertEquals("Bearer adm", create.header("Authorization"));
		JsonNode rep = JsonHttp.mapper().readTree(create.body());
		assertEquals("researcher", rep.get("username").asText());
		assertEquals("researcher@example.org", rep.get("email").asText());
		assertEquals(false, rep.get("emailVerified").asBoolean());
		assertEquals("synapse-legacy", rep.get("federationLink").asText());
		assertEquals("3350001", rep.get("attributes").get("synapseUserId").get(0).asText());
		// The admin token was fetched once with the master realm's admin-cli.
		assertTrue(kc.requests.get(0).body().contains("client_id=admin-cli"));
	}

	@Test
	public void testCreateExistingSameUserIsIdempotent() {
		kc.on("POST /admin/realms/synapse-id/users", 409, "{\"errorMessage\":\"User exists with same username\"}");
		kc.on("GET /admin/realms/synapse-id/users", 200, "[{\"id\":\"kc-uuid-1\",\"username\":\"researcher\"}]");
		kc.on("GET /admin/realms/synapse-id/users/kc-uuid-1", 200,
				"{\"id\":\"kc-uuid-1\",\"username\":\"researcher\",\"attributes\":{\"synapseUserId\":[\"3350001\"]}}");
		assertEquals("kc-uuid-1",
				admin.createLegacyUser(new LegacyUserSpec("researcher", "researcher@example.org", "3350001")));
	}

	@Test
	public void testCreateExistingOtherUserRefused() {
		kc.on("POST /admin/realms/synapse-id/users", 409, "{}");
		kc.on("GET /admin/realms/synapse-id/users", 200, "[{\"id\":\"kc-uuid-1\",\"username\":\"researcher\"}]");
		kc.on("GET /admin/realms/synapse-id/users/kc-uuid-1", 200,
				"{\"id\":\"kc-uuid-1\",\"attributes\":{\"synapseUserId\":[\"999\"]}}");
		assertThrows(IdentityProviderAdminException.class,
				() -> admin.createLegacyUser(new LegacyUserSpec("researcher", "r@example.org", "3350001")));
	}

	@Test
	public void testLinkFederatedIdentity() throws Exception {
		kc.on("POST /admin/realms/synapse-id/users/kc-uuid-1/federated-identity/google", 204, "");
		admin.linkFederatedIdentity("kc-uuid-1", "google", "0a000000-0000-4000-8000-000000000001", "gwen");
		FakeHttpServer.Recorded link = kc.requests.get(kc.requests.size() - 1);
		JsonNode rep = JsonHttp.mapper().readTree(link.body());
		assertEquals("google", rep.get("identityProvider").asText());
		assertEquals("0a000000-0000-4000-8000-000000000001", rep.get("userId").asText());
	}

	@Test
	public void testMissingLegacyComponent() {
		kc.on("GET /admin/realms/synapse-id/components", 200, "[]");
		assertThrows(IdentityProviderAdminException.class, admin::legacyComponentId);
	}

	@Test
	public void testCognitoStubIsUnsupported() {
		CognitoIdentityProviderAdmin cognito = new CognitoIdentityProviderAdmin();
		assertThrows(UnsupportedOperationException.class,
				() -> cognito.createLegacyUser(new LegacyUserSpec("a", "a@example.org", "1")));
		assertThrows(UnsupportedOperationException.class, () -> cognito.linkFederatedIdentity("u", "google", "s", "n"));
	}
}
