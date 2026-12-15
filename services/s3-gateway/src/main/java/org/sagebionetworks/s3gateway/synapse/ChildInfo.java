package org.sagebionetworks.s3gateway.synapse;

import java.time.Instant;

/**
 * One child of a folder or project, as Synapse lists it (an EntityHeader).
 *
 * @param id         e.g. syn123
 * @param type       the child's concrete type, e.g. {@link EntityInfo#FOLDER} or {@link EntityInfo#FILE_ENTITY}
 * @param modifiedOn when the child, its current version for a file, was last modified
 */
public record ChildInfo(String id, String name, String type, Instant modifiedOn) {

	public boolean isFile() {
		return EntityInfo.FILE_ENTITY.equals(type);
	}

	public boolean isFolder() {
		return EntityInfo.FOLDER.equals(type);
	}
}
