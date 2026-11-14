package org.sagebionetworks.identity.broker.config;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;

import javax.sql.DataSource;

import org.apache.commons.dbcp2.BasicDataSource;
import org.sagebionetworks.identity.broker.aws.BucketPolicyFactory;
import org.sagebionetworks.identity.broker.aws.ProjectBucketManager;
import org.sagebionetworks.identity.broker.aws.ProjectKeyManager;
import org.sagebionetworks.identity.broker.aws.StsSessionIssuer;
import org.sagebionetworks.identity.broker.dao.AuditDao;
import org.sagebionetworks.identity.broker.dao.BindingDao;
import org.sagebionetworks.identity.broker.dao.JdbcAuditDao;
import org.sagebionetworks.identity.broker.dao.JdbcBindingDao;
import org.sagebionetworks.identity.broker.dao.JdbcMigrationWindowDao;
import org.sagebionetworks.identity.broker.dao.MigrationWindowDao;
import org.sagebionetworks.identity.broker.dao.SchemaInitializer;
import org.sagebionetworks.identity.broker.service.AdminService;
import org.sagebionetworks.identity.broker.service.AuditRecorder;
import org.sagebionetworks.identity.broker.service.CredentialService;
import org.sagebionetworks.identity.broker.service.MigrationWindowService;
import org.sagebionetworks.identity.broker.web.AdminAuthenticator;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.jwt.JwksKeySource;
import org.sagebionetworks.identity.jwt.LoginTokenPolicy;
import org.sagebionetworks.identity.jwt.LoginTokenVerifier;
import org.sagebionetworks.identity.synapse.HttpSynapseClient;
import org.sagebionetworks.identity.synapse.SynapseClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.KmsClientBuilder;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsClientBuilder;

/**
 * The broker's beans, Java-configured like repository-managers'
 * ManagerConfiguration. Settings come from the environment only. The AWS
 * clients use the broker's own credentials (AWS_ACCESS_KEY_ID /
 * AWS_SECRET_ACCESS_KEY in the sandbox, the task role in AWS).
 */
@Configuration
public class BrokerAppConfig {

	@Bean
	public BrokerConfig brokerConfig() {
		return BrokerConfig.fromEnvironment();
	}

	@Bean
	public Clock clock() {
		return Clock.systemUTC();
	}

	@Bean
	public JsonHttp jsonHttp() {
		return new JsonHttp();
	}

	@Bean(destroyMethod = "close")
	public BasicDataSource dataSource(BrokerConfig config) {
		BasicDataSource ds = new BasicDataSource();
		ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
		ds.setUrl(config.dbUrl());
		ds.setUsername(config.dbUser());
		ds.setPassword(config.dbPassword());
		ds.setMaxTotal(10);
		ds.setValidationQuery("SELECT 1");
		ds.setTestOnBorrow(true);
		return ds;
	}

	@Bean
	public JdbcTemplate jdbcTemplate(DataSource dataSource) {
		return new JdbcTemplate(dataSource);
	}

	@Bean
	public TransactionTemplate transactionTemplate(DataSource dataSource) {
		return new TransactionTemplate(new DataSourceTransactionManager(dataSource));
	}

	@Bean
	public SchemaInitializer schemaInitializer(JdbcTemplate jdbc) {
		SchemaInitializer s = new SchemaInitializer(jdbc, 60, 2000);
		s.createTablesIfMissing();
		return s;
	}

	@Bean
	public BindingDao bindingDao(JdbcTemplate jdbc, SchemaInitializer schema) {
		return new JdbcBindingDao(jdbc);
	}

	@Bean
	public AuditDao auditDao(JdbcTemplate jdbc, TransactionTemplate tx, Clock clock, SchemaInitializer schema) {
		return new JdbcAuditDao(jdbc, tx, clock);
	}

	@Bean
	public AuditRecorder auditRecorder(AuditDao auditDao) {
		return new AuditRecorder(auditDao);
	}

	@Bean
	public LoginTokenVerifier loginTokenVerifier(BrokerConfig config, JsonHttp http, Clock clock) {
		LoginTokenPolicy policy = new LoginTokenPolicy(config.issuer(), config.audience(), config.allowedClients(),
				config.serviceAccountClients(), Duration.ofSeconds(30));
		return new LoginTokenVerifier(policy, new JwksKeySource(http, config.jwksUrl(), clock, Duration.ofSeconds(30)),
				clock);
	}

	@Bean
	public SynapseClient synapseClient(BrokerConfig config, JsonHttp http) {
		return new HttpSynapseClient(http, config.synapseRepoUrl(), config.synapseAuthUrl(), config.synapseFileUrl());
	}

	@Bean(destroyMethod = "close")
	public StsClient stsClient(BrokerConfig config) {
		StsClientBuilder b = StsClient.builder()
				.region(Region.of(config.region()))
				.credentialsProvider(DefaultCredentialsProvider.builder().build())
				.httpClientBuilder(ApacheHttpClient.builder());
		if (config.awsEndpoint() != null) {
			b.endpointOverride(URI.create(config.awsEndpoint()));
		}
		return b.build();
	}

	@Bean(destroyMethod = "close")
	public KmsClient kmsClient(BrokerConfig config) {
		KmsClientBuilder b = KmsClient.builder()
				.region(Region.of(config.region()))
				.credentialsProvider(DefaultCredentialsProvider.builder().build())
				.httpClientBuilder(ApacheHttpClient.builder());
		if (config.awsEndpoint() != null) {
			b.endpointOverride(URI.create(config.awsEndpoint()));
		}
		return b.build();
	}

	@Bean
	public MigrationWindowDao migrationWindowDao(JdbcTemplate jdbc, SchemaInitializer schema) {
		return new JdbcMigrationWindowDao(jdbc);
	}

	@Bean
	public ProjectKeyManager projectKeyManager(KmsClient kms, BrokerConfig config, MigrationWindowDao windows) {
		return new ProjectKeyManager(kms, config.brokerPrincipalArn(), config.userDataRoleArn(),
				new BucketPolicyFactory.MigrationAccess(config.migrationPrincipalArnPatterns(),
						config.migrationSourceIdentity()),
				windows);
	}

	/** Bucket settings only: the broker never reads or writes an object. */
	@Bean(destroyMethod = "close")
	public S3Client s3Client(BrokerConfig config) {
		S3ClientBuilder b = S3Client.builder()
				.region(Region.of(config.region()))
				.credentialsProvider(DefaultCredentialsProvider.builder().build())
				.httpClientBuilder(ApacheHttpClient.builder());
		if (config.awsEndpoint() != null) {
			// An emulator such as LocalStack: no per-bucket host names.
			b.endpointOverride(URI.create(config.awsEndpoint())).forcePathStyle(true);
		}
		return b.build();
	}

	@Bean
	public ProjectBucketManager projectBucketManager(S3Client s3, BrokerConfig config, MigrationWindowDao windows) {
		return new ProjectBucketManager(s3, config, windows);
	}

	@Bean
	public MigrationWindowService migrationWindowService(MigrationWindowDao windows, ProjectKeyManager keys,
			ProjectBucketManager buckets, AuditRecorder audit, BrokerConfig config, Clock clock) {
		return new MigrationWindowService(windows, keys, buckets, audit, config, clock);
	}

	@Bean
	public StsSessionIssuer stsSessionIssuer(StsClient sts) {
		return new StsSessionIssuer(sts);
	}

	@Bean
	public CredentialService credentialService(BrokerConfig config, LoginTokenVerifier verifier, BindingDao bindings,
			SynapseClient synapse, ProjectKeyManager keys, ProjectBucketManager buckets, StsSessionIssuer sessions,
			AuditRecorder audit, Clock clock) {
		return new CredentialService(config, verifier, bindings, synapse, keys, buckets, sessions, audit, clock);
	}

	@Bean
	public AdminService adminService(BindingDao bindings, AuditDao auditDao, AuditRecorder audit, Clock clock) {
		return new AdminService(bindings, auditDao, audit, clock);
	}

	@Bean
	public AdminAuthenticator adminAuthenticator(BrokerConfig config) {
		return new AdminAuthenticator(config.adminPassword());
	}
}
