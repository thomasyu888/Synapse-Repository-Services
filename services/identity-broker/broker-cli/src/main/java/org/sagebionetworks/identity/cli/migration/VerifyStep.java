package org.sagebionetworks.identity.cli.migration;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.sagebionetworks.identity.cli.migration.CopyStep.CopiedObject;
import org.sagebionetworks.identity.cli.migration.CopyStep.CopyReport;
import org.sagebionetworks.identity.cli.migration.Manifest.LegacyFile;

/**
 * {@code verify}: the copies are the files Synapse knows.
 * <ul>
 * <li>Counts and bytes match the manifest, and every copy is there with the manifest's size.</li>
 * <li>Each copy is SSE-KMS with the project's key, and tagged with its file handle and creator.</li>
 * <li>Each legacy object's ETag equals Synapse's contentMd5 when it was a single-part upload (SSE-S3): the source
 * is what Synapse recorded. A copy's own ETag is no MD5 (S3 does not use the MD5 for SSE-KMS objects).</li>
 * <li>The copy's content is read back and hashed against Synapse's contentMd5: every copy at {@code sampleRate} 1
 * (the sandbox), else a deterministic sample by file handle, plus every multipart source, whose ETag says nothing
 * about its MD5. S3's SHA-256 checksum of each copy, asked for at the copy, is recorded too.</li>
 * </ul>
 */
public class VerifyStep {

	public static final String MATCH = "MATCH";
	public static final String NOT_SAMPLED = "NOT_SAMPLED";

	/** {@code verify.json}. */
	public record VerifyReport(int format, String projectId, String manifestSha256, String copySha256, String verifiedOn,
			boolean ok, int objects, long bytes, int reread, List<String> problems, List<Checked> checked) {
	}

	/**
	 * @param sourceETagIsMd5 true or false for a single-part source, null for a multipart one
	 * @param content         {@value #MATCH}, {@value #NOT_SAMPLED} or what was found
	 */
	public record Checked(String fileHandleId, String targetKey, long size, Boolean sourceETagIsMd5, String content,
			String checksumSha256) {
	}

	private final ObjectStore store;
	private final double sampleRate;

	public VerifyStep(ObjectStore store, double sampleRate) {
		this.store = store;
		this.sampleRate = sampleRate;
	}

	public VerifyReport run(Manifest manifest, String manifestSha256, CopyReport copy, String copySha256, Instant now) {
		List<String> problems = new ArrayList<>();
		if (!manifestSha256.equals(copy.manifestSha256())) {
			problems.add("copy.json is of another manifest (" + copy.manifestSha256() + "): run copy again");
		}
		Map<String, CopiedObject> copies = new HashMap<>();
		copy.objects().forEach(o -> copies.put(o.fileHandleId(), o));
		long manifestBytes = manifest.files().stream().mapToLong(LegacyFile::contentSize).sum();
		if (copy.objects().size() != manifest.files().size()) {
			problems.add("copy.json lists " + copy.objects().size() + " objects, the manifest " + manifest.files().size());
		}

		List<Checked> checked = new ArrayList<>();
		long bytes = 0;
		int reread = 0;
		for (LegacyFile f : manifest.files()) {
			String label = "file handle " + f.fileHandleId() + " (" + f.targetKey() + ")";
			CopiedObject c = copies.get(f.fileHandleId());
			if (c == null || CopyStep.FAILED.equals(c.outcome())) {
				problems.add(label + ": not copied" + (c == null ? "" : " (" + c.reason() + ")"));
				continue;
			}
			Optional<ObjectStore.ObjectInfo> target = store.head(copy.targetBucket(), f.targetKey());
			if (target.isEmpty()) {
				problems.add(label + ": the copy is missing from s3://" + copy.targetBucket());
				continue;
			}
			ObjectStore.ObjectInfo t = target.get();
			bytes += t.size();
			if (t.size() != f.contentSize()) {
				problems.add(label + ": the copy has " + t.size() + " bytes, Synapse says " + f.contentSize());
			}
			if (!"aws:kms".equals(t.serverSideEncryption())) {
				problems.add(label + ": the copy is not SSE-KMS (" + t.serverSideEncryption() + ")");
			} else if (!sameKey(t.kmsKeyId(), copy.kmsKeyArn())) {
				problems.add(label + ": the copy is encrypted with " + t.kmsKeyId() + ", not the project's key "
						+ copy.kmsKeyArn());
			}
			Map<String, String> tags = store.getTags(copy.targetBucket(), f.targetKey());
			if (!f.fileHandleId().equals(tags.get(ObjectTags.FILE_HANDLE_ID))
					|| !f.createdBy().equals(tags.get(ObjectTags.CREATED_BY))) {
				problems.add(label + ": the copy's tags do not name its file handle and creator: " + tags);
			}

			Boolean sourceETagIsMd5 = null;
			Optional<ObjectStore.ObjectInfo> source = store.head(f.bucket(), f.key());
			if (source.isEmpty()) {
				problems.add(label + ": the legacy object s3://" + f.bucket() + "/" + f.key() + " is gone");
			} else if (source.get().eTag() != null && !source.get().eTag().contains("-")) {
				sourceETagIsMd5 = source.get().eTag().equalsIgnoreCase(f.contentMd5());
				if (!sourceETagIsMd5) {
					problems.add(label + ": the legacy object's ETag " + source.get().eTag()
							+ " is not Synapse's contentMd5 " + f.contentMd5());
				}
			}

			String content = NOT_SAMPLED;
			if (sourceETagIsMd5 == null || sampled(f.fileHandleId())) {
				reread++;
				String md5 = store.md5Hex(copy.targetBucket(), f.targetKey());
				content = md5.equalsIgnoreCase(f.contentMd5()) ? MATCH : "MD5 " + md5;
				if (!MATCH.equals(content)) {
					problems.add(label + ": the copy's MD5 is " + md5 + ", Synapse's contentMd5 " + f.contentMd5());
				}
			}
			checked.add(new Checked(f.fileHandleId(), f.targetKey(), t.size(), sourceETagIsMd5, content, t.checksumSha256()));
		}
		if (problems.isEmpty() && bytes != manifestBytes) {
			problems.add("the copies hold " + bytes + " bytes, the manifest " + manifestBytes);
		}
		return new VerifyReport(1, manifest.projectId(), manifestSha256, copySha256, CopyStep.AT.format(now),
				problems.isEmpty(), checked.size(), bytes, reread, problems, checked);
	}

	boolean sampled(String fileHandleId) {
		if (sampleRate >= 1.0) {
			return true;
		}
		// Deterministic: a re-run checks the same files.
		long bucket = Math.floorMod(JsonFiles.sha256Hex(fileHandleId.getBytes()).hashCode(), 10_000);
		return bucket < sampleRate * 10_000;
	}

	/** LocalStack and S3 name a key by ARN; a key id alone matches its ARN. */
	static boolean sameKey(String found, String expected) {
		if (found == null || expected == null) {
			return false;
		}
		return found.equals(expected) || expected.endsWith("/" + found) || found.endsWith("/" + expected)
				|| keyId(found).equals(keyId(expected));
	}

	private static String keyId(String arnOrId) {
		int slash = arnOrId.lastIndexOf('/');
		return slash < 0 ? arnOrId : arnOrId.substring(slash + 1);
	}
}
