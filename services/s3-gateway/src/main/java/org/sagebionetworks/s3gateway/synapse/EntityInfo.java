package org.sagebionetworks.s3gateway.synapse;

import java.time.Instant;

/**
 * The fields of a Synapse entity the gateway reads.
 *
 * @param id               e.g. syn123
 * @param concreteType     e.g. org.sagebionetworks.repo.model.FileEntity
 * @param versionNumber    null for entities without versions
 * @param dataFileHandleId the file handle of this version, for a FileEntity; null otherwise
 * @param modifiedOn       when this version was last modified
 */
public record EntityInfo(String id, String concreteType, String name, String parentId, Long versionNumber,
		String dataFileHandleId, Instant modifiedOn) {

	public static final String FILE_ENTITY = "org.sagebionetworks.repo.model.FileEntity";
	public static final String PROJECT = "org.sagebionetworks.repo.model.Project";
	public static final String FOLDER = "org.sagebionetworks.repo.model.Folder";

	public boolean isFile() {
		return FILE_ENTITY.equals(concreteType);
	}

	public boolean isProject() {
		return PROJECT.equals(concreteType);
	}
}
