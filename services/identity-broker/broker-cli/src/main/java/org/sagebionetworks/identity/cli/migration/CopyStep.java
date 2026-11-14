package org.sagebionetworks.identity.cli.migration;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.sagebionetworks.identity.cli.migration.Manifest.LegacyFile;

/**
 * {@code copy}: each legacy file of the manifest, server-side, into the project's bucket at its target key, SSE-KMS
 * with the project's key, tagged with where it came from ({@link ObjectTags#forCopy}). A copy already there (same
 * size, tagged with the same file handle) is kept, so the step can be run again after a failure.
 */
public class CopyStep {

	static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
			.withZone(ZoneOffset.UTC);

	public static final String COPIED = "COPIED";
	public static final String ALREADY_COPIED = "ALREADY_COPIED";
	public static final String FAILED = "FAILED";

	/** {@code copy.json}. */
	public record CopyReport(int format, String projectId, String manifestSha256, String targetBucket,
			String kmsKeyArn, String sessionArn, String copiedOn, List<CopiedObject> objects) {

		public long bytes() {
			return objects.stream().filter(o -> !FAILED.equals(o.outcome())).mapToLong(CopiedObject::size).sum();
		}

		public long failures() {
			return objects.stream().filter(o -> FAILED.equals(o.outcome())).count();
		}
	}

	public record CopiedObject(String fileHandleId, String sourceBucket, String sourceKey, String targetBucket,
			String targetKey, long size, String eTag, String outcome, String reason) {
	}

	private final ObjectStore store;

	public CopyStep(ObjectStore store) {
		this.store = store;
	}

	public CopyReport run(Manifest manifest, String manifestSha256, String targetBucket, String kmsKeyArn, Instant now) {
		String migratedAt = AT.format(now);
		List<CopiedObject> objects = new ArrayList<>();
		for (LegacyFile f : manifest.files()) {
			try {
				Optional<ObjectStore.ObjectInfo> existing = store.head(targetBucket, f.targetKey());
				if (existing.isPresent() && existing.get().size() == f.contentSize()
						&& f.fileHandleId().equals(store.getTags(targetBucket, f.targetKey()).get(ObjectTags.FILE_HANDLE_ID))) {
					objects.add(copied(f, targetBucket, existing.get().eTag(), ALREADY_COPIED, null));
					continue;
				}
				Map<String, String> tags = ObjectTags.forCopy(f, migratedAt);
				String eTag = store.copy(new ObjectStore.CopyRequest(f.bucket(), f.key(), f.contentSize(), targetBucket,
						f.targetKey(), kmsKeyArn, manifest.projectId(), tags));
				objects.add(copied(f, targetBucket, eTag, COPIED, null));
			} catch (RuntimeException e) {
				objects.add(copied(f, targetBucket, null, FAILED, e.getClass().getSimpleName() + ": " + e.getMessage()));
			}
		}
		return new CopyReport(1, manifest.projectId(), manifestSha256, targetBucket, kmsKeyArn, store.callerArn(),
				migratedAt, objects);
	}

	private static CopiedObject copied(LegacyFile f, String targetBucket, String eTag, String outcome, String reason) {
		return new CopiedObject(f.fileHandleId(), f.bucket(), f.key(), targetBucket, f.targetKey(), f.contentSize(), eTag,
				outcome, reason);
	}
}
