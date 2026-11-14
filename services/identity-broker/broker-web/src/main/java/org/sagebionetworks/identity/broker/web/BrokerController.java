package org.sagebionetworks.identity.broker.web;

import java.util.LinkedHashMap;
import java.util.Map;

import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.broker.config.BrokerConfig;
import org.sagebionetworks.identity.broker.service.AdminService;
import org.sagebionetworks.identity.broker.service.CredentialRequest;
import org.sagebionetworks.identity.broker.service.CredentialResponse;
import org.sagebionetworks.identity.broker.service.CredentialService;
import org.sagebionetworks.identity.broker.service.LinkResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The broker's REST API under {@code /identity-broker/v1} (the WAR's context
 * path plus the DispatcherServlet's {@code /v1/*}). See identity/CONTRACT.md.
 */
@RestController
public class BrokerController {

	public static final String SYNAPSE_AUTHORIZATION = "X-Synapse-Authorization";

	private final BrokerConfig config;
	private final CredentialService credentials;
	private final AdminService admin;
	private final AdminAuthenticator adminAuth;

	public BrokerController(BrokerConfig config, CredentialService credentials, AdminService admin,
			AdminAuthenticator adminAuth) {
		this.config = config;
		this.credentials = credentials;
		this.admin = admin;
		this.adminAuth = adminAuth;
	}

	/** Where clients sign in; no auth. */
	@GetMapping(path = "/config", produces = MediaType.APPLICATION_JSON_VALUE)
	public Map<String, String> config() {
		Map<String, String> m = new LinkedHashMap<>();
		m.put("issuer", config.issuer());
		m.put("webClientId", config.webClientId());
		m.put("sdkClientId", config.sdkClientId());
		m.put("directLoginClientId", config.directLoginClientId());
		m.put("authorizationEndpoint", config.authorizationEndpoint());
		m.put("tokenEndpoint", config.tokenEndpoint());
		return m;
	}

	@GetMapping(path = "/health", produces = MediaType.APPLICATION_JSON_VALUE)
	public Map<String, String> health() {
		return Map.of("status", "ok");
	}

	@PostMapping(path = "/credentials", produces = MediaType.APPLICATION_JSON_VALUE)
	public CredentialResponse credentials(@RequestHeader(name = "Authorization", required = false) String authorization,
			@RequestHeader(name = SYNAPSE_AUTHORIZATION, required = false) String synapseAuthorization,
			@RequestBody(required = false) CredentialRequest request) {
		return credentials.issueCredentials(authorization, synapseAuthorization, request);
	}

	@PostMapping(path = "/link", produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<LinkResponse> link(@RequestHeader(name = "Authorization", required = false) String authorization,
			@RequestHeader(name = SYNAPSE_AUTHORIZATION, required = false) String synapseAuthorization) {
		return ResponseEntity.status(HttpStatus.CREATED).body(credentials.link(authorization, synapseAuthorization));
	}

	@GetMapping(path = "/audit", produces = MediaType.APPLICATION_JSON_VALUE)
	public AdminService.AuditView audit(@RequestHeader(name = "Authorization", required = false) String authorization,
			@RequestParam(name = "verify", defaultValue = "false") boolean verify) {
		adminAuth.require(authorization);
		return admin.readAudit(verify);
	}

	@PostMapping(path = "/admin/bindings", produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<Object> createBinding(
			@RequestHeader(name = "Authorization", required = false) String authorization,
			@RequestBody(required = false) AdminService.BindingRequest request) {
		adminAuth.require(authorization);
		AdminService.BindingResult r = admin.createBinding(request);
		return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK).body(r.binding());
	}

	@PostMapping(path = "/admin/audit", produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<AuditEntry> appendAudit(
			@RequestHeader(name = "Authorization", required = false) String authorization,
			@RequestBody(required = false) AdminService.AuditRequest request) {
		adminAuth.require(authorization);
		return ResponseEntity.status(HttpStatus.CREATED).body(admin.appendOperatorAudit(request));
	}
}
