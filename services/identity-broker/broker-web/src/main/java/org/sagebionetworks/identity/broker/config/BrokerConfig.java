package org.sagebionetworks.identity.broker.config;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.sagebionetworks.identity.broker.aws.ProjectBucketManager;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.synapse.HttpSynapseClient;

/**
 * The broker's settings, all from environment variables (identity/CONTRACT.md,
 * "Broker configuration"). The AWS keys themselves are not read here: the AWS
 * SDK's default chain reads AWS_ACCESS_KEY_ID / AWS_SECRET_ACCESS_KEY (in the
 * sandbox) or the task role (in AWS).
 * <p>
 * Each project's bucket is named from {@code BROKER_PROJECT_BUCKET_TEMPLATE} (e.g.
 * {@code synapse-prod-project-{projectId}}), never from what Synapse says. Its bucket policy names three kinds of
 * principal as IAM ARN patterns ({@code ArnLike}), so that a bucket created by one stack instance still admits the
 * next one's roles: {@code BROKER_USER_DATA_ROLE_ARN_PATTERNS} (default: the user-data role),
 * {@code BROKER_BACKEND_PRINCIPAL_ARNS} (the Synapse backend, which may only check objects; default: the account root,
 * as LocalStack's default credentials are) and {@code BROKER_PRINCIPAL_ARN_PATTERNS} (the broker itself; default:
 * its principal). {@code BROKER_ALLOWED_BUCKETS} lists partner buckets only.
 * <p>
 * Moving a project's legacy files into its bucket (docs/legacy-storage-migration.md in synapse-in-a-box) runs as a
 * migration principal, never the backend or the broker: {@code BROKER_MIGRATION_PRINCIPAL_ARN_PATTERNS} (default: the
 * role {@code synapse-migration} of the user-data role's account) and the SourceIdentity its sessions must carry,
 * {@code BROKER_MIGRATION_SOURCE_IDENTITY} (default {@code synapse-migration}; {@code none} for a principal that
 * cannot set one, such as S3 Batch Operations). A project's bucket and key admit it only while the broker holds that
 * project's migration window open. Neither comes from a request.
 * <p>
 * {@code BROKER_DIRECT_LOGIN_CLIENT_ID} names the login service's client for Synapse's own sign-in page (default
 * {@code synapse-web}), which signs users in without a redirect: the page keeps that client's access token for the
 * broker and hands Synapse only its ID token. It is in {@code BROKER_ALLOWED_CLIENTS} like the broker's own clients.
 */
public record BrokerConfig(
		String issuer,
		String jwksUrl,
		String audience,
		Set<String> allowedClients,
		Set<String> serviceAccountClients,
		String webClientId,
		String sdkClientId,
		String directLoginClientId,
		String authorizationEndpoint,
		String tokenEndpoint,
		String synapseRepoUrl,
		String synapseAuthUrl,
		String synapseFileUrl,
		String awsEndpoint,
		String s3PublicEndpoint,
		String region,
		String userDataRoleArn,
		String brokerPrincipalArn,
		String projectBucketTemplate,
		List<String> userDataRoleArnPatterns,
		List<String> backendPrincipalArns,
		List<String> brokerPrincipalArnPatterns,
		List<String> migrationPrincipalArnPatterns,
		String migrationSourceIdentity,
		String stack,
		boolean s3RequireTls,
		Set<String> allowedBuckets,
		Set<String> allowedRoleArns,
		int sessionDurationSeconds,
		String dbUrl,
		String dbUser,
		String dbPassword,
		String adminPassword,
		Set<String> corsOrigins) {

	/** The sandbox's migration role, and the SourceIdentity its sessions carry. */
	public static final String MIGRATION_ROLE_NAME = "synapse-migration";
	public static final String MIGRATION_SOURCE_IDENTITY = "synapse-migration";

	public static BrokerConfig fromEnvironment() {
		return fromMap(System.getenv());
	}

	public static BrokerConfig fromMap(Map<String, String> env) {
		Env e = new Env(env);
		String issuer = JsonHttp.trimTrailingSlash(e.required("BROKER_ISSUER"));
		String repoUrl = JsonHttp.trimTrailingSlash(e.required("BROKER_SYNAPSE_REPO_URL"));
		String roleArn = e.required("BROKER_USER_DATA_ROLE_ARN");
		String brokerArn = e.get("BROKER_PRINCIPAL_ARN", "arn:aws:iam::" + accountOf(roleArn) + ":user/identity-broker");
		String s3PublicEndpoint = e.get("BROKER_S3_PUBLIC_ENDPOINT", null);
		String bucketTemplate = e.get("BROKER_PROJECT_BUCKET_TEMPLATE", "sandbox-project-" + ProjectBucketManager.PROJECT_ID);
		ProjectBucketManager.validateTemplate(bucketTemplate);
		return new BrokerConfig(
				issuer,
				e.get("BROKER_JWKS_URL", issuer + "/protocol/openid-connect/certs"),
				e.get("BROKER_AUDIENCE", "identity-broker"),
				e.set("BROKER_ALLOWED_CLIENTS", "identity-broker-web,identity-broker-sdk,synapse-web,pipeline-demo"),
				e.set("BROKER_SERVICE_ACCOUNT_CLIENTS", "pipeline-demo"),
				e.get("BROKER_WEB_CLIENT_ID", "identity-broker-web"),
				e.get("BROKER_SDK_CLIENT_ID", "identity-broker-sdk"),
				e.get("BROKER_DIRECT_LOGIN_CLIENT_ID", "synapse-web"),
				e.get("BROKER_AUTHORIZATION_ENDPOINT", issuer + "/protocol/openid-connect/auth"),
				e.get("BROKER_TOKEN_ENDPOINT", issuer + "/protocol/openid-connect/token"),
				repoUrl,
				e.get("BROKER_SYNAPSE_AUTH_URL", HttpSynapseClient.sibling(repoUrl, "auth")),
				e.get("BROKER_SYNAPSE_FILE_URL", HttpSynapseClient.sibling(repoUrl, "file")),
				e.get("BROKER_AWS_ENDPOINT", null),
				s3PublicEndpoint,
				e.get("AWS_REGION", "us-east-1"),
				roleArn,
				brokerArn,
				bucketTemplate,
				e.list("BROKER_USER_DATA_ROLE_ARN_PATTERNS", roleArn),
				e.list("BROKER_BACKEND_PRINCIPAL_ARNS", "arn:aws:iam::" + accountOf(roleArn) + ":root"),
				e.list("BROKER_PRINCIPAL_ARN_PATTERNS", brokerArn),
				e.list("BROKER_MIGRATION_PRINCIPAL_ARN_PATTERNS",
						"arn:aws:iam::" + accountOf(roleArn) + ":role/" + MIGRATION_ROLE_NAME),
				noneToNull(e.get("BROKER_MIGRATION_SOURCE_IDENTITY", MIGRATION_SOURCE_IDENTITY)),
				e.get("BROKER_STACK", "sandbox"),
				// Plain-HTTP S3 (the sandbox's emulator) cannot require TLS.
				Boolean.parseBoolean(e.get("BROKER_S3_REQUIRE_TLS",
						String.valueOf(s3PublicEndpoint == null || s3PublicEndpoint.startsWith("https:")))),
				e.set("BROKER_ALLOWED_BUCKETS", ""),
				e.set("BROKER_ALLOWED_ROLE_ARNS", ""),
				Integer.parseInt(e.get("BROKER_SESSION_DURATION_SECONDS", "3600")),
				e.required("BROKER_DB_URL"),
				e.get("BROKER_DB_USER", "identitybroker"),
				e.get("BROKER_DB_PASSWORD", ""),
				e.required("BROKER_ADMIN_PASSWORD"),
				e.set("BROKER_CORS_ORIGINS", "http://127.0.0.1:8888"));
	}

	private static String noneToNull(String v) {
		return v == null || v.equalsIgnoreCase("none") ? null : v;
	}

	/** The account id of an IAM ARN. */
	public static String accountOf(String arn) {
		String[] parts = arn.split(":");
		if (parts.length < 6 || !parts[0].equals("arn")) {
			throw new IllegalArgumentException("Not an ARN: " + arn);
		}
		return parts[4];
	}

	private record Env(Map<String, String> env) {

		String get(String name, String defaultValue) {
			String v = env.get(name);
			return v == null || v.isBlank() ? defaultValue : v.trim();
		}

		String required(String name) {
			String v = get(name, null);
			if (v == null) {
				throw new IllegalStateException("Environment variable " + name + " is required");
			}
			return v;
		}

		Set<String> set(String name, String defaultValue) {
			return Set.copyOf(list(name, defaultValue));
		}

		/** A comma-separated list, in order, without blanks or repeats. */
		List<String> list(String name, String defaultValue) {
			String v = get(name, defaultValue);
			Set<String> s = new LinkedHashSet<>();
			Arrays.stream(v.split(",")).map(String::trim).filter(x -> !x.isEmpty()).forEach(s::add);
			return List.copyOf(s);
		}
	}
}
