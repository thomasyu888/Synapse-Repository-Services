package org.sagebionetworks.identity.broker.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.broker.TestConfigs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.AlreadyExistsException;
import software.amazon.awssdk.services.kms.model.CreateAliasRequest;
import software.amazon.awssdk.services.kms.model.CreateKeyRequest;
import software.amazon.awssdk.services.kms.model.CreateKeyResponse;
import software.amazon.awssdk.services.kms.model.DescribeKeyRequest;
import software.amazon.awssdk.services.kms.model.DescribeKeyResponse;
import software.amazon.awssdk.services.kms.model.KeyMetadata;
import software.amazon.awssdk.services.kms.model.NotFoundException;
import software.amazon.awssdk.services.kms.model.Tag;

@ExtendWith(MockitoExtension.class)
public class ProjectKeyManagerTest {

	static final String BROKER = "arn:aws:iam::000000000000:user/identity-broker";
	static final String ARN = "arn:aws:kms:us-east-1:000000000000:key/k-100";

	@Mock
	KmsClient kms;

	ProjectKeyManager manager;

	@BeforeEach
	public void before() {
		manager = new ProjectKeyManager(kms, BROKER, TestConfigs.ROLE);
	}

	static DescribeKeyResponse described(String arn) {
		return DescribeKeyResponse.builder().keyMetadata(KeyMetadata.builder().arn(arn).keyId("k-100").build()).build();
	}

	@Test
	public void testExistingKey() {
		when(kms.describeKey(any(DescribeKeyRequest.class))).thenReturn(described(ARN));

		assertEquals(ARN, manager.getOrCreateProjectKey("100"));
		assertEquals(ARN, manager.getOrCreateProjectKey("100"));

		ArgumentCaptor<DescribeKeyRequest> req = ArgumentCaptor.forClass(DescribeKeyRequest.class);
		verify(kms, times(1)).describeKey(req.capture());
		assertEquals("alias/synapse/project/syn100", req.getValue().keyId());
		verify(kms, never()).createKey(any(CreateKeyRequest.class));
	}

	@Test
	public void testCreateOnFirstUse() throws Exception {
		when(kms.describeKey(any(DescribeKeyRequest.class))).thenThrow(NotFoundException.builder().message("no").build());
		when(kms.createKey(any(CreateKeyRequest.class))).thenReturn(
				CreateKeyResponse.builder().keyMetadata(KeyMetadata.builder().arn(ARN).keyId("k-100").build()).build());

		assertEquals(ARN, manager.getOrCreateProjectKey("100"));

		ArgumentCaptor<CreateKeyRequest> create = ArgumentCaptor.forClass(CreateKeyRequest.class);
		verify(kms).createKey(create.capture());
		assertEquals(List.of(Tag.builder().tagKey("synapseProjectId").tagValue("100").build()), create.getValue().tags());
		assertEquals("SYMMETRIC_DEFAULT", create.getValue().keySpecAsString());

		JsonNode policy = new ObjectMapper().readTree(create.getValue().policy());
		JsonNode admin = policy.get("Statement").get(0);
		assertEquals(BROKER, admin.get("Principal").get("AWS").asText());
		assertTrue(admin.get("Action").toString().contains("kms:PutKeyPolicy"));
		JsonNode use = policy.get("Statement").get(1);
		assertEquals(TestConfigs.ROLE, use.get("Principal").get("AWS").asText());
		assertEquals("[\"kms:Decrypt\",\"kms:Encrypt\",\"kms:GenerateDataKey\"]", use.get("Action").toString());
		assertEquals("100", use.get("Condition").get("StringEquals").get("aws:PrincipalTag/synapseProjectId").asText());
		assertEquals("100", use.get("Condition").get("StringEquals").get("kms:EncryptionContext:synapseProjectId").asText());
		// Only the broker and the user-data role are named: never the Synapse backend.
		assertEquals(2, policy.get("Statement").size());

		ArgumentCaptor<CreateAliasRequest> alias = ArgumentCaptor.forClass(CreateAliasRequest.class);
		verify(kms).createAlias(alias.capture());
		assertEquals("alias/synapse/project/syn100", alias.getValue().aliasName());
		assertEquals("k-100", alias.getValue().targetKeyId());
	}

	@Test
	public void testLostAliasRace() {
		String winner = "arn:aws:kms:us-east-1:000000000000:key/winner";
		when(kms.describeKey(any(DescribeKeyRequest.class)))
				.thenThrow(NotFoundException.builder().message("no").build())
				.thenReturn(described(winner));
		when(kms.createKey(any(CreateKeyRequest.class))).thenReturn(
				CreateKeyResponse.builder().keyMetadata(KeyMetadata.builder().arn(ARN).keyId("k-100").build()).build());
		when(kms.createAlias(any(CreateAliasRequest.class))).thenThrow(AlreadyExistsException.builder().message("x").build());

		assertEquals(winner, manager.getOrCreateProjectKey("100"));
	}
}
