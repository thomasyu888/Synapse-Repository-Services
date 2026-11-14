package org.sagebionetworks.identity.cli.migration;

import java.util.List;

/**
 * What {@code index} found in one project, frozen before anything moves ({@code manifest.json}, with its SHA-256 in
 * {@code manifest.json.sha256} and in the broker's audit log). Every later step reads it back and checks the SHA-256,
 * so the copy, the verification, the swap and the cut-over are all about the same files.
 *
 * @param projectId        the project's numeric id
 * @param legacyBucket     Synapse's own bucket, where the files are now
 * @param files            each legacy file handle the project's FileEntity versions use, once: one copy and one new
 *                         file handle for it, in the project
 * @param skipped          versions left as they are, and why
 * @param secondPass       what else in the project points at legacy files (wikis, table columns): left for a
 *                         second pass
 * @param containerStorage the project's and its folders' upload settings ({@code PROJECT_SETTING}): uploads, and the
 *                         broker's download check, follow the nearest one
 */
public record Manifest(int format, String projectId, String createdOn, String source, String legacyBucket,
		Summary summary, List<LegacyFile> files, List<SkippedVersion> skipped, List<SecondPass> secondPass,
		List<ContainerStorage> containerStorage) {

	public static final int FORMAT = 1;

	public record Summary(int versions, int fileHandles, long bytes, int sharedFileHandles, int legacyObjectsToRetire,
			int legacyObjectsKept, int skippedVersions, int secondPass) {
	}

	/** A FileEntity version, and the container whose storage location its downloads are checked against. */
	public record Version(String entityId, long versionNumber, String parentId) {
	}

	/**
	 * One legacy file handle.
	 *
	 * @param targetKey          where its copy goes in the project's bucket, {@code {createdBy}/{uuid}/{fileName}}:
	 *                           the uuid is derived from the project and the file handle, so re-running a step never
	 *                           makes a second copy
	 * @param versions           the project's versions that use it, each to be swapped onto the new file handle
	 * @param otherUses          what else uses it or its object, which then stays in the legacy bucket
	 * @param retireLegacyObject whether its object can be retired after the cut-over: nothing outside this project's
	 *                           migrated versions uses it or any file handle on the same object
	 */
	public record LegacyFile(String fileHandleId, String createdBy, String bucket, String key, String fileName,
			String contentType, long contentSize, String contentMd5, String previewId, String targetKey,
			List<Version> versions, OtherUses otherUses, boolean retireLegacyObject) {
	}

	/**
	 * Uses of a file handle, or of its object, besides this project's versions.
	 *
	 * @param projects             other projects whose versions use the file handle: each gets its own copy when it is
	 *                             migrated
	 * @param outsideProjects      versions in no project (the trash), as {@code syn{id}.{version}}
	 * @param wikis                wiki pages that use it (markdown or attachment), anywhere
	 * @param submissions          evaluation submissions that hold it
	 * @param fileHandlesOnSameKey other file handles on the same legacy object that this project does not migrate (a
	 *                             copied file handle, a profile image, a message): the object stays for them
	 */
	public record OtherUses(List<String> projects, List<String> outsideProjects, List<String> wikis,
			List<String> submissions, List<String> fileHandlesOnSameKey) {

		public static final OtherUses NONE = new OtherUses(List.of(), List.of(), List.of(), List.of(), List.of());

		public static boolean none(OtherUses u) {
			return u.projects().isEmpty() && u.outsideProjects().isEmpty() && u.wikis().isEmpty()
					&& u.submissions().isEmpty() && u.fileHandlesOnSameKey().isEmpty();
		}
	}

	public record SkippedVersion(String entityId, long versionNumber, String fileHandleId, String reason) {
	}

	/**
	 * @param kind {@code WIKI} (a wiki page's markdown and attachments in the legacy bucket) or {@code TABLE} (a table
	 *             with file-handle columns, whose file handles this index does not read)
	 */
	public record SecondPass(String kind, String ownerId, String detail, List<String> fileHandleIds) {
	}

	public record ContainerStorage(String containerId, List<Long> locations) {
	}
}
