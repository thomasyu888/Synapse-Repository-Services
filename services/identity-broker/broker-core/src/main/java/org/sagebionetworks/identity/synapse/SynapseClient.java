package org.sagebionetworks.identity.synapse;

import java.util.List;

/**
 * The few Synapse REST calls the broker and the legacy migrator make. Every
 * call except {@link #login2} runs with the end user's own Synapse access
 * token, never with an admin or service credential.
 */
public interface SynapseClient {

	/**
	 * POST /auth/v1/login2 {"username", "password"}.
	 *
	 * @return the Synapse access token
	 * @throws SynapseClientException with the HTTP status on a refusal
	 */
	String login2(String username, String password);

	/** GET /repo/v1/userProfile */
	SynapseUserProfile getMyUserProfile(String accessToken);

	/** GET /repo/v1/entity/{id}/path, root first */
	List<PathEntry> getEntityPath(String accessToken, String entityId);

	/** GET /repo/v1/entity/{id}/permissions */
	EntityPermissions getEntityPermissions(String accessToken, String entityId);

	/** GET /file/v1/entity/{containerId}/uploadDestination */
	UploadDestination getDefaultUploadDestination(String accessToken, String containerId);
}
