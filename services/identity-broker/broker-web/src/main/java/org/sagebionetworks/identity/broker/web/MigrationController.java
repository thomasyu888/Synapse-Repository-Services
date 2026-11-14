package org.sagebionetworks.identity.broker.web;

import org.sagebionetworks.identity.broker.service.MigrationWindowService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The migration window of a project's bucket (broker admin, HTTP basic {@code broker-admin}): see
 * {@link MigrationWindowService} and docs/legacy-storage-migration.md in synapse-in-a-box.
 */
@RestController
public class MigrationController {

	private final MigrationWindowService windows;
	private final AdminAuthenticator adminAuth;

	public MigrationController(MigrationWindowService windows, AdminAuthenticator adminAuth) {
		this.windows = windows;
		this.adminAuth = adminAuth;
	}

	@PostMapping(path = "/admin/migration/{projectId}/window", produces = MediaType.APPLICATION_JSON_VALUE)
	public MigrationWindowService.WindowView open(
			@RequestHeader(name = "Authorization", required = false) String authorization,
			@PathVariable("projectId") String projectId) {
		adminAuth.require(authorization);
		return windows.open(projectId);
	}

	@DeleteMapping(path = "/admin/migration/{projectId}/window", produces = MediaType.APPLICATION_JSON_VALUE)
	public MigrationWindowService.WindowView close(
			@RequestHeader(name = "Authorization", required = false) String authorization,
			@PathVariable("projectId") String projectId) {
		adminAuth.require(authorization);
		return windows.close(projectId);
	}

	@GetMapping(path = "/admin/migration/{projectId}/window", produces = MediaType.APPLICATION_JSON_VALUE)
	public MigrationWindowService.WindowView get(
			@RequestHeader(name = "Authorization", required = false) String authorization,
			@PathVariable("projectId") String projectId) {
		adminAuth.require(authorization);
		return windows.get(projectId);
	}
}
