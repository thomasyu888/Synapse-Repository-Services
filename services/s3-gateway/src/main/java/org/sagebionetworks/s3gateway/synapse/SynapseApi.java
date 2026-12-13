package org.sagebionetworks.s3gateway.synapse;

import java.net.URI;
import java.util.List;
import java.util.Optional;

/**
 * The few Synapse REST calls the gateway makes. Each takes the caller's own token, or null for an anonymous call, and
 * sends it as {@code Authorization: Bearer}. Synapse makes every access decision: an implementation only carries the
 * calls and turns Synapse's error responses into {@link SynapseApiException}.
 */
public interface SynapseApi {

	/** GET /repo/v1/userProfile: whom the token belongs to. */
	UserProfileInfo getMyProfile(String token);

	/**
	 * POST /repo/v1/entity/child with {"parentId", "entityName"}: the child's ID, or empty when Synapse answers 404.
	 * Synapse checks READ on the parent and the child.
	 *
	 * @param parentId null to look up a project by its name, since projects are the children of Synapse's root
	 */
	Optional<String> lookupChild(String token, String parentId, String entityName);

	/**
	 * GET /repo/v1/entity/alias/{alias}: the ID of the entity with this alias, or empty when Synapse answers 404.
	 * Projects have aliases, for friendly URLs: letters, digits and underscores, unique regardless of case.
	 */
	Optional<String> getEntityIdForAlias(String token, String alias);

	/**
	 * POST /repo/v1/entity/children: one page of the folders and files in a folder or project, sorted by name. Synapse
	 * leaves out the children the caller may not see.
	 *
	 * @param nextPageToken null for the first page, else the token of the page before
	 */
	ChildrenPage getChildren(String token, String parentId, String nextPageToken);

	/** GET /repo/v1/entity/{id}, or /repo/v1/entity/{id}/version/{versionNumber} when versionNumber is not null. */
	EntityInfo getEntity(String token, String entityId, Long versionNumber);

	/** GET /repo/v1/entity/{id}/path: the root first, then the project, and the entity itself last. */
	List<PathElement> getEntityPath(String token, String entityId);

	/**
	 * GET /repo/v1/entity/{id}/permissions, its canDownload: Synapse's own download decision
	 * (EntityAuthorizationUtils.determineDownloadAccess), without a URL and so without a download record.
	 */
	boolean canDownload(String token, String entityId);

	/**
	 * GET /repo/v1/entity/{id}/filehandles, or /repo/v1/entity/{id}/version/{versionNumber}/filehandles: the file
	 * handle whose ID is fileHandleId (not the preview). Needs only READ.
	 */
	FileHandleInfo getFileHandle(String token, String entityId, Long versionNumber, String fileHandleId);

	/**
	 * GET /repo/v1/entity/{id}/filehandles: the file handle of the file's current version (not the preview). Needs
	 * only READ. Throws a 404 {@link SynapseApiException} when the file has none.
	 */
	FileHandleInfo getDataFileHandle(String token, String entityId);

	/**
	 * GET /file/v1/file/{fileHandleId}?fileAssociateType=FileEntity&fileAssociateId={entityId}&redirect=false: the
	 * presigned URL, after Synapse's download check (403 when it refuses). Synapse writes a FILE_DOWNLOAD record for
	 * each call, so callers keep the URL for its life rather than asking again.
	 */
	URI getDownloadUrl(String token, String fileHandleId, String entityId);

	/**
	 * GET /repo/v1/entity/{id}/actions/download: what the user must do before Synapse lets them download, each in
	 * plain words (accept an access requirement's terms, turn on two-factor authentication, ask for download
	 * permission). Empty when nothing is required.
	 */
	List<String> getRequiredDownloadActions(String token, String entityId);
}
