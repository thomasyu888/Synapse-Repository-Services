package org.sagebionetworks.identity.synapse;

/** One EntityHeader of an entity path. {@code type} is the concrete type. */
public record PathEntry(String id, String name, String type) {

	public static final String PROJECT = "org.sagebionetworks.repo.model.Project";
	public static final String FOLDER = "org.sagebionetworks.repo.model.Folder";

	/** Projects and folders hold files; anything else uploads into its parent. */
	public boolean isContainer() {
		return PROJECT.equals(type) || FOLDER.equals(type);
	}

	/** The id without its {@code syn} prefix. */
	public String numericId() {
		return SynapseIds.numeric(id);
	}
}
