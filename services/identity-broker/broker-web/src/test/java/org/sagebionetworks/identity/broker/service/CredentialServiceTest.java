package org.sagebionetworks.identity.broker.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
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
	static final String BUCKET = "sandbox-user-signed-data";
	static final String KEY = "arn:aws:kms:us-east-1:000000000000:key/k-100";
	static final String SESSION_ARN = "arn:aws:sts::000000000000:assumed-role/synapse-user-data/u3350001-p100";

	@Mock
	LoginTokenVerifier verifier;
	@Mock
	BindingDao bindings;
	@Mock
	SynapseClient synapse;
	@Mock
	ProjectKeyManager keys;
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
				"100/" + USER_A + "/", roleArn, externalId, kmsKeyArn);
	}

	static UploadDestination userSigned() {
		return dest(UploadDestination.USER_SIGNED_S3, BUCKET, null, null, null);
	}

	@BeforeEach
	public void before() {
		service = new CredentialService(TestConfigs.config(), verifier, bindings, synapse, keys, sts,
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
		assertEquals("100/", r.readPrefix());
		assertEquals("100/3350001/", r.writePrefix());
		assertEquals(KEY, r.kmsKeyArn());
		assertEquals("synapse-3350001", r.sourceIdentity());
		assertEquals(SESSION_ARN, r.sessionArn());

		ArgumentCaptor<SessionRequest> session = ArgumentCaptor.forClass(SessionRequest.class);
		verify(sts).assume(session.capture());
		assertEquals(TestConfigs.ROLE, session.getValue().roleArn());
		assertEquals("u3350001-p100", session.getValue().roleSessionName());
		assertEquals(3600, session.getValue().durationSeconds());
		assertNull(session.getValue().externalId());
		assertTrue(session.getValue().sessionPolicy().contains("arn:aws:s3:::sandbox-user-signed-data/100/3350001/*"));

		AuditEntry row = onlyAuditRow();
		assertEquals("CREDENTIALS", row.event());
		assertEquals(SUB_A, row.loginSub());
		assertEquals(USER_A, row.synapseUserId());
		assertEquals("100", row.projectId());
		assertEquals("syn102", row.entityId());
		assertEquals("read_write", row.permission());
		assertEquals("ALLOWED", row.outcome());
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
	public void testPartnerRoleNotOnAllowList() {
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101")).thenReturn(dest(
				UploadDestination.USER_SIGNED_S3, BUCKET, "arn:aws:iam::999999999999:role/evil", "x", "arn:aws:kms:k"));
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
		ArgumentCaptor<SessionRequest> session = ArgumentCaptor.forClass(SessionRequest.class);
		verify(sts).assume(session.capture());
		assertEquals(TestConfigs.PARTNER_ROLE, session.getValue().roleArn());
		assertEquals("ext-1", session.getValue().externalId());
		verifyNoInteractions(keys);
	}

	@Test
	public void testDestinationCannotPickKeyForSageRole() {
		// A kmsKeyArn without a partner role is ignored: Sage's role always uses the project key.
		when(synapse.getDefaultUploadDestination("synapse-token-A", "syn101"))
				.thenReturn(dest(UploadDestination.USER_SIGNED_S3, BUCKET, null, null, "arn:aws:kms:elsewhere"));
		assertEquals(KEY, request("read_write").kmsKeyArn());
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
