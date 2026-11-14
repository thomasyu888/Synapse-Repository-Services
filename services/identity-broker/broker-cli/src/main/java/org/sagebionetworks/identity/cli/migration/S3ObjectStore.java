package org.sagebionetworks.identity.cli.migration;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;
import software.amazon.awssdk.services.s3.model.Tag;
import software.amazon.awssdk.services.s3.model.Tagging;
import software.amazon.awssdk.services.s3.model.TaggingDirective;
import software.amazon.awssdk.services.s3.model.UploadPartCopyRequest;
import software.amazon.awssdk.services.s3.model.UploadPartCopyResponse;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsClientBuilder;
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.GetCallerIdentityRequest;

/**
 * {@link ObjectStore} on S3, as the migration principal: the operator's own credentials (the default chain) assume
 * the migration role with its SourceIdentity, and every call below uses that session. Never the backend's or the
 * broker's credentials.
 * <p>
 * A copy is one CopyObject up to {@code multipartThreshold} bytes (S3's limit is 5 GiB), else a multipart copy
 * (UploadPartCopy) in parts of {@code partSize}. Both set SSE-KMS with the project's key and its encryption context,
 * replace the tags, and ask S3 for a SHA-256 checksum of the copy. In production the copy would be an S3 Batch
 * Operations job; LocalStack's free edition has none.
 */
public class S3ObjectStore implements ObjectStore {

	public static final long FIVE_GIB = 5L * 1024 * 1024 * 1024;

	private final S3Client s3;
	private final StsClient sts;
	private final long multipartThreshold;
	private final long partSize;
	private final boolean checksums;

	public S3ObjectStore(S3Client s3, StsClient sts, long multipartThreshold, long partSize, boolean checksums) {
		this.s3 = s3;
		this.sts = sts;
		this.multipartThreshold = multipartThreshold;
		this.partSize = partSize;
		this.checksums = checksums;
	}

	/**
	 * @param endpoint       an emulator's endpoint (path-style), or null for AWS
	 * @param roleArn        the migration role
	 * @param sourceIdentity its sessions' SourceIdentity, {@code synapse-migration}
	 */
	public static S3ObjectStore assumingRole(String endpoint, String region, String roleArn, String sessionName,
			String sourceIdentity, long multipartThreshold, long partSize, boolean checksums) {
		StsClientBuilder base = StsClient.builder().region(Region.of(region))
				.credentialsProvider(DefaultCredentialsProvider.builder().build())
				.httpClientBuilder(ApacheHttpClient.builder());
		if (endpoint != null) {
			base.endpointOverride(URI.create(endpoint));
		}
		StsClient operatorSts = base.build();
		AssumeRoleRequest.Builder assume = AssumeRoleRequest.builder().roleArn(roleArn).roleSessionName(sessionName)
				.durationSeconds(3600);
		if (sourceIdentity != null) {
			assume.sourceIdentity(sourceIdentity);
		}
		AwsCredentialsProvider session = StsAssumeRoleCredentialsProvider.builder().stsClient(operatorSts)
				.refreshRequest(assume.build()).build();
		S3ClientBuilder s3 = S3Client.builder().region(Region.of(region)).credentialsProvider(session)
				.httpClientBuilder(ApacheHttpClient.builder());
		StsClientBuilder sessionSts = StsClient.builder().region(Region.of(region)).credentialsProvider(session)
				.httpClientBuilder(ApacheHttpClient.builder());
		if (endpoint != null) {
			s3.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
			sessionSts.endpointOverride(URI.create(endpoint));
		}
		return new S3ObjectStore(s3.build(), sessionSts.build(), multipartThreshold, partSize, checksums);
	}

	@Override
	public Optional<ObjectInfo> head(String bucket, String key) {
		try {
			HeadObjectRequest.Builder b = HeadObjectRequest.builder().bucket(bucket).key(key);
			if (checksums) {
				b.checksumMode(ChecksumMode.ENABLED);
			}
			HeadObjectResponse r = s3.headObject(b.build());
			return Optional.of(new ObjectInfo(r.contentLength(), unquote(r.eTag()), r.serverSideEncryptionAsString(),
					r.ssekmsKeyId(), r.checksumSHA256()));
		} catch (NoSuchKeyException e) {
			return Optional.empty();
		} catch (S3Exception e) {
			if (e.statusCode() == 404) {
				return Optional.empty();
			}
			throw e;
		}
	}

	@Override
	public String copy(CopyRequest r) {
		if (r.size() <= multipartThreshold) {
			CopyObjectRequest.Builder b = CopyObjectRequest.builder().sourceBucket(r.sourceBucket()).sourceKey(r.sourceKey())
					.destinationBucket(r.targetBucket()).destinationKey(r.targetKey())
					.metadataDirective(MetadataDirective.COPY)
					.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(r.kmsKeyArn())
					.ssekmsEncryptionContext(encryptionContext(r.projectId()))
					.taggingDirective(TaggingDirective.REPLACE).tagging(taggingHeader(r.tags()));
			if (checksums) {
				b.checksumAlgorithm(ChecksumAlgorithm.SHA256);
			}
			CopyObjectResponse response = s3.copyObject(b.build());
			return unquote(response.copyObjectResult().eTag());
		}
		return multipartCopy(r);
	}

	private String multipartCopy(CopyRequest r) {
		CreateMultipartUploadRequest.Builder create = CreateMultipartUploadRequest.builder().bucket(r.targetBucket())
				.key(r.targetKey()).serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(r.kmsKeyArn())
				.ssekmsEncryptionContext(encryptionContext(r.projectId())).tagging(taggingHeader(r.tags()));
		if (checksums) {
			create.checksumAlgorithm(ChecksumAlgorithm.SHA256);
		}
		String uploadId = s3.createMultipartUpload(create.build()).uploadId();
		try {
			List<CompletedPart> parts = new ArrayList<>();
			int number = 1;
			for (long start = 0; start < r.size(); start += partSize, number++) {
				long end = Math.min(r.size(), start + partSize) - 1;
				UploadPartCopyResponse part = s3.uploadPartCopy(UploadPartCopyRequest.builder()
						.sourceBucket(r.sourceBucket()).sourceKey(r.sourceKey()).destinationBucket(r.targetBucket())
						.destinationKey(r.targetKey()).uploadId(uploadId).partNumber(number)
						.copySourceRange("bytes=" + start + "-" + end).build());
				parts.add(CompletedPart.builder().partNumber(number).eTag(part.copyPartResult().eTag())
						.checksumSHA256(part.copyPartResult().checksumSHA256()).build());
			}
			return unquote(s3.completeMultipartUpload(CompleteMultipartUploadRequest.builder().bucket(r.targetBucket())
					.key(r.targetKey()).uploadId(uploadId)
					.multipartUpload(CompletedMultipartUpload.builder().parts(parts).build()).build()).eTag());
		} catch (RuntimeException e) {
			s3.abortMultipartUpload(AbortMultipartUploadRequest.builder().bucket(r.targetBucket()).key(r.targetKey())
					.uploadId(uploadId).build());
			throw e;
		}
	}

	@Override
	public Map<String, String> getTags(String bucket, String key) {
		Map<String, String> tags = new LinkedHashMap<>();
		s3.getObjectTagging(GetObjectTaggingRequest.builder().bucket(bucket).key(key).build()).tagSet()
				.forEach(t -> tags.put(t.key(), t.value()));
		return tags;
	}

	@Override
	public void putTags(String bucket, String key, Map<String, String> tags) {
		List<Tag> set = tags.entrySet().stream().map(e -> Tag.builder().key(e.getKey()).value(e.getValue()).build())
				.collect(Collectors.toList());
		s3.putObjectTagging(PutObjectTaggingRequest.builder().bucket(bucket).key(key)
				.tagging(Tagging.builder().tagSet(set).build()).build());
	}

	@Override
	public String md5Hex(String bucket, String key) {
		try (ResponseInputStream<GetObjectResponse> in = s3.getObject(GetObjectRequest.builder().bucket(bucket).key(key)
				.build())) {
			return md5Hex(in);
		} catch (IOException e) {
			throw new UncheckedIOException("Reading s3://" + bucket + "/" + key + " failed", e);
		}
	}

	static String md5Hex(InputStream in) throws IOException {
		try {
			MessageDigest md5 = MessageDigest.getInstance("MD5");
			byte[] buffer = new byte[1 << 16];
			for (int n; (n = in.read(buffer)) > 0;) {
				md5.update(buffer, 0, n);
			}
			return HexFormat.of().formatHex(md5.digest());
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public String callerArn() {
		return sts.getCallerIdentity(GetCallerIdentityRequest.builder().build()).arn();
	}

	/** base64 of {"synapseProjectId":"{projectId}"}, as every upload to a project's bucket carries. */
	static String encryptionContext(String projectId) {
		return Base64.getEncoder().encodeToString(("{\"synapseProjectId\":\"" + projectId + "\"}")
				.getBytes(StandardCharsets.UTF_8));
	}

	/** The x-amz-tagging header: URL query encoding, with %20 for spaces. */
	static String taggingHeader(Map<String, String> tags) {
		return tags.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
				.collect(Collectors.joining("&"));
	}

	private static String encode(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
	}

	static String unquote(String eTag) {
		if (eTag == null) {
			return null;
		}
		return eTag.startsWith("\"") && eTag.endsWith("\"") && eTag.length() >= 2 ? eTag.substring(1, eTag.length() - 1)
				: eTag;
	}
}
