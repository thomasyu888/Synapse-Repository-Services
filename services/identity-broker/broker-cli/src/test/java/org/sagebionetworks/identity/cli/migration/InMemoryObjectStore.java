package org.sagebionetworks.identity.cli.migration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** S3 in a map, for the steps' tests. SSE-KMS copies get an ETag that is no MD5, as in S3. */
class InMemoryObjectStore implements ObjectStore {

	static final class Obj {
		byte[] bytes;
		String eTag;
		String sse;
		String kmsKeyId;
		Map<String, String> tags = new LinkedHashMap<>();
	}

	final Map<String, Obj> objects = new LinkedHashMap<>();
	final List<CopyRequest> copies = new ArrayList<>();
	final List<String> tagWrites = new ArrayList<>();
	RuntimeException failCopiesWith;

	static String md5(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	static String path(String bucket, String key) {
		return bucket + "/" + key;
	}

	/** A legacy object: SSE-S3, single-part, so its ETag is its MD5. */
	Obj putLegacy(String bucket, String key, String content) {
		Obj o = new Obj();
		o.bytes = content.getBytes(StandardCharsets.UTF_8);
		o.eTag = md5(o.bytes);
		o.sse = "AES256";
		objects.put(path(bucket, key), o);
		return o;
	}

	Obj get(String bucket, String key) {
		return objects.get(path(bucket, key));
	}

	@Override
	public Optional<ObjectInfo> head(String bucket, String key) {
		Obj o = get(bucket, key);
		return o == null ? Optional.empty()
				: Optional.of(new ObjectInfo(o.bytes.length, o.eTag, o.sse, o.kmsKeyId, null));
	}

	@Override
	public String copy(CopyRequest r) {
		if (failCopiesWith != null) {
			throw failCopiesWith;
		}
		copies.add(r);
		Obj source = get(r.sourceBucket(), r.sourceKey());
		if (source == null) {
			throw new IllegalStateException("NoSuchKey " + r.sourceKey());
		}
		Obj o = new Obj();
		o.bytes = source.bytes.clone();
		o.eTag = UUID.randomUUID().toString().replace("-", "");
		o.sse = "aws:kms";
		o.kmsKeyId = r.kmsKeyArn();
		o.tags = new LinkedHashMap<>(r.tags());
		objects.put(path(r.targetBucket(), r.targetKey()), o);
		return o.eTag;
	}

	@Override
	public Map<String, String> getTags(String bucket, String key) {
		Obj o = get(bucket, key);
		if (o == null) {
			throw new IllegalStateException("NoSuchKey " + key);
		}
		return new LinkedHashMap<>(o.tags);
	}

	@Override
	public void putTags(String bucket, String key, Map<String, String> tags) {
		tagWrites.add(path(bucket, key));
		get(bucket, key).tags = new LinkedHashMap<>(tags);
	}

	@Override
	public String md5Hex(String bucket, String key) {
		return md5(get(bucket, key).bytes);
	}

	@Override
	public String callerArn() {
		return "arn:aws:sts::000000000000:assumed-role/synapse-migration/migration-p100";
	}
}
