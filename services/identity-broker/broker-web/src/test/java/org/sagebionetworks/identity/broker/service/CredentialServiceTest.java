package org.sagebionetworks.identity.broker.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.UncheckedIOException;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.broker.TestConfigs;
import org.sagebionetworks.identity.broker.aws.AssumedSession;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager.ProjectBucket;
import org.sagebionetworks.identity.broker.aws.ProjectKeyManager;
import org.sagebionetworks.identity.broker.aws.SessionRequest;
import org.sagebionetworks.identity.broker.aws.StsSessionIssuer;
import org.sagebionetworks.identity.broker.dao.AuditDao;
import org.sagebionetworks.identity.broker.dao.Binding;
import org.sagebionetworks.identity.broker.dao.BindingDao;
import org.sagebionetworks.identity.jwt.LoginClaims;
import org.sagebionetworks.identity.jwt.LoginTokenException;
import org.sagebionetworks.identity.jwt.LoginTokenVerifier;
import org.sagebionetworks.identity.synapse.EntityPermissions;
import org.sagebionetworks.identity.synapse.PathEntry;
import org.sagebionetworks.identity.synapse.SynapseClient;
import org.sagebionetworks.identity.synapse.SynapseClientException;
import org.sagebionetworks.identity.synapse.SynapseUserProfile;
import org.sagebionetworks.identity.synapse.UploadDestination;
import org.springframework.dao.DuplicateKeyException;

@ExtendWith(MockitoExtension.class)
public class CredentialServiceTest {

	static final Instant NOW = Instant.parse("2026-11-13T12:00:00Z");
	static final String LOGIN = "Bearer login-token-A";
	static final String SYN = "Bearer synapse-token-A";
	static final String SUB_A = "kc-a";
	static final String USER_A = "3350001";
	/** Project syn100's own bucket, from the broker's template. */
	static final String BUCKET = "sandbox-project-100";
	static final String KEY = "arn:aws:kms:us-east-1:000000000000:key/k-100";
	static final String SESSION_ARN = "arn:aws:sts::000000000000:assumed-role/synapse-user-data/u3350001-p100-kc-a";

	@Mock
	LoginTokenVerifier verifier;
	@Mock
	BindingDao bindings;
	@Mock
	SynapseClient synapse;
	@Mock
	ProjectKeyManager keys;
	@Mock
	ProjectBucketManager buckets;
	@Mock
	StsSessionIssuer sts;
	@Mock
	AuditDao auditDao;

	CredentialService service;

	static final List<PathEntry> FILE_PATH = List.of(new PathEntry("syn4489", "root", PathEntry.FOLDER),
			new PathEntry("syn100", "P1", PathEntry.PROJECT), new PathEntry("syn101", "data", PathEntry.FOLDER),
			new PathEntry("syn102", "f.csv", "org.sagebionetworks.repo.model.FileEntity"));

	static UploadDestination dest(String type, String bucket, String roleArn, String externalId, String kmsKeyArn) {
		return new UploadDestination(type, 7L, bucket, null, "http://127.0.0.1:8190/identity-broker/v1", null,
				USER_A + "/", roleArn, externalId, kmsKeyArn);
	}

	static UploadDestination userSigned() {
		return dest(UploadDestination.USER_SIGNED_S3, BUCKET, null, null, null);
	}

	@BeforeEach
	public void before() {
		service = new CredentialService(TestConfigs.config(), verifier, bindings, synapse, keys, buckets, sts,
				new AuditRecorder(auditDao), Clock.fixed(NOW, ZoneOffset.UTC));
		lenient().when(verifier.verifyAuthorizationHeader(LOGIN)).thenReturn(
				new LoginClaims(SUB_A, "identity-broker-sdk", "researcher", "r@example.org", true, false, NOW.plusSeconds(300)));
		lenient().when(bindings.findByLoginSub(SUB_A))
				.thenReturn(Optional.of(new Binding(SUB_A, USER_A, Binding.SOURCE_SNAPSHOT, null, NOW)));
		lenient().when(synapse.getMyUserProfile("synapse-token-A")).thenReturn(new SynapseUserProfile(USER_A, "researcher"));
		lenient().when(synapse.getEntityPath("synapse-token-A", "syn102")).thenReturn(FILE_PATH);
		lenient().when(synapse.getEntityPermissions("synapse-token-A", "syn102")).thenReturn(new EntityPermissions(true, true));
		lenient().when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101")).thenReturn(userSigned());
		lenient().when(keys.getOrCreateProjectKey("100")).thenReturn(KEY);
		lenient().when(buckets.bucketName("100")).thenReturn(BUCKET);
		lenient().when(buckets.ensureProjectBucket("100", KEY)).thenReturn(new ProjectBucket(BUCKET, false));
		lenient().when(sts.assume(any())).thenReturn(
				new AssumedSession("ASIA1", "secret", "session-token", NOW.plusSeconds(3600), SESSION_ARN));
		lenient().when(auditDao.append(any())).thenAnswer(inv -> inv.getArgument(0));
	}

	CredentialResponse request(String permission) {
		return service.issueCredentials(LOGIN, SYN, new CredentialRequest("syn102", permission));
	}

	AuditEntry onlyAuditRow() {
		ArgumentCaptor<AuditEntry> row = ArgumentCaptor.forClass(AuditEntry.class);
		verify(auditDao).append(row.capture());
		return row.getValue();
	}

	BrokerException refused(String permission) {
		return assertThrows(BrokerException.class, () -> request(permission));
	}

	void assertDeniedAudit(String code) {
		AuditEntry row = onlyAuditRow();
		assertEquals("DENIED", row.event());
		assertEquals(code, row.code());
	}

	void assertNoSession() {
		verify(sts, never()).assume(any());
	}

	@Test
	public void testReadWriteSuccess() {
		CredentialResponse r = request("read_write");

		assertEquals("ASIA1", r.accessKeyId());
		assertEquals("secret", r.secretAccessKey());
		assertEquals("session-token", r.sessionToken());
		assertEquals("2026-11-13T13:00:00Z", r.expiration());
		assertEquals("us-east-1", r.region());
		assertEquals("http://localhost.localstack.cloud:4566", r.endpointUrl());
		assertEquals(BUCKET, r.bucket());
		assertEquals("", r.baseKey());
		assertEquals("100", r.projectId());
		assertEquals(USER_A, r.userId());
		// The project is the bucket: read all of it, write under the caller's own folder.
		assertEquals("", r.readPrefix());
		assertEquals("3350001/", r.writePrefix());
		assertEquals(KEY, r.kmsKeyArn());
		assertEquals("synapse-3350001", r.sourceIdentity());
		assertEquals(SESSION_ARN, r.sessionArn());

		ArgumentCaptor<SessionRequest> session = ArgumentCaptor.forClass(SessionRequest.class);
		verify(sts).assume(session.capture());
		assertEquals(TestConfigs.ROLE, session.getValue().roleArn());
		// The login service's user id is in the session's name and its synapseLoginSub tag.
		assertEquals("u3350001-p100-kc-a", session.getValue().roleSessionName());
		assertEquals(SUB_A, session.getValue().loginSub());
		assertEquals(3600, session.getValue().durationSeconds());
		assertNull(session.getValue().externalId());
		assertTrue(session.getValue().sessionPolicy().contains("arn:aws:s3:::sandbox-project-100/3350001/*"));
		assertTrue(session.getValue().sessionPolicy().contains("arn:aws:s3:::sandbox-project-100/*"));
		// The bucket is set up with the project's key before the session goes out.
		verify(buckets).ensureProjectBucket("100", KEY);

		AuditEntry row = onlyAuditRow();
		assertEquals("CREDENTIALS", row.event());
		assertEquals(SUB_A, row.loginSub());
		assertEquals(USER_A, row.synapseUserId());
		assertEquals("100", row.projectId());
		assertEquals("syn102", row.entityId());
		assertEquals("read_write", row.permission());
		assertEquals("ALLOWED", row.outcome());
		assertNull(row.code());
		assertEquals(SESSION_ARN, row.sessionArn());
	}

	@Test
	public void testReadOnlySuccessUsesFilesParentAndNoWritePrefix() {
		CredentialResponse r = request("read_only");
		assertNull(r.writePrefix());
		verify(synapse).getDefaultUploadDestination("synapse-token-A", "syn101");
		ArgumentCaptor<SessionRequest> session = ArgumentCaptor.forClass(SessionRequest.class);
		verify(sts).assume(session.capture());
		assertTrue(!session.getValue().sessionPolicy().contains("s3:PutObject"));
	}

	@Test
	public void testContainerUsesItself() {
		when(synapse.getEntityPath("synapse-token-A", "syn100")).thenReturn(FILE_PATH.subList(0, 2));
		when(synapse.getEntityPermissions("synapse-token-A", "syn100")).thenReturn(new EntityPermissions(true, true));
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn100")).thenReturn(userSigned());
		service.issueCredentials(LOGIN, SYN, new CredentialRequest("100", "read_write"));
		verify(synapse).getDefaultUploadDestination("synapse-token-A", "syn100");
	}

	// ---- 1. login token ----

	@Test
	public void testBadLoginTokenRefusedAndAudited() {
		// e.g. a backend-minted Synapse token with no login token, or a forged one
		when(verifier.verifyAuthorizationHeader(null))
				.thenThrow(new LoginTokenException(LoginTokenException.MISSING_TOKEN, "required"));
		LoginTokenException e = assertThrows(LoginTokenException.class,
				() -> service.issueCredentials(null, SYN, new CredentialRequest("syn102", "read_only")));
		assertEquals(401, e.getHttpStatus());
		assertDeniedAudit(LoginTokenException.MISSING_TOKEN);
		verifyNoInteractions(synapse, bindings, keys);
		assertNoSession();
	}

	@Test
	public void testWrongAudienceRefused() {
		when(verifier.verifyAuthorizationHeader("Bearer other-client"))
				.thenThrow(new LoginTokenException(LoginTokenException.WRONG_AUDIENCE, "no", "kc-a"));
		assertThrows(LoginTokenException.class,
				() -> service.issueCredentials("Bearer other-client", SYN, new CredentialRequest("syn102", "read_only")));
		AuditEntry row = onlyAuditRow();
		assertEquals(LoginTokenException.WRONG_AUDIENCE, row.code());
		assertEquals("kc-a", row.loginSub());
		assertNoSession();
	}

	@Test
	public void testInvalidRequest() {
		BrokerException e = assertThrows(BrokerException.class,
				() -> service.issueCredentials(LOGIN, SYN, new CredentialRequest("../admin", "read_only")));
		assertEquals(400, e.getStatus());
		assertEquals(BrokerException.INVALID_REQUEST, e.getCode());
		e = assertThrows(BrokerException.class,
				() -> service.issueCredentials(LOGIN, SYN, new CredentialRequest("syn102", "admin")));
		assertEquals(BrokerException.INVALID_REQUEST, e.getCode());
		assertNoSession();
	}

	// ---- 2. binding ----

	@Test
	public void testNotLinked() {
		when(bindings.findByLoginSub(SUB_A)).thenReturn(Optional.empty());
		BrokerException e = refused("read_only");
		assertEquals(403, e.getStatus());
		assertEquals(BrokerException.NOT_LINKED, e.getCode());
		assertDeniedAudit(BrokerException.NOT_LINKED);
		verifyNoInteractions(synapse);
		assertNoSession();
	}

	// ---- 3. Synapse token ----

	@Test
	public void testSynapseTokenOfAnotherUser() {
		// A's login token with B's Synapse token (e.g. minted by the backend for B).
		when(synapse.getMyUserProfile("synapse-token-A")).thenReturn(new SynapseUserProfile("3350002", "dana"));
		BrokerException e = refused("read_write");
		assertEquals(403, e.getStatus());
		assertEquals(BrokerException.SYNAPSE_USER_MISMATCH, e.getCode());
		AuditEntry row = onlyAuditRow();
		assertEquals(BrokerException.SYNAPSE_USER_MISMATCH, row.code());
		assertEquals(USER_A, row.synapseUserId());
		assertNoSession();
	}

	@Test
	public void testMissingSynapseToken() {
		BrokerException e = assertThrows(BrokerException.class,
				() -> service.issueCredentials(LOGIN, null, new CredentialRequest("syn102", "read_only")));
		assertEquals(BrokerException.SYNAPSE_USER_MISMATCH, e.getCode());
		assertNoSession();
	}

	@Test
	public void testSynapseRejectsToken() {
		when(synapse.getMyUserProfile("synapse-token-A")).thenThrow(new SynapseClientException(401, "bad", null));
		assertEquals(BrokerException.SYNAPSE_USER_MISMATCH, refused("read_only").getCode());
		assertNoSession();
	}

	@Test
	public void testSynapseDown() {
		when(synapse.getMyUserProfile("synapse-token-A")).thenThrow(new SynapseClientException("down", null));
		BrokerException e = refused("read_only");
		assertEquals(502, e.getStatus());
		assertEquals(BrokerException.UPSTREAM_UNAVAILABLE, e.getCode());
	}

	static SynapseClientException timedOut(String endpoint) {
		return new SynapseClientException(endpoint, 0, "Synapse is unreachable: request timed out", null,
				Duration.ofMillis(15_004), new UncheckedIOException(new HttpTimeoutException("request timed out")));
	}

	@Test
	public void testSlowSynapseNamesTheCallInTheReason() {
		// The backend under load: the broker gives up after its HTTP client's timeout.
		when(synapse.getEntityPath("synapse-token-A", "syn102")).thenThrow(timedOut("GET /entity/{id}/path"));
		BrokerException e = refused("read_write");
		assertEquals(502, e.getStatus());
		assertEquals(BrokerException.UPSTREAM_UNAVAILABLE, e.getCode());
		assertEquals("Synapse GET /entity/{id}/path timed out after 15s", e.getMessage());
		assertFalse(e.getMessage().contains("synapse-token-A"));
		assertDeniedAudit(BrokerException.UPSTREAM_UNAVAILABLE);
		assertNoSession();
	}

	@Test
	public void testSlowProfileNamesTheCallInTheReason() {
		when(synapse.getMyUserProfile("synapse-token-A")).thenThrow(timedOut("GET /userProfile"));
		BrokerException e = refused("read_only");
		assertEquals(BrokerException.UPSTREAM_UNAVAILABLE, e.getCode());
		assertEquals("Synapse GET /userProfile timed out after 15s", e.getMessage());
	}

	@Test
	public void testSynapseServerErrorNamesTheCall() {
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101")).thenThrow(new SynapseClientException(
				"GET /file/v1/entity/{id}/uploadDestination", 503, "overloaded", null, Duration.ofMillis(200), null));
		BrokerException e = refused("read_write");
		assertEquals(502, e.getStatus());
		assertEquals("Synapse GET /file/v1/entity/{id}/uploadDestination answered 503 after 0.2s: overloaded", e.getMessage());
		assertNoSession();
	}

	// ---- 4./5. project and permission ----

	@Test
	public void testPermissionDeniedReadOnly() {
		when(synapse.getEntityPermissions("synapse-token-A", "syn102")).thenReturn(new EntityPermissions(false, true));
		BrokerException e = refused("read_only");
		assertEquals(403, e.getStatus());
		assertEquals(BrokerException.PERMISSION_DENIED, e.getCode());
		AuditEntry row = onlyAuditRow();
		assertEquals("100", row.projectId());
		assertEquals(BrokerException.PERMISSION_DENIED, row.code());
		assertNoSession();
		verifyNoInteractions(keys);
	}

	@Test
	public void testPermissionDeniedReadWrite() {
		when(synapse.getEntityPermissions("synapse-token-A", "syn102")).thenReturn(new EntityPermissions(true, false));
		assertEquals(BrokerException.PERMISSION_DENIED, refused("read_write").getCode());
		assertNoSession();
	}

	@Test
	public void testPathForbidden() {
		when(synapse.getEntityPath("synapse-token-A", "syn102")).thenThrow(new SynapseClientException(403, "no read", null));
		assertEquals(BrokerException.PERMISSION_DENIED, refused("read_only").getCode());
		assertNoSession();
	}

	@Test
	public void testEntityNotFound() {
		when(synapse.getEntityPath("synapse-token-A", "syn102")).thenThrow(new SynapseClientException(404, "gone", null));
		assertEquals(404, refused("read_only").getStatus());
	}

	// ---- 6. storage location ----

	@Test
	public void testNotUserSignedStorage() {
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101"))
				.thenReturn(dest("org.sagebionetworks.repo.model.file.S3UploadDestination", "proddata", null, null, null));
		BrokerException e = refused("read_write");
		assertEquals(400, e.getStatus());
		assertEquals(BrokerException.NOT_USER_SIGNED_STORAGE, e.getCode());
		assertDeniedAudit(BrokerException.NOT_USER_SIGNED_STORAGE);
		assertNoSession();
	}

	@Test
	public void testBucketNotAllowed() {
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101"))
				.thenReturn(dest(UploadDestination.USER_SIGNED_S3, "some-other-bucket", null, null, null));
		assertEquals(BrokerException.NOT_USER_SIGNED_STORAGE, refused("read_write").getCode());
		assertNoSession();
	}

	@Test
	public void testAnotherProjectsBucketRefused() {
		// Synapse (or a compromised backend) names project 200's bucket for a file of project 100.
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101"))
				.thenReturn(dest(UploadDestination.USER_SIGNED_S3, "sandbox-project-200", null, null, null));
		BrokerException e = refused("read_write");
		assertEquals(400, e.getStatus());
		assertEquals(BrokerException.NOT_USER_SIGNED_STORAGE, e.getCode());
		assertTrue(e.getMessage().contains("sandbox-project-100"), e.getMessage());
		assertDeniedAudit(BrokerException.NOT_USER_SIGNED_STORAGE);
		verifyNoInteractions(keys);
		verify(buckets, never()).ensureProjectBucket(anyString(), anyString());
		assertNoSession();
	}

	@Test
	public void testProjectBucketTakesNoPartnerSettings() {
		// A project's own bucket always uses Sage's role and the project's key: a destination cannot pick another.
		for (UploadDestination d : List.of(dest(UploadDestination.USER_SIGNED_S3, BUCKET, null, null, "arn:aws:kms:elsewhere"),
				dest(UploadDestination.USER_SIGNED_S3, BUCKET, TestConfigs.PARTNER_ROLE, null, null),
				dest(UploadDestination.USER_SIGNED_S3, BUCKET, null, "ext", null))) {
			when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101")).thenReturn(d);
			assertEquals(BrokerException.NOT_USER_SIGNED_STORAGE, refused("read_write").getCode());
		}
		verifyNoInteractions(keys);
		assertNoSession();
	}

	@Test
	public void testSageRoleNamedExplicitly() {
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101"))
				.thenReturn(dest(UploadDestination.USER_SIGNED_S3, BUCKET, TestConfigs.ROLE, null, null));
		assertEquals(KEY, request("read_write").kmsKeyArn());
	}

	@Test
	public void testFirstRequestCreatesTheBucketAndAuditsIt() {
		when(buckets.ensureProjectBucket("100", KEY)).thenReturn(new ProjectBucket(BUCKET, true));
		request("read_write");
		ArgumentCaptor<AuditEntry> rows = ArgumentCaptor.forClass(AuditEntry.class);
		verify(auditDao, times(2)).append(rows.capture());
		AuditEntry created = rows.getAllValues().get(0);
		assertEquals("BUCKET_CREATED", created.event());
		assertEquals("CREATED s3://sandbox-project-100", created.outcome());
		assertEquals("100", created.projectId());
		assertEquals(USER_A, created.synapseUserId());
		assertEquals(SUB_A, created.loginSub());
		assertEquals("CREDENTIALS", rows.getAllValues().get(1).event());
	}

	@Test
	public void testBucketAuditFailureDoesNotFailTheRequest() {
		when(buckets.ensureProjectBucket("100", KEY)).thenReturn(new ProjectBucket(BUCKET, true));
		when(auditDao.append(any())).thenThrow(new RuntimeException("db hiccup")).thenAnswer(inv -> inv.getArgument(0));
		assertEquals(BUCKET, request("read_write").bucket());
	}

	@Test
	public void testBucketSetupFailure() {
		when(buckets.ensureProjectBucket("100", KEY)).thenThrow(new RuntimeException("PutBucketPolicy on sandbox-project-100 failed: Access Denied"));
		BrokerException e = refused("read_write");
		assertEquals(502, e.getStatus());
		assertEquals(BrokerException.UPSTREAM_UNAVAILABLE, e.getCode());
		assertTrue(e.getMessage().contains("PutBucketPolicy on sandbox-project-100"), e.getMessage());
		assertDeniedAudit(BrokerException.UPSTREAM_UNAVAILABLE);
		assertNoSession();
	}

	@Test
	public void testPartnerRoleNotOnAllowList() {
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101")).thenReturn(dest(
				UploadDestination.USER_SIGNED_S3, "partner-bucket", "arn:aws:iam::999999999999:role/evil", "x", "arn:aws:kms:k"));
		assertEquals(BrokerException.NOT_USER_SIGNED_STORAGE, refused("read_write").getCode());
		assertNoSession();
	}

	@Test
	public void testPartnerBucketNeedsPartnerRole() {
		// Sage's role reaches project buckets only.
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101")).thenReturn(dest(
				UploadDestination.USER_SIGNED_S3, "partner-bucket", null, null, "arn:aws:kms:us-east-1:222222222222:key/p"));
		assertEquals(BrokerException.NOT_USER_SIGNED_STORAGE, refused("read_write").getCode());
		assertNoSession();
	}

	@Test
	public void testPartnerRoleWithoutKeyRefused() {
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101"))
				.thenReturn(dest(UploadDestination.USER_SIGNED_S3, "partner-bucket", TestConfigs.PARTNER_ROLE, "ext", null));
		assertEquals(BrokerException.NOT_USER_SIGNED_STORAGE, refused("read_write").getCode());
	}

	@Test
	public void testAllowedPartnerRole() {
		String partnerKey = "arn:aws:kms:us-east-1:222222222222:key/partner";
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101")).thenReturn(
				dest(UploadDestination.USER_SIGNED_S3, "partner-bucket", TestConfigs.PARTNER_ROLE, "ext-1", partnerKey));
		CredentialResponse r = request("read_write");
		assertEquals(partnerKey, r.kmsKeyArn());
		assertEquals("partner-bucket", r.bucket());
		// A partner's bucket holds many projects: {baseKey/}{projectId}/{userId}/.
		assertEquals("100/", r.readPrefix());
		assertEquals("100/3350001/", r.writePrefix());
		ArgumentCaptor<SessionRequest> session = ArgumentCaptor.forClass(SessionRequest.class);
		verify(sts).assume(session.capture());
		assertEquals(TestConfigs.PARTNER_ROLE, session.getValue().roleArn());
		assertEquals("ext-1", session.getValue().externalId());
		assertTrue(session.getValue().sessionPolicy().contains("arn:aws:s3:::partner-bucket/100/3350001/*"));
		verifyNoInteractions(keys);
		// The broker creates no partner bucket.
		verify(buckets, never()).ensureProjectBucket(anyString(), anyString());
	}

	// ---- 8./9. session and audit ----

	@Test
	public void testStsFailure() {
		when(sts.assume(any())).thenThrow(new RuntimeException("denied"));
		BrokerException e = refused("read_write");
		assertEquals(502, e.getStatus());
		assertDeniedAudit(BrokerException.UPSTREAM_UNAVAILABLE);
	}

	@Test
	public void testIssueCredentialsWithServiceAccount() {
		// A pipeline's client-credentials token: its subject is the service account's id.
		String serviceAccount = "3141a7f2-7a0d-4194-bcbd-74fb5c8f1542";
		when(verifier.verifyAuthorizationHeader("Bearer pipeline-token")).thenReturn(new LoginClaims(serviceAccount,
				"pipeline-demo", "service-account-pipeline-demo", null, false, true, NOW.plusSeconds(300)));
		when(bindings.findByLoginSub(serviceAccount))
				.thenReturn(Optional.of(new Binding(serviceAccount, USER_A, Binding.SOURCE_PIPELINE, null, NOW)));

		// call under test
		service.issueCredentials("Bearer pipeline-token", SYN, new CredentialRequest("syn102", "read_write"));

		ArgumentCaptor<SessionRequest> session = ArgumentCaptor.forClass(SessionRequest.class);
		verify(sts).assume(session.capture());
		assertEquals("u3350001-p100-" + serviceAccount, session.getValue().roleSessionName());
		assertEquals(serviceAccount, session.getValue().loginSub());
		AuditEntry row = onlyAuditRow();
		assertEquals(serviceAccount, row.loginSub());
		assertNull(row.code());
	}

	@Test
	public void testIssueCredentialsWithLoginSubTooLongForTheSessionName() {
		String longSub = "a".repeat(60);
		when(verifier.verifyAuthorizationHeader(LOGIN)).thenReturn(
				new LoginClaims(longSub, "identity-broker-sdk", "researcher", "r@example.org", true, false, NOW.plusSeconds(300)));
		when(bindings.findByLoginSub(longSub))
				.thenReturn(Optional.of(new Binding(longSub, USER_A, Binding.SOURCE_SNAPSHOT, null, NOW)));

		// call under test
		request("read_write");

		ArgumentCaptor<SessionRequest> session = ArgumentCaptor.forClass(SessionRequest.class);
		verify(sts).assume(session.capture());
		// The old name; the tag and the audit row still carry the loginSub, and the row says so.
		assertEquals("u3350001-p100", session.getValue().roleSessionName());
		assertTrue(session.getValue().loginSubTagged());
		AuditEntry row = onlyAuditRow();
		assertEquals("CREDENTIALS", row.event());
		assertEquals("ALLOWED", row.outcome());
		assertEquals(longSub, row.loginSub());
		assertEquals(SessionRequest.LOGIN_SUB_NOT_IN_SESSION_NAME, row.code());
	}

	@Test
	public void testNoCredentialsWithoutAudit() {
		when(auditDao.append(any())).thenThrow(new RuntimeException("db down"));
		BrokerException e = refused("read_write");
		assertEquals(500, e.getStatus());
		assertEquals(BrokerException.AUDIT_FAILED, e.getCode());
	}

	// ---- /link ----

	@Test
	public void testLink() {
		when(bindings.findByLoginSub(SUB_A)).thenReturn(Optional.empty());
		when(bindings.findBySynapseUserId(USER_A)).thenReturn(Optional.empty());
		LinkResponse r = service.link(LOGIN, SYN);
		assertEquals(SUB_A, r.loginSub());
		assertEquals(USER_A, r.synapseUserId());
		ArgumentCaptor<Binding> b = ArgumentCaptor.forClass(Binding.class);
		verify(bindings).create(b.capture());
		assertEquals(Binding.SOURCE_LINK, b.getValue().source());
		AuditEntry row = onlyAuditRow();
		assertEquals("LINK", row.event());
	}

	@Test
	public void testLinkAlreadyLinkedLogin() {
		BrokerException e = assertThrows(BrokerException.class, () -> service.link(LOGIN, SYN));
		assertEquals(409, e.getStatus());
		assertEquals(BrokerException.ALREADY_LINKED, e.getCode());
		verify(bindings, never()).create(any());
		assertDeniedAudit(BrokerException.ALREADY_LINKED);
	}

	@Test
	public void testLinkAlreadyLinkedSynapseUser() {
		// A fresh login presenting a Synapse token for a user who is already bound.
		when(bindings.findByLoginSub(SUB_A)).thenReturn(Optional.empty());
		when(bindings.findBySynapseUserId(USER_A))
				.thenReturn(Optional.of(new Binding("kc-other", USER_A, Binding.SOURCE_SNAPSHOT, null, NOW)));
		assertEquals(BrokerException.ALREADY_LINKED,
				assertThrows(BrokerException.class, () -> service.link(LOGIN, SYN)).getCode());
		verify(bindings, never()).create(any());
	}

	@Test
	public void testLinkRace() {
		when(bindings.findByLoginSub(SUB_A)).thenReturn(Optional.empty());
		when(bindings.findBySynapseUserId(anyString())).thenReturn(Optional.empty());
		org.mockito.Mockito.doThrow(new DuplicateKeyException("dup")).when(bindings).create(any());
		assertEquals(409, assertThrows(BrokerException.class, () -> service.link(LOGIN, SYN)).getStatus());
	}
}
