package org.sagebionetworks.identity.broker.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.broker.TestConfigs;
import org.sagebionetworks.identity.broker.config.BrokerConfig;
import org.sagebionetworks.identity.broker.config.BrokerWebConfig;
import org.sagebionetworks.identity.broker.dao.Binding;
import org.sagebionetworks.identity.broker.service.AdminService;
import org.sagebionetworks.identity.broker.service.BrokerException;
import org.sagebionetworks.identity.broker.service.CredentialRequest;
import org.sagebionetworks.identity.broker.service.CredentialResponse;
import org.sagebionetworks.identity.broker.service.CredentialService;
import org.sagebionetworks.identity.jwt.LoginTokenException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;

public class BrokerControllerTest {

	static final String ADMIN = "Basic " + java.util.Base64.getEncoder().encodeToString("broker-admin:broker-admin".getBytes());

	static CredentialService credentials = mock(CredentialService.class);
	static AdminService admin = mock(AdminService.class);
	static AnnotationConfigWebApplicationContext context;
	MockMvc mvc;

	@Configuration
	static class Mocks {
		@Bean
		BrokerConfig brokerConfig() {
			return TestConfigs.config();
		}

		@Bean
		CredentialService credentialService() {
			return credentials;
		}

		@Bean
		AdminService adminService() {
			return admin;
		}

		@Bean
		AdminAuthenticator adminAuthenticator() {
			return new AdminAuthenticator("broker-admin");
		}
	}

	@BeforeAll
	public static void startContext() {
		context = new AnnotationConfigWebApplicationContext();
		context.setServletContext(new MockServletContext());
		context.register(Mocks.class, BrokerWebConfig.class);
		context.refresh();
	}

	@AfterAll
	public static void stopContext() {
		context.close();
	}

	@BeforeEach
	public void before() {
		reset(credentials, admin);
		mvc = MockMvcBuilders.webAppContextSetup(context).build();
	}

	@Test
	public void testConfig() throws Exception {
		mvc.perform(get("/config"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.issuer").value("http://127.0.0.1:8180/realms/synapse-id"))
				.andExpect(jsonPath("$.webClientId").value("identity-broker-web"))
				.andExpect(jsonPath("$.sdkClientId").value("identity-broker-sdk"))
				.andExpect(jsonPath("$.tokenEndpoint").value("http://127.0.0.1:8180/realms/synapse-id/protocol/openid-connect/token"));
	}

	@Test
	public void testCorsPreflightFromWebClient() throws Exception {
		mvc.perform(options("/credentials").header("Origin", "http://127.0.0.1:8888")
				.header("Access-Control-Request-Method", "POST")
				.header("Access-Control-Request-Headers", "authorization,x-synapse-authorization,content-type"))
				.andExpect(status().isOk())
				.andExpect(header().string("Access-Control-Allow-Origin", "http://127.0.0.1:8888"))
				.andExpect(header().string("Access-Control-Allow-Headers",
						org.hamcrest.Matchers.containsStringIgnoringCase("x-synapse-authorization")));
	}

	@Test
	public void testCorsOtherOriginRefused() throws Exception {
		mvc.perform(options("/credentials").header("Origin", "http://evil.example")
				.header("Access-Control-Request-Method", "POST"))
				.andExpect(status().isForbidden());
	}

	@Test
	public void testCredentials() throws Exception {
		when(credentials.issueCredentials(eq("Bearer l"), eq("Bearer s"), eq(new CredentialRequest("syn102", "read_only"))))
				.thenReturn(new CredentialResponse("ASIA1", "secret", "tok", "2026-11-13T13:00:00Z", "us-east-1",
						"http://localhost.localstack.cloud:4566", "sandbox-project-100", "", "100", "7", "", null,
						"arn:k", "synapse-7", "arn:s"));
		mvc.perform(post("/credentials").header("Authorization", "Bearer l").header("X-Synapse-Authorization", "Bearer s")
				.header("Origin", "http://127.0.0.1:8888")
				.contentType("application/json").content("{\"entityId\":\"syn102\",\"permission\":\"read_only\"}"))
				.andExpect(status().isOk())
				.andExpect(header().string("Access-Control-Allow-Origin", "http://127.0.0.1:8888"))
				.andExpect(jsonPath("$.accessKeyId").value("ASIA1"))
				.andExpect(jsonPath("$.bucket").value("sandbox-project-100"))
				.andExpect(jsonPath("$.readPrefix").value(""))
				.andExpect(jsonPath("$.writePrefix").doesNotExist())
				.andExpect(jsonPath("$.sourceIdentity").value("synapse-7"));
	}

	@Test
	public void testLoginTokenRefusalIs401() throws Exception {
		when(credentials.issueCredentials(isNull(), any(), any()))
				.thenThrow(new LoginTokenException(LoginTokenException.MISSING_TOKEN, "required"));
		mvc.perform(post("/credentials").contentType("application/json").content("{\"entityId\":\"syn1\",\"permission\":\"read_only\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("MISSING_TOKEN"))
				.andExpect(jsonPath("$.reason").value("required"));
	}

	@Test
	public void testBrokerRefusalBody() throws Exception {
		when(credentials.issueCredentials(any(), any(), any()))
				.thenThrow(BrokerException.forbidden(BrokerException.NOT_LINKED, "not linked"));
		mvc.perform(post("/credentials").header("Authorization", "Bearer l").contentType("application/json").content("{}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_LINKED"));
	}

	@Test
	public void testBadJson() throws Exception {
		mvc.perform(post("/credentials").contentType("application/json").content("{not json"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@Test
	public void testAdminNeedsBasicAuth() throws Exception {
		mvc.perform(get("/audit").param("verify", "true"))
				.andExpect(status().isUnauthorized())
				.andExpect(header().exists("WWW-Authenticate"));
		mvc.perform(get("/audit").header("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString("broker-admin:wrong".getBytes())))
				.andExpect(status().isUnauthorized());
		mvc.perform(post("/admin/bindings").header("Authorization", "Bearer x").contentType("application/json").content("{}"))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(admin);
	}

	@Test
	public void testAudit() throws Exception {
		when(admin.readAudit(true)).thenReturn(new AdminService.AuditView(List.of(), true, null));
		mvc.perform(get("/audit").param("verify", "true").header("Authorization", ADMIN))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.chainValid").value(true))
				.andExpect(jsonPath("$.entries").isArray());
	}

	@Test
	public void testAdminBinding() throws Exception {
		when(admin.createBinding(new AdminService.BindingRequest("kc-1", "7", "SNAPSHOT", null)))
				.thenReturn(new AdminService.BindingResult(true, new Binding("kc-1", "7", "SNAPSHOT", null, Instant.EPOCH)));
		mvc.perform(post("/admin/bindings").header("Authorization", ADMIN).contentType("application/json")
				.content("{\"loginSub\":\"kc-1\",\"synapseUserId\":\"7\",\"source\":\"SNAPSHOT\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.loginSub").value("kc-1"))
				.andExpect(jsonPath("$.createdOn").value("1970-01-01T00:00:00Z"));
	}
}
