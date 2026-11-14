package org.sagebionetworks.identity.broker.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public class SessionPolicyFactoryTest {

	static final String KEY = "arn:aws:kms:us-east-1:000000000000:key/k-100";

	static JsonNode parse(String s) throws Exception {
		return new ObjectMapper().readTree(s);
	}

	static List<String> texts(JsonNode array) {
		List<String> l = new ArrayList<>();
		array.forEach(n -> l.add(n.asText()));
		return l;
	}

	static JsonNode statement(JsonNode policy, String sid) {
		for (JsonNode s : policy.get("Statement")) {
			if (sid.equals(s.get("Sid").asText())) {
				return s;
			}
		}
		return null;
	}

	@Test
	public void testPrefixes() {
		assertEquals("100/", SessionPolicyFactory.readPrefix(null, "100"));
		assertEquals("100/", SessionPolicyFactory.readPrefix("", "100"));
		assertEquals("base/100/", SessionPolicyFactory.readPrefix("/base/", "100"));
	}

	@Test
	public void testReadOnlyWholeProjectBucket() throws Exception {
		// A project's own bucket: read everything in it, list without a prefix.
		JsonNode p = parse(SessionPolicyFactory.build("sandbox-project-100", "", null, KEY, Permission.READ_ONLY));
		JsonNode list = statement(p, "ListProjectPrefix");
		assertEquals(List.of("arn:aws:s3:::sandbox-project-100"), texts(list.get("Resource")));
		assertNull(list.get("Condition"));
		assertEquals(List.of("arn:aws:s3:::sandbox-project-100/*"), texts(statement(p, "ReadProjectObjects").get("Resource")));
		assertTrue(!p.toString().contains("s3:PutObject"));
	}

	@Test
	public void testReadWriteProjectBucket() throws Exception {
		JsonNode p = parse(SessionPolicyFactory.build("sandbox-project-100", "", "7/", KEY, Permission.READ_WRITE));
		// Writes only under the caller's own folder of the project's bucket.
		assertEquals(List.of("arn:aws:s3:::sandbox-project-100/7/*"), texts(statement(p, "WriteOwnObjects").get("Resource")));
		assertEquals(List.of("7/*"), texts(statement(p, "ListOwnMultipartUploads").get("Condition").get("StringLike")
				.get("s3:prefix")));
		assertEquals(List.of("arn:aws:s3:::sandbox-project-100/*"), texts(statement(p, "ReadProjectObjects").get("Resource")));
	}

	@Test
	public void testReadOnly() throws Exception {
		// A partner's bucket, which holds many projects: everything under the project's prefix.
		JsonNode p = parse(SessionPolicyFactory.build("partner-bucket", "100/", null, KEY, Permission.READ_ONLY));
		assertEquals("2012-10-17", p.get("Version").asText());
		assertEquals(3, p.get("Statement").size());

		JsonNode list = statement(p, "ListProjectPrefix");
		assertEquals(List.of("s3:ListBucket"), texts(list.get("Action")));
		assertEquals(List.of("arn:aws:s3:::partner-bucket"), texts(list.get("Resource")));
		assertEquals(List.of("100/*"), texts(list.get("Condition").get("StringLike").get("s3:prefix")));

		JsonNode read = statement(p, "ReadProjectObjects");
		assertEquals(List.of("s3:GetObject", "s3:GetObjectAttributes"), texts(read.get("Action")));
		assertEquals(List.of("arn:aws:s3:::partner-bucket/100/*"), texts(read.get("Resource")));

		JsonNode key = statement(p, "UseProjectKey");
		assertEquals(List.of("kms:Decrypt"), texts(key.get("Action")));
		assertEquals(List.of(KEY), texts(key.get("Resource")));

		// Nothing can write.
		assertTrue(!p.toString().contains("s3:PutObject"));
		assertTrue(!p.toString().contains("kms:GenerateDataKey"));
	}

	@Test
	public void testReadWrite() throws Exception {
		JsonNode p = parse(SessionPolicyFactory.build("partner-bucket", "100/", "100/7/", KEY,
				Permission.READ_WRITE));
		assertEquals(5, p.get("Statement").size());

		JsonNode write = statement(p, "WriteOwnObjects");
		assertEquals(List.of("s3:PutObject", "s3:AbortMultipartUpload", "s3:ListMultipartUploadParts"),
				texts(write.get("Action")));
		// Writes only under the caller's own folder of the project.
		assertEquals(List.of("arn:aws:s3:::partner-bucket/100/7/*"), texts(write.get("Resource")));

		JsonNode uploads = statement(p, "ListOwnMultipartUploads");
		assertEquals(List.of("100/7/*"), texts(uploads.get("Condition").get("StringLike").get("s3:prefix")));

		JsonNode key = statement(p, "UseProjectKey");
		assertEquals(List.of("kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey"), texts(key.get("Action")));

		// Reads still span the project.
		assertEquals(List.of("arn:aws:s3:::partner-bucket/100/*"),
				texts(statement(p, "ReadProjectObjects").get("Resource")));
		// AWS limits packed session policies to 2048 characters.
		assertTrue(p.toString().length() < 2048);
	}
}
