package org.sagebionetworks.identity.cli.migration;

import java.util.List;

/**
 * What {@link LegacyIndexReader} reads from Synapse's database for one project, as plain rows, for
 * {@link ManifestBuilder}.
 *
 * @param nodes          the project and everything under it (NODE)
 * @param revisions      every version of the project's FileEntities that has a file handle (NODE_REVISION)
 * @param files          the FILES rows of those file handles and of the project's wiki files
 * @param otherRevisions versions outside the project that use one of the project's file handles, with their project
 *                       (null: in no project, i.e. the trash)
 * @param sameKey        every FILES row on the same objects (key, then bucket) as the project's file handles
 * @param refs           wiki pages and submissions, anywhere, that use one of the project's file handles
 * @param ownWikiFiles   the markdown and attachments of the wiki pages of the project's entities
 * @param tableColumns   the project's tables' file-handle columns
 * @param settings       the upload settings of the project and its folders (PROJECT_SETTING)
 */
public record IndexRows(long projectId, String schema, List<NodeRow> nodes, List<RevisionRow> revisions,
		List<FileRow> files, List<OtherRevision> otherRevisions, List<FileRow> sameKey, List<FileRef> refs,
		List<WikiFile> ownWikiFiles, List<TableColumn> tableColumns, List<ContainerSetting> settings) {

	public record NodeRow(long id, String type, Long parentId) {
	}

	public record RevisionRow(long nodeId, long versionNumber, long fileHandleId) {
	}

	public record FileRow(long id, long createdBy, String metadataType, String contentType, Long contentSize,
			String contentMd5, String bucket, String name, String key, Long storageLocationId, String status,
			Long previewId) {
	}

	public record OtherRevision(long nodeId, long versionNumber, long fileHandleId, Long projectId) {
	}

	/** @param kind {@code WIKI_MARKDOWN}, {@code WIKI_ATTACHMENT} or {@code SUBMISSION}; ownerId the wiki or submission */
	public record FileRef(String kind, long ownerId, long fileHandleId) {
	}

	/** @param kind {@code WIKI_MARKDOWN} or {@code WIKI_ATTACHMENT} */
	public record WikiFile(long ownerEntityId, long wikiId, long fileHandleId, String kind) {
	}

	public record TableColumn(long tableId, String columnName) {
	}

	public record ContainerSetting(long containerId, String json) {
	}
}
