package org.sagebionetworks.identity.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.sagebionetworks.identity.cli.migration.CopyStep;
import org.sagebionetworks.identity.cli.migration.CopyStep.CopyReport;
import org.sagebionetworks.identity.cli.migration.CutoverStep;
import org.sagebionetworks.identity.cli.migration.CutoverStep.CutoverReport;
import org.sagebionetworks.identity.cli.migration.HttpSynapseAdmin;
import org.sagebionetworks.identity.cli.migration.IndexRows;
import org.sagebionetworks.identity.cli.migration.JsonFiles;
import org.sagebionetworks.identity.cli.migration.Journal;
import org.sagebionetworks.identity.cli.migration.LegacyIndexReader;
import org.sagebionetworks.identity.cli.migration.Manifest;
import org.sagebionetworks.identity.cli.migration.ManifestBuilder;
import org.sagebionetworks.identity.cli.migration.MigrationAudit;
import org.sagebionetworks.identity.cli.migration.ObjectStore;
import org.sagebionetworks.identity.cli.migration.RepointStep;
import org.sagebionetworks.identity.cli.migration.S3ObjectStore;
import org.sagebionetworks.identity.cli.migration.SynapseAdmin;
import org.sagebionetworks.identity.cli.migration.VerifyStep;
import org.sagebionetworks.identity.cli.migration.VerifyStep.VerifyReport;
import org.sagebionetworks.identity.http.BrokerAdminClient;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.synapse.HttpSynapseClient;
import org.sagebionetworks.identity.synapse.SynapseIds;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Moves one project's files from Synapse's own bucket into the project's own bucket, one step at a time (see
 * docs/legacy-storage-migration.md in synapse-in-a-box). Each step reads what the one before wrote in
 * {@code <work-dir>/syn<id>/}, writes its own file, and appends a row to the broker's audit log.
 *
 * <pre>
 * java -cp identity-broker-cli.jar org.sagebionetworks.identity.cli.ProjectStorageMigration &lt;step&gt; --project syn123 ...
 *
 *   index     read Synapse's database (read-only user) into manifest.json and its SHA-256
 *   copy      open the project's migration window (broker), copy each legacy file into the project's bucket as the
 *             migration principal: SSE-KMS with the project's key, tagged with where it came from (copy.json)
 *   verify    sizes, encryption, tags, the legacy ETags against Synapse's MD5, and each copy read back (verify.json)
 *   repoint   a new file handle per legacy one, created by its creator, swapped onto each version (repoint.jsonl)
 *   cutover   every version on its copy: close the window, mark the legacy objects nothing else uses (cutover.json);
 *             with --retire, after --retention-days (30), give them Synapse's archive tag, which expires them
 *   rollback  swap every version back while its legacy object exists, unmark the objects, close the window
 *   status    what the work directory says
 * </pre>
 *
 * Options (each also from the environment, upper case with underscores, e.g. {@code --db-user} from DB_USER):
 * {@code --work-dir} (migrations), {@code --jdbc-url --db-user --db-password} (index, cutover), {@code --legacy-bucket}
 * and {@code --legacy-storage-location-ids} (1), {@code --broker-url --broker-admin-password},
 * {@code --synapse-repo-url} and {@code --synapse-admin-token}, or in the sandbox {@code --synapse-admin-basic
 * admin:admin}, {@code --aws-endpoint --aws-region --migration-role-arn --source-identity} (synapse-migration),
 * {@code --multipart-threshold-mb} (5120), {@code --part-size-mb} (512), {@code --checksums} (true),
 * {@code --sample-rate} (1.0).
 */
public class ProjectStorageMigration {

	static final String MANIFEST = "manifest.json";
	static final String COPY = "copy.json";
	static final String VERIFY = "verify.json";
	static final String JOURNAL = "repoint.jsonl";
	static final String CUTOVER = "cutover.json";

	public static void main(String[] argv) throws Exception {
		if (argv.length == 0 || argv[0].startsWith("--")) {
			System.err.println("Usage: ProjectStorageMigration index|copy|verify|repoint|cutover|rollback|status"
					+ " --project syn123 [options]; see the class documentation");
			System.exit(2);
		}
		int code;
		try {
			code = new ProjectStorageMigration(new Args(Arrays.copyOfRange(argv, 1, argv.length)), Clock.systemUTC())
					.run(argv[0]);
		} catch (IllegalArgumentException | IllegalStateException e) {
			System.err.println(argv[0] + ": " + e.getMessage());
			code = 1;
		}
		System.exit(code);
	}

	private final Args args;
	private final Clock clock;
	private final String projectId;
	private final Path dir;
	private final JsonHttp http = new JsonHttp();

	ProjectStorageMigration(Args args, Clock clock) {
		this.args = args;
		this.clock = clock;
		String project = args.required("project");
		if (!SynapseIds.isEntityId(project) && !project.matches("\\d{1,19}")) {
			throw new IllegalArgumentException("--project must be a Synapse id such as syn123: " + project);
		}
		this.projectId = project.matches("\\d+") ? project : SynapseIds.numeric(project);
		this.dir = Path.of(args.get("work-dir", "migrations")).resolve("syn" + projectId);
	}

	int run(String command) throws Exception {
		return switch (command) {
			case "index" -> index();
			case "copy" -> copy();
			case "verify" -> verify();
			case "repoint" -> repoint();
			case "cutover" -> Boolean.parseBoolean(args.get("retire", "false")) ? retire() : cutover();
			case "rollback" -> rollback();
			case "status" -> status();
			default -> throw new IllegalArgumentException("Unknown step " + command);
		};
	}

	int index() throws SQLException {
		String legacyBucket = args.required("legacy-bucket");
		Set<Long> locations = Arrays.stream(args.get("legacy-storage-location-ids", "1").split(",")).map(String::trim)
				.filter(s -> !s.isEmpty()).map(Long::valueOf).collect(Collectors.toCollection(LinkedHashSet::new));
		IndexRows rows;
		try (Connection c = connect()) {
			rows = new LegacyIndexReader(c).read(Long.parseLong(projectId));
		}
		Manifest m = ManifestBuilder.build(rows, legacyBucket, locations, clock.instant());
		String sha = JsonFiles.writeWithSha256(dir.resolve(MANIFEST), m);
		Manifest.Summary s = m.summary();
		String outcome = "INDEXED " + s.versions() + " versions, " + s.fileHandles() + " file handles, " + s.bytes()
				+ " bytes; skipped " + s.skippedVersions() + "; second pass " + s.secondPass() + "; legacy objects to retire "
				+ s.legacyObjectsToRetire() + ", kept " + s.legacyObjectsKept();
		audit().record("MIGRATION_INDEX", projectId, outcome, sha, null);
		say(outcome);
		say("manifest " + dir.resolve(MANIFEST) + ", SHA-256 " + sha);
		m.skipped().forEach(v -> say("  skipped " + v.entityId() + "." + v.versionNumber() + ": " + v.reason()));
		m.secondPass().forEach(p -> say("  second pass: " + p.kind() + " " + p.ownerId() + ": " + p.detail()));
		m.files().stream().filter(f -> !f.otherUses().projects().isEmpty())
				.forEach(f -> say("  shared: file handle " + f.fileHandleId() + " is also used by " + f.otherUses().projects()));
		return 0;
	}

	int copy() {
		JsonFiles.Verified<Manifest> m = manifest();
		JsonHttp.Response w = broker().openMigrationWindow(projectId);
		if (!w.isSuccess()) {
			throw new IllegalStateException("The broker did not open the migration window: " + w.status() + " " + w.body());
		}
		JsonNode window = w.json();
		String bucket = window.path("bucket").asText();
		String key = window.path("kmsKeyArn").asText();
		say("migration window open: s3://" + bucket + ", key " + key + ", for " + window.path("principalArnPatterns"));
		ObjectStore store = objectStore();
		CopyReport r = new CopyStep(store).run(m.value(), m.sha256(), bucket, key, clock.instant());
		JsonFiles.write(dir.resolve(COPY), r);
		long already = r.objects().stream().filter(o -> CopyStep.ALREADY_COPIED.equals(o.outcome())).count();
		String outcome = r.failures() > 0
				? "FAILED " + r.failures() + " of " + r.objects().size() + " copies to s3://" + bucket
				: "COPIED " + r.objects().size() + " objects (" + already + " already there), " + r.bytes() + " bytes, to s3://"
						+ bucket;
		audit().record("MIGRATION_COPY", projectId, outcome, m.sha256(), r.sessionArn());
		say(outcome + " as " + r.sessionArn());
		r.objects().stream().filter(o -> CopyStep.FAILED.equals(o.outcome()))
				.forEach(o -> say("  " + o.fileHandleId() + ": " + o.reason()));
		return r.failures() > 0 ? 1 : 0;
	}

	int verify() throws Exception {
		JsonFiles.Verified<Manifest> m = manifest();
		Path copyFile = dir.resolve(COPY);
		requireFile(copyFile, "copy");
		CopyReport copy = JsonFiles.read(copyFile, CopyReport.class);
		String copySha = JsonFiles.sha256Hex(Files.readAllBytes(copyFile));
		VerifyReport r = new VerifyStep(objectStore(), Double.parseDouble(args.get("sample-rate", "1.0")))
				.run(m.value(), m.sha256(), copy, copySha, clock.instant());
		JsonFiles.write(dir.resolve(VERIFY), r);
		String outcome = r.ok() ? "VERIFIED " + r.objects() + " objects, " + r.bytes() + " bytes, " + r.reread() + " read back"
				: "FAILED " + r.problems().size() + " problems in " + r.objects() + " objects";
		audit().record("MIGRATION_VERIFY", projectId, outcome, m.sha256(), null);
		say(outcome);
		r.problems().forEach(p -> say("  " + p));
		return r.ok() ? 0 : 1;
	}

	int repoint() {
		JsonFiles.Verified<Manifest> m = manifest();
		requireFile(dir.resolve(VERIFY), "verify");
		CopyReport copy = JsonFiles.read(dir.resolve(COPY), CopyReport.class);
		VerifyReport verify = JsonFiles.read(dir.resolve(VERIFY), VerifyReport.class);
		RepointStep.Result r = new RepointStep(synapse(), new Journal(dir.resolve(JOURNAL)), clock).repoint(m.value(),
				m.sha256(), copy, verify);
		String outcome = "REPOINTED " + r.swapped() + " versions (" + r.alreadyDone() + " already), "
				+ r.fileHandlesCreated() + " new file handles" + (r.ok() ? "" : "; " + r.failures().size() + " failures");
		audit().record("MIGRATION_REPOINT", projectId, outcome, m.sha256(), null);
		say(outcome + "; journal " + dir.resolve(JOURNAL));
		r.failures().forEach(f -> say("  " + f));
		return r.ok() ? 0 : 1;
	}

	int cutover() {
		JsonFiles.Verified<Manifest> m = manifest();
		CopyReport copy = JsonFiles.read(dir.resolve(COPY), CopyReport.class);
		CutoverStep step = new CutoverStep(objectStore(), this::remainingUses);
		CutoverReport r = step.cutover(m.value(), m.sha256(), copy.targetBucket(), new Journal(dir.resolve(JOURNAL)),
				LocalDate.now(clock.withZone(ZoneOffset.UTC)));
		JsonFiles.write(dir.resolve(CUTOVER), r);
		closeWindow();
		int versions = m.value().files().stream().mapToInt(f -> f.versions().size()).sum();
		String outcome = "MIGRATED to s3://" + copy.targetBucket() + ": " + versions + " versions; legacy objects marked "
				+ r.marked().size() + ", kept " + r.kept().size();
		audit().record("MIGRATION_CUTOVER", projectId, outcome, m.sha256(), null);
		say(outcome);
		r.kept().forEach(o -> say("  kept s3://" + o.bucket() + "/" + o.key() + ": " + String.join("; ", o.reasons())));
		say("Rollback is possible until cutover --retire (not before " + LocalDate.parse(r.cutoverOn())
				.plusDays(retentionDays()) + ").");
		return 0;
	}

	int retire() {
		JsonFiles.Verified<Manifest> m = manifest();
		requireFile(dir.resolve(CUTOVER), "cutover");
		CutoverReport report = JsonFiles.read(dir.resolve(CUTOVER), CutoverReport.class);
		CutoverReport r = new CutoverStep(objectStore(), this::remainingUses).retire(report, retentionDays(),
				LocalDate.now(clock.withZone(ZoneOffset.UTC)));
		JsonFiles.write(dir.resolve(CUTOVER), r);
		long retired = r.marked().stream().filter(CutoverStep.ObjectState::retired).count();
		String outcome = "RETIRED " + retired + " legacy objects (synapse-status=archive); kept " + r.kept().size();
		audit().record("MIGRATION_CUTOVER", projectId, outcome, m.sha256(), null);
		say(outcome);
		return 0;
	}

	int rollback() throws Exception {
		JsonFiles.Verified<Manifest> m = manifest();
		ObjectStore store = objectStore();
		RepointStep.Result r = new RepointStep(synapse(), new Journal(dir.resolve(JOURNAL)), clock).rollback(m.value(),
				store);
		int unmarked = 0;
		Path cutover = dir.resolve(CUTOVER);
		if (Files.exists(cutover)) {
			unmarked = new CutoverStep(store, null).unmark(JsonFiles.read(cutover, CutoverReport.class));
			Files.move(cutover, dir.resolve("cutover.rolled-back-" + clock.instant().getEpochSecond() + ".json"),
					StandardCopyOption.REPLACE_EXISTING);
		}
		closeWindow();
		String outcome = "ROLLED BACK " + r.swapped() + " versions (" + r.alreadyDone() + " already); legacy objects unmarked "
				+ unmarked + (r.ok() ? "" : "; " + r.failures().size() + " failures");
		audit().record("MIGRATION_ROLLBACK", projectId, outcome, m.sha256(), null);
		say(outcome);
		r.failures().forEach(f -> say("  " + f));
		return r.ok() ? 0 : 1;
	}

	int status() {
		if (!Files.exists(dir.resolve(MANIFEST))) {
			say("syn" + projectId + ": not indexed (" + dir + ")");
			return 0;
		}
		JsonFiles.Verified<Manifest> m = manifest();
		say("syn" + projectId + ": manifest " + m.sha256() + ", " + m.value().summary());
		if (Files.exists(dir.resolve(COPY))) {
			CopyReport c = JsonFiles.read(dir.resolve(COPY), CopyReport.class);
			say("  copy: " + c.objects().size() + " objects to s3://" + c.targetBucket() + ", " + c.failures() + " failed");
		}
		if (Files.exists(dir.resolve(VERIFY))) {
			say("  verify: ok=" + JsonFiles.read(dir.resolve(VERIFY), VerifyReport.class).ok());
		}
		Journal j = new Journal(dir.resolve(JOURNAL));
		Map<String, Long> states = j.stateByVersion().values().stream()
				.collect(Collectors.groupingBy(Journal.Entry::action, Collectors.counting()));
		say("  versions: " + states + ", failures since: " + j.failures().size());
		if (Files.exists(dir.resolve(CUTOVER))) {
			CutoverReport c = JsonFiles.read(dir.resolve(CUTOVER), CutoverReport.class);
			say("  cutover " + c.cutoverOn() + ": marked " + c.marked().size() + ", kept " + c.kept().size()
					+ (c.retiredOn() == null ? "" : ", retired " + c.retiredOn()));
		}
		say("  window: " + broker().migrationWindow(projectId).body());
		return 0;
	}

	// ---------------------------------------------------------------- wiring

	private JsonFiles.Verified<Manifest> manifest() {
		JsonFiles.Verified<Manifest> m = JsonFiles.readVerified(dir.resolve(MANIFEST), Manifest.class);
		if (!projectId.equals(m.value().projectId())) {
			throw new IllegalStateException(dir.resolve(MANIFEST) + " is of project syn" + m.value().projectId());
		}
		return m;
	}

	private static void requireFile(Path p, String step) {
		if (!Files.exists(p)) {
			throw new IllegalStateException("Missing " + p + ": run " + step + " first");
		}
	}

	private Map<LegacyIndexReader.LegacyObject, List<String>> remainingUses(
			java.util.Collection<LegacyIndexReader.LegacyObject> objects) {
		try (Connection c = connect()) {
			return new LegacyIndexReader(c).remainingUses(objects);
		} catch (SQLException e) {
			throw new IllegalStateException("Reading Synapse's database failed: " + e.getMessage(), e);
		}
	}

	private Connection connect() throws SQLException {
		return DriverManager.getConnection(args.required("jdbc-url"), args.required("db-user"), args.get("db-password", ""));
	}

	private void closeWindow() {
		JsonHttp.Response r = broker().closeMigrationWindow(projectId);
		if (!r.isSuccess()) {
			throw new IllegalStateException("The broker did not close the migration window: " + r.status() + " " + r.body()
					+ "; run the step again");
		}
		say("migration window closed: s3://" + r.json().path("bucket").asText());
	}

	private int retentionDays() {
		return Integer.parseInt(args.get("retention-days", "30"));
	}

	private BrokerAdminClient broker() {
		return new BrokerAdminClient(http, args.required("broker-url"), args.required("broker-admin-password"));
	}

	private MigrationAudit audit() {
		return new MigrationAudit(broker());
	}

	private SynapseAdmin synapse() {
		String repo = JsonHttp.trimTrailingSlash(args.required("synapse-repo-url"));
		String file = args.get("synapse-file-url", HttpSynapseClient.sibling(repo, "file"));
		String token = args.get("synapse-admin-token", null);
		if (token == null) {
			String basic = args.required("synapse-admin-basic");
			int colon = basic.indexOf(':');
			if (colon < 0) {
				throw new IllegalArgumentException("--synapse-admin-basic must be user:password");
			}
			token = HttpSynapseAdmin.mintAdminToken(http, repo, basic.substring(0, colon), basic.substring(colon + 1),
					args.get("synapse-admin-user-id", "1"));
		}
		return new HttpSynapseAdmin(http, repo, file, token);
	}

	private ObjectStore objectStore() {
		long mib = 1024L * 1024;
		String sourceIdentity = args.get("source-identity", "synapse-migration");
		return S3ObjectStore.assumingRole(args.get("aws-endpoint", null), args.get("aws-region", "us-east-1"),
				args.required("migration-role-arn"), "migration-p" + projectId,
				"none".equalsIgnoreCase(sourceIdentity) ? null : sourceIdentity,
				Long.parseLong(args.get("multipart-threshold-mb", "5120")) * mib,
				Long.parseLong(args.get("part-size-mb", "512")) * mib,
				Boolean.parseBoolean(args.get("checksums", "true")));
	}

	private static void say(String line) {
		System.out.println(line);
	}

	/** For tests: the step's directory. */
	Path dir() {
		return dir;
	}

	static Instant now(Clock c) {
		return c.instant();
	}
}
