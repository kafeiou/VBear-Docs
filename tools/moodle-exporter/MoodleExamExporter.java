import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.Date;
import java.util.regex.*;

/**
 * Standalone Moodle 4.x / 5.x -> VBear Online Exam Exporter CLI.
 *
 * <p>Zero external JSON dependencies (pure Java 21); bundles MariaDB Connector/J (LGPL)
 * when packaged via Maven as {@code moodle-exporter.jar} so it works out of the box with
 * both MySQL and MariaDB (and any other JDBC database via {@code --jdbc-url}).</p>
 *
 * <p>Exports:
 * <ul>
 *   <li>{@code gift/*.gift} - Moodle GIFT question banks compatible with VBear GiftParser</li>
 *   <li>{@code quizzes_summary.csv} &amp; {@code last_attempts.csv} - UTF-8 BOM spreadsheets for review</li>
 *   <li>{@code import_postgres.sql} &amp; {@code import_h2.sql} - Idempotent SQL import scripts</li>
 *   <li>{@code sync_users_postgres.sql} &amp; {@code sync_users_h2.sql} - Optional manual user re-link scripts</li>
 *   <li>{@code export_report.txt} - Summary and conversion notes</li>
 * </ul>
 * </p>
 */
public class MoodleExamExporter {

    private static final String VERSION = "1.2.0";

    static class Config {
        String dbType = "mariadb"; // mariadb | mysql | postgres | h2
        String host = "127.0.0.1";
        int port = 3306;
        boolean portSpecified = false;
        String db = "";
        String h2Path = "";
        String user = "";
        String password = "";
        String jdbcUrl = "";
        String prefix = "";
        String outDir = "./moodle-export";
        List<String> allowedGroups = new ArrayList<>();
        String importSql = "";
        boolean dryRun = false;
        boolean showHelp = false;
    }

    static class AnswerRow {
        int id;
        String text;
        double fraction;
    }

    static class QuestionRow {
        int slot;
        double maxmark;
        int questionId;
        String qtype;
        boolean singleChoice;
        int trueAnswerId;
        String title;
        String prompt;
        List<AnswerRow> answers = new ArrayList<>();
    }

    static class ExportChoice {
        String id;
        String text;
        double weight;
        int moodleAnswerId;
    }

    static class ExportQuestion {
        String id;
        String title;
        String type; // SINGLE_CHOICE | MULTIPLE_CHOICE | TRUE_FALSE
        String prompt;
        Boolean correctBoolean;
        int slot;
        int moodleQuestionId;
        List<ExportChoice> choices = new ArrayList<>();
    }

    static class QuizRow {
        int id;
        int courseId;
        String courseName;
        String name;
        double maxGrade;
        double sumGrades;
        List<QuestionRow> questions = new ArrayList<>();

        String examId;
        String title;
        String examCode;
        String examVersion;
        double versionNum;
        boolean disabled;
        String disableReason = "";
        String giftText;
        List<ExportQuestion> exportQuestions = new ArrayList<>();
    }

    static class QuestionAttemptDetail {
        long qattId;
        long usageId;
        int slot;
        int questionId;
        double maxmark;
        String responseSummary = "";
        Double fraction;
        String state = "";
        List<Integer> orderAnswerIds = new ArrayList<>();
        String answerValue;
        Map<Integer, Boolean> multiChoiceSelected = new LinkedHashMap<>();
    }

    static class AttemptRow {
        int quizId;
        long uniqueId;
        String username;
        String fullName;
        String email;
        int lastAttemptNo;
        double rawScore;
        double rawMaxScore;
        double quizMaxGrade;
        double finalScore;
        long startedAtMs;
        long finishedAtMs;
        Map<Integer, QuestionAttemptDetail> detailsBySlot = new HashMap<>();
        Map<Integer, QuestionAttemptDetail> detailsByQuestionId = new HashMap<>();
    }

    private static final Pattern REV_PATTERN = Pattern.compile("^(.*?)[\\s_]+Rev\\.?\\s*(\\d+(?:\\.\\d+)?).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern GENERIC_QUIZ_PATTERN = Pattern.compile("^(考試|測驗|quiz|bài kiểm tra|làm bài kiểm tra).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern VERSION_TAG_PATTERN = Pattern.compile("[\\(\\-\\s_]*[vV](\\d+(?:\\.\\d+)?)\\)?");
    private static final Pattern PREFIX_SAFE_PATTERN = Pattern.compile("^[a-zA-Z0-9_]*$");

    public static void main(String[] args) {
        try {
            int code = run(args);
            if (code != 0) {
                System.exit(code);
            }
        } catch (Exception e) {
            Throwable root = e;
            while (root instanceof java.lang.reflect.InvocationTargetException && root.getCause() != null) {
                root = root.getCause();
            }
            String msg = root.getMessage();
            System.err.println("[ERROR] " + (msg != null && !msg.isEmpty() ? msg : root.toString()));
            System.exit(1);
        }
    }

    public static int run(String[] args) throws Exception {
        Config cfg = parseArgs(args);
        if (cfg.showHelp) {
            printUsage();
            return 0;
        }
        if (cfg.password.isEmpty()) {
            String envPwd = System.getenv("MOODLE_DB_PASSWORD");
            if (envPwd == null || envPwd.isEmpty()) {
                envPwd = System.getenv("DB_PASSWORD");
            }
            if (envPwd != null) {
                cfg.password = envPwd;
            }
        }
        registerBundledDrivers();

        if (!cfg.importSql.isEmpty()) {
            return runImportSql(cfg);
        }

        if (cfg.jdbcUrl.isEmpty() && cfg.db.isEmpty() && cfg.h2Path.isEmpty()) {
            System.err.println("[ERROR] Missing required --db (or --jdbc-url). Run with --help for usage.");
            return 2;
        }
        if (cfg.user.isEmpty() && cfg.jdbcUrl.isEmpty()) {
            System.err.println("[ERROR] Missing required --user. Run with --help for usage.");
            return 2;
        }
        if (!cfg.prefix.isEmpty() && !PREFIX_SAFE_PATTERN.matcher(cfg.prefix).matches()) {
            System.err.println("[ERROR] Invalid table prefix: " + cfg.prefix);
            return 2;
        }

        String jdbcUrl = resolveJdbcUrl(cfg);

        Map<Integer, QuizRow> quizzes = new LinkedHashMap<>();
        List<AttemptRow> attempts = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String moodleRelease = "unknown";
        String detectedPrefix;
        int activeUsers = 0;

        System.out.println("VBear Moodle Exam Exporter v" + VERSION);
        System.out.println("Connecting to database...");

        try (Connection conn = DriverManager.getConnection(jdbcUrl, cfg.user, cfg.password)) {
            try {
                conn.setReadOnly(true);
            } catch (SQLException ignored) {
                // Some JDBC drivers (e.g. H2 in-memory) may ignore readOnly
            }

            detectedPrefix = cfg.prefix.isEmpty() ? detectTablePrefix(conn) : cfg.prefix;
            if (!PREFIX_SAFE_PATTERN.matcher(detectedPrefix).matches()) {
                throw new IllegalArgumentException("Detected unsafe table prefix: " + detectedPrefix);
            }

            moodleRelease = querySingleString(conn, "SELECT value FROM " + detectedPrefix + "config WHERE name = 'release'", "unknown");
            activeUsers = querySingleInt(conn, "SELECT COUNT(*) FROM " + detectedPrefix + "user WHERE deleted = 0 AND username <> 'guest'");

            System.out.println("Connected: " + conn.getMetaData().getDatabaseProductName() + " " + conn.getMetaData().getDatabaseProductVersion());
            System.out.println("Moodle release : " + moodleRelease);
            System.out.println("Table prefix   : " + detectedPrefix);
            System.out.println("Active users   : " + activeUsers);

            // Verify Moodle 4.x/5.x versioned question bank tables exist
            if (!tableExists(conn, detectedPrefix + "question_references")
                    || !tableExists(conn, detectedPrefix + "question_bank_entries")
                    || !tableExists(conn, detectedPrefix + "question_versions")) {
                throw new IllegalStateException("Moodle 4.x/5.x question bank tables (" + detectedPrefix
                        + "question_references / question_bank_entries / question_versions) were not found. "
                        + "This tool supports Moodle 4.0+ and 5.x.");
            }

            // 1. Load quizzes
            String quizSql = "SELECT q.id, q.course, c.fullname, q.name, q.grade, q.sumgrades "
                    + "FROM " + detectedPrefix + "quiz q "
                    + "JOIN " + detectedPrefix + "course c ON c.id = q.course "
                    + "ORDER BY q.id";
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(quizSql)) {
                while (rs.next()) {
                    QuizRow q = new QuizRow();
                    q.id = rs.getInt(1);
                    q.courseId = rs.getInt(2);
                    q.courseName = cleanText(rs.getString(3));
                    q.name = cleanText(rs.getString(4));
                    q.maxGrade = rs.getDouble(5);
                    if (q.maxGrade <= 0) q.maxGrade = 100.0;
                    q.sumGrades = rs.getDouble(6);
                    q.examId = "moodle-quiz-" + q.id;
                    quizzes.put(q.id, q);
                }
            }

            // 2. Load questions & answers (Moodle 4.x / 5.x versioned schema with ready->hidden fallback)
            boolean hasTrueFalseTable = tableExists(conn, detectedPrefix + "question_truefalse");
            String tfSelect = hasTrueFalseTable ? "COALESCE(tf.trueanswer, 0)" : "0";
            String tfJoin = hasTrueFalseTable ? "LEFT JOIN " + detectedPrefix + "question_truefalse tf ON tf.question = ques.id " : "";

            String qSql = "SELECT qs.quizid, qs.slot, qs.maxmark, ques.id, ques.qtype, COALESCE(mco.single, 1), "
                    + "ques.name, ques.questiontext, qa.id, qa.answer, qa.fraction, " + tfSelect + " "
                    + "FROM " + detectedPrefix + "quiz_slots qs "
                    + "JOIN " + detectedPrefix + "question_references qr ON qr.itemid = qs.id AND qr.component='mod_quiz' AND qr.questionarea='slot' "
                    + "JOIN " + detectedPrefix + "question_bank_entries qbe ON qbe.id = qr.questionbankentryid "
                    + "JOIN " + detectedPrefix + "question_versions qv ON qv.questionbankentryid = qbe.id "
                    + "  AND qv.version = COALESCE("
                    + "    qr.version, "
                    + "    (SELECT MAX(qv2.version) FROM " + detectedPrefix + "question_versions qv2 WHERE qv2.questionbankentryid = qbe.id AND qv2.status='ready'), "
                    + "    (SELECT MAX(qv3.version) FROM " + detectedPrefix + "question_versions qv3 WHERE qv3.questionbankentryid = qbe.id)"
                    + "  ) "
                    + "JOIN " + detectedPrefix + "question ques ON ques.id = qv.questionid "
                    + "LEFT JOIN " + detectedPrefix + "qtype_multichoice_options mco ON mco.questionid = ques.id "
                    + tfJoin
                    + "LEFT JOIN " + detectedPrefix + "question_answers qa ON qa.question = ques.id "
                    + "ORDER BY qs.quizid, qs.slot, qa.id";

            Map<String, QuestionRow> qMap = new LinkedHashMap<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(qSql)) {
                while (rs.next()) {
                    int quizId = rs.getInt(1);
                    QuizRow quiz = quizzes.get(quizId);
                    if (quiz == null) continue;
                    int slot = rs.getInt(2);
                    String key = quizId + ":" + slot;
                    QuestionRow qr = qMap.get(key);
                    if (qr == null) {
                        qr = new QuestionRow();
                        qr.slot = slot;
                        qr.maxmark = rs.getDouble(3);
                        qr.questionId = rs.getInt(4);
                        qr.qtype = rs.getString(5);
                        qr.singleChoice = rs.getInt(6) != 0;
                        qr.title = cleanText(rs.getString(7));
                        qr.prompt = htmlToPlainText(rs.getString(8));
                        qr.trueAnswerId = rs.getInt(12);
                        qMap.put(key, qr);
                        quiz.questions.add(qr);
                    }
                    int ansId = rs.getInt(9);
                    if (!rs.wasNull()) {
                        AnswerRow ar = new AnswerRow();
                        ar.id = ansId;
                        ar.text = htmlToPlainText(rs.getString(10));
                        ar.fraction = rs.getDouble(11);
                        qr.answers.add(ar);
                    }
                }
            }

            // 3. Load last finished non-preview attempts per (quiz, user)
            String aSql = "SELECT qa.quiz, u.username, COALESCE(u.lastname, ''), COALESCE(u.firstname, ''), "
                    + "COALESCE(u.email, ''), qa.attempt, COALESCE(qa.sumgrades, 0), COALESCE(q.sumgrades, 0), COALESCE(q.grade, 100), "
                    + "COALESCE(qa.timestart, 0), COALESCE(qa.timefinish, qa.timemodified, 0), COALESCE(qa.uniqueid, 0) "
                    + "FROM " + detectedPrefix + "quiz_attempts qa "
                    + "JOIN (SELECT quiz, userid, MAX(attempt) AS max_attempt FROM " + detectedPrefix + "quiz_attempts WHERE state='finished' AND preview=0 GROUP BY quiz, userid) latest "
                    + "  ON latest.quiz = qa.quiz AND latest.userid = qa.userid AND latest.max_attempt = qa.attempt "
                    + "JOIN " + detectedPrefix + "quiz q ON q.id = qa.quiz "
                    + "JOIN " + detectedPrefix + "user u ON u.id = qa.userid "
                    + "WHERE qa.state='finished' AND qa.preview=0 AND u.deleted=0 "
                    + "ORDER BY qa.quiz, u.username";
            Map<Long, AttemptRow> attemptByUsageId = new HashMap<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(aSql)) {
                while (rs.next()) {
                    AttemptRow a = new AttemptRow();
                    a.quizId = rs.getInt(1);
                    a.username = rs.getString(2).trim().toLowerCase(Locale.ROOT);
                    String full = cleanText(rs.getString(3) + rs.getString(4));
                    a.fullName = full.isEmpty() ? a.username : full;
                    a.email = rs.getString(5).trim();
                    a.lastAttemptNo = rs.getInt(6);
                    a.rawScore = rs.getDouble(7);
                    a.rawMaxScore = rs.getDouble(8);
                    a.quizMaxGrade = rs.getDouble(9) > 0 ? rs.getDouble(9) : 100.0;
                    a.finalScore = a.rawMaxScore > 0
                            ? Math.round((a.rawScore / a.rawMaxScore) * a.quizMaxGrade * 100.0) / 100.0
                            : 0.0;
                    a.startedAtMs = rs.getLong(10) * 1000L;
                    a.finishedAtMs = rs.getLong(11) * 1000L;
                    a.uniqueId = rs.getLong(12);
                    attempts.add(a);
                    if (a.uniqueId > 0) {
                        attemptByUsageId.put(a.uniqueId, a);
                    }
                }
            }

            // 3b. Load per-question attempt details & responses (Moodle Question Engine)
            if (!attemptByUsageId.isEmpty()
                    && tableExists(conn, detectedPrefix + "question_attempts")
                    && tableExists(conn, detectedPrefix + "question_attempt_steps")
                    && tableExists(conn, detectedPrefix + "question_attempt_step_data")) {
                Map<Long, QuestionAttemptDetail> detailByQattId = new HashMap<>();
                String qaDetailSql = "SELECT qatt.id, qatt.questionusageid, qatt.slot, qatt.questionid, "
                        + "COALESCE(qatt.maxmark, 0), COALESCE(qatt.responsesummary, ''), "
                        + "(SELECT qas.fraction FROM " + detectedPrefix + "question_attempt_steps qas "
                        + " WHERE qas.questionattemptid = qatt.id AND qas.fraction IS NOT NULL "
                        + " ORDER BY qas.sequencenumber DESC LIMIT 1) AS final_fraction, "
                        + "(SELECT qas.state FROM " + detectedPrefix + "question_attempt_steps qas "
                        + " WHERE qas.questionattemptid = qatt.id "
                        + " ORDER BY qas.sequencenumber DESC LIMIT 1) AS final_state "
                        + "FROM " + detectedPrefix + "question_attempts qatt "
                        + "JOIN " + detectedPrefix + "quiz_attempts qa ON qa.uniqueid = qatt.questionusageid "
                        + "JOIN (SELECT quiz, userid, MAX(attempt) AS max_attempt FROM " + detectedPrefix + "quiz_attempts WHERE state='finished' AND preview=0 GROUP BY quiz, userid) latest "
                        + "  ON latest.quiz = qa.quiz AND latest.userid = qa.userid AND latest.max_attempt = qa.attempt "
                        + "WHERE qa.state='finished' AND qa.preview=0 "
                        + "ORDER BY qatt.questionusageid, qatt.slot";
                try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(qaDetailSql)) {
                    while (rs.next()) {
                        long usageId = rs.getLong(2);
                        AttemptRow att = attemptByUsageId.get(usageId);
                        if (att == null) continue;
                        QuestionAttemptDetail d = new QuestionAttemptDetail();
                        d.qattId = rs.getLong(1);
                        d.usageId = usageId;
                        d.slot = rs.getInt(3);
                        d.questionId = rs.getInt(4);
                        d.maxmark = rs.getDouble(5);
                        d.responseSummary = cleanText(rs.getString(6));
                        double fracVal = rs.getDouble(7);
                        d.fraction = rs.wasNull() ? null : fracVal;
                        d.state = rs.getString(8) == null ? "" : rs.getString(8).trim();
                        att.detailsBySlot.put(d.slot, d);
                        att.detailsByQuestionId.put(d.questionId, d);
                        detailByQattId.put(d.qattId, d);
                    }
                }

                if (!detailByQattId.isEmpty()) {
                    String stepDataSql = "SELECT qas.questionattemptid, qas.sequencenumber, qasd.name, qasd.value "
                            + "FROM " + detectedPrefix + "question_attempt_step_data qasd "
                            + "JOIN " + detectedPrefix + "question_attempt_steps qas ON qas.id = qasd.attemptstepid "
                            + "JOIN " + detectedPrefix + "question_attempts qatt ON qatt.id = qas.questionattemptid "
                            + "JOIN " + detectedPrefix + "quiz_attempts qa ON qa.uniqueid = qatt.questionusageid "
                            + "JOIN (SELECT quiz, userid, MAX(attempt) AS max_attempt FROM " + detectedPrefix + "quiz_attempts WHERE state='finished' AND preview=0 GROUP BY quiz, userid) latest "
                            + "  ON latest.quiz = qa.quiz AND latest.userid = qa.userid AND latest.max_attempt = qa.attempt "
                            + "WHERE qa.state='finished' AND qa.preview=0 "
                            + "  AND (qasd.name = '_order' OR qasd.name = 'answer' OR qasd.name LIKE 'choice%') "
                            + "ORDER BY qas.questionattemptid, qas.sequencenumber";
                    try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(stepDataSql)) {
                        while (rs.next()) {
                            QuestionAttemptDetail d = detailByQattId.get(rs.getLong(1));
                            if (d == null) continue;
                            String name = rs.getString(3);
                            String val = rs.getString(4);
                            if (name == null || val == null) continue;
                            if ("_order".equals(name)) {
                                d.orderAnswerIds.clear();
                                for (String part : val.split(",")) {
                                    String p = part.trim();
                                    if (!p.isEmpty()) {
                                        try {
                                            d.orderAnswerIds.add(Integer.parseInt(p));
                                        } catch (NumberFormatException ignored) {
                                        }
                                    }
                                }
                            } else if ("answer".equals(name)) {
                                d.answerValue = val.trim();
                            } else if (name.startsWith("choice")) {
                                try {
                                    int cIdx = Integer.parseInt(name.substring("choice".length()));
                                    d.multiChoiceSelected.put(cIdx, "1".equals(val.trim()));
                                } catch (NumberFormatException ignored) {
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Parse metadata & filter empty quizzes
        List<QuizRow> validQuizzes = new ArrayList<>();
        for (QuizRow q : quizzes.values()) {
            if (q.questions.isEmpty()) {
                warnings.add("SKIPPED empty quiz id=" + q.id + " (" + q.name + ")");
                continue;
            }
            parseQuizMeta(q);
            validQuizzes.add(q);
        }

        // 5. Mark older versions of the same exam_code as disabled
        Map<String, List<QuizRow>> byCode = new LinkedHashMap<>();
        for (QuizRow q : validQuizzes) {
            byCode.computeIfAbsent(q.examCode.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(q);
        }
        for (List<QuizRow> group : byCode.values()) {
            if (group.size() <= 1) continue;
            double maxVer = group.stream().mapToDouble(x -> x.versionNum).max().orElse(0);
            int maxIdAtMaxVer = group.stream()
                    .filter(x -> Math.abs(x.versionNum - maxVer) < 1e-6)
                    .mapToInt(x -> x.id).max().orElse(0);
            for (QuizRow q : group) {
                boolean isOlder = q.versionNum < maxVer - 1e-6
                        || (Math.abs(q.versionNum - maxVer) < 1e-6 && q.id < maxIdAtMaxVer);
                if (isOlder && !q.disabled) {
                    q.disabled = true;
                    q.disableReason = "older_version";
                }
            }
        }

        // 6. Build GIFT text & structured ExportQuestion list
        int enabledCount = 0;
        int disabledCount = 0;
        for (QuizRow q : validQuizzes) {
            q.giftText = buildGiftAndModel(q, warnings);
            if (q.disabled) disabledCount++;
            else enabledCount++;
        }

        Map<Integer, QuizRow> validQuizMap = new HashMap<>();
        for (QuizRow q : validQuizzes) {
            validQuizMap.put(q.id, q);
        }
        List<AttemptRow> validAttempts = new ArrayList<>();
        for (AttemptRow a : attempts) {
            if (validQuizMap.containsKey(a.quizId)) {
                validAttempts.add(a);
            }
        }

        System.out.println("--------------------------------------------------");
        System.out.println("Quizzes exported : " + validQuizzes.size() + " (enabled=" + enabledCount + ", disabled=" + disabledCount + ")");
        System.out.println("Last attempts    : " + validAttempts.size());
        System.out.println("Warnings / notes : " + warnings.size());

        if (cfg.dryRun) {
            System.out.println("[DRY-RUN] No files were written.");
            for (String w : warnings) {
                System.out.println("  - " + w);
            }
            return 0;
        }

        // 7. Write all output artifacts
        Path outDir = Paths.get(cfg.outDir);
        Path giftDir = outDir.resolve("gift");
        Files.createDirectories(giftDir);

        for (QuizRow q : validQuizzes) {
            String safeFile = String.format("Q%03d_%s_%s.gift", q.id, sanitizeFileName(q.examCode), sanitizeFileName(q.examVersion));
            Files.writeString(giftDir.resolve(safeFile), q.giftText, StandardCharsets.UTF_8);
        }

        try (PrintWriter pw = utf8BomWriter(outDir.resolve("quizzes_summary.csv"))) {
            pw.println("moodle_quiz_id,exam_id,exam_code,exam_version,status,disable_reason,course_name,title,question_count,max_grade,gift_file");
            for (QuizRow q : validQuizzes) {
                String safeFile = String.format("Q%03d_%s_%s.gift", q.id, sanitizeFileName(q.examCode), sanitizeFileName(q.examVersion));
                pw.printf("%d,%s,%s,%s,%s,%s,%s,%s,%d,%.2f,%s%n",
                        q.id, csv(q.examId), csv(q.examCode), csv(q.examVersion),
                        q.disabled ? "disabled" : "enabled", csv(q.disableReason),
                        csv(q.courseName), csv(q.title), q.exportQuestions.size(), q.maxGrade, csv(safeFile));
            }
        }

        SimpleDateFormat isoFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        try (PrintWriter pw = utf8BomWriter(outDir.resolve("last_attempts.csv"))) {
            pw.println("moodle_quiz_id,exam_id,exam_code,exam_version,exam_title,username,full_name,email,last_attempt_no,final_score,max_score,finished_at");
            for (AttemptRow a : validAttempts) {
                QuizRow q = validQuizMap.get(a.quizId);
                pw.printf("%d,%s,%s,%s,%s,%s,%s,%s,%d,%.2f,%.2f,%s%n",
                        a.quizId, csv(q.examId), csv(q.examCode), csv(q.examVersion), csv(q.title),
                        csv(a.username), csv(a.fullName), csv(a.email),
                        a.lastAttemptNo, a.finalScore, a.quizMaxGrade,
                        a.finishedAtMs > 0 ? isoFmt.format(new Date(a.finishedAtMs)) : "");
            }
        }

        writeSqlScript(outDir.resolve("import_postgres.sql"), validQuizzes, validAttempts, validQuizMap, moodleRelease, cfg.allowedGroups, true);
        writeSqlScript(outDir.resolve("import_h2.sql"), validQuizzes, validAttempts, validQuizMap, moodleRelease, cfg.allowedGroups, false);
        writeSyncUsersPostgres(outDir.resolve("sync_users_postgres.sql"));
        writeSyncUsersH2(outDir.resolve("sync_users_h2.sql"));

        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(outDir.resolve("export_report.txt"), StandardCharsets.UTF_8))) {
            pw.println("Moodle -> VBear Online Exam Export Report");
            pw.println("================================================");
            pw.println("Moodle release         : " + moodleRelease);
            pw.println("Table prefix           : " + detectedPrefix);
            pw.println("Active Moodle users    : " + activeUsers);
            pw.println("Valid quizzes exported : " + validQuizzes.size());
            pw.println("  - enabled            : " + enabledCount);
            pw.println("  - disabled           : " + disabledCount);
            pw.println("Last attempts exported : " + validAttempts.size());
            if (!cfg.allowedGroups.isEmpty()) {
                pw.println("Assigned allowed groups: " + String.join(", ", cfg.allowedGroups));
            }
            pw.println("Warnings / Notes (" + warnings.size() + "):");
            for (String w : warnings) {
                pw.println("  - " + w);
            }
        }

        System.out.println("Output directory : " + outDir.toAbsolutePath());
        System.out.println("EXPORT SUCCEEDED.");
        return 0;
    }

    private static Config parseArgs(String[] args) {
        Config cfg = new Config();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "-h":
                case "--help":
                    cfg.showHelp = true;
                    break;
                case "--db-type":
                    cfg.dbType = nextArg(args, ++i, "--db-type").trim().toLowerCase(Locale.ROOT);
                    break;
                case "--host":
                    cfg.host = nextArg(args, ++i, "--host");
                    break;
                case "--port":
                    cfg.port = Integer.parseInt(nextArg(args, ++i, "--port"));
                    cfg.portSpecified = true;
                    break;
                case "--db":
                    cfg.db = nextArg(args, ++i, "--db");
                    break;
                case "--h2-path":
                    cfg.h2Path = nextArg(args, ++i, "--h2-path").trim();
                    break;
                case "--user":
                    cfg.user = nextArg(args, ++i, "--user");
                    break;
                case "--password":
                    cfg.password = nextArg(args, ++i, "--password");
                    break;
                case "--jdbc-url":
                    cfg.jdbcUrl = nextArg(args, ++i, "--jdbc-url");
                    break;
                case "--prefix":
                    cfg.prefix = nextArg(args, ++i, "--prefix");
                    break;
                case "--out":
                    cfg.outDir = nextArg(args, ++i, "--out");
                    break;
                case "--allowed-group": {
                    String rawGroups = nextArg(args, ++i, "--allowed-group");
                    for (String part : rawGroups.split(",")) {
                        String g = part.trim();
                        if (!g.isEmpty()) {
                            boolean exists = false;
                            for (String existing : cfg.allowedGroups) {
                                if (existing.equalsIgnoreCase(g)) {
                                    exists = true;
                                    break;
                                }
                            }
                            if (!exists) {
                                cfg.allowedGroups.add(g);
                            }
                        }
                    }
                    break;
                }
                case "--import-sql":
                    cfg.importSql = nextArg(args, ++i, "--import-sql").trim();
                    break;
                case "--dry-run":
                    cfg.dryRun = true;
                    break;
                default:
                    throw new IllegalArgumentException("Unknown argument: " + a);
            }
        }
        return cfg;
    }

    private static String nextArg(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[idx];
    }

    private static void registerBundledDrivers() {
        for (String driver : new String[]{"org.mariadb.jdbc.Driver", "org.postgresql.Driver", "org.h2.Driver"}) {
            try {
                Class.forName(driver);
            } catch (ClassNotFoundException ignored) {
            }
        }
    }

    private static String resolveJdbcUrl(Config cfg) {
        if (!cfg.jdbcUrl.isEmpty()) {
            return cfg.jdbcUrl;
        }
        String type = cfg.dbType == null ? "mariadb" : cfg.dbType.trim().toLowerCase(Locale.ROOT);
        switch (type) {
            case "h2": {
                String path = !cfg.h2Path.isEmpty() ? cfg.h2Path : cfg.db;
                if (path.isEmpty()) {
                    throw new IllegalArgumentException("Missing --h2-path (or --db) for --db-type h2");
                }
                if (path.endsWith(".mv.db")) {
                    path = path.substring(0, path.length() - ".mv.db".length());
                }
                if (!cfg.importSql.isEmpty()) {
                    Path p = Paths.get(path);
                    if (Files.isDirectory(p)) {
                        if (Files.isRegularFile(p.resolve("db").resolve("docs.mv.db"))) {
                            path = p.resolve("db").resolve("docs").toString();
                        } else if (Files.isRegularFile(p.resolve("docs.mv.db"))) {
                            path = p.resolve("docs").toString();
                        }
                    }
                    Path mvDb = Paths.get(path + ".mv.db");
                    if (!Files.isRegularFile(mvDb)) {
                        throw new IllegalArgumentException("H2 database file not found: " + mvDb.toAbsolutePath()
                                + " (pass the path ending with data/db/docs without .mv.db)");
                    }
                    return "jdbc:h2:" + path + ";IFEXISTS=TRUE";
                }
                return "jdbc:h2:" + path;
            }
            case "postgres":
            case "postgresql":
            case "pgsql": {
                int port = cfg.portSpecified ? cfg.port : 5432;
                return String.format("jdbc:postgresql://%s:%d/%s?connectTimeout=10&socketTimeout=30",
                        cfg.host, port, cfg.db);
            }
            case "mariadb":
            case "mysql": {
                int port = cfg.portSpecified ? cfg.port : 3306;
                return String.format("jdbc:mariadb://%s:%d/%s?useUnicode=true&characterEncoding=utf8mb4&connectTimeout=10000&socketTimeout=30000",
                        cfg.host, port, cfg.db);
            }
            default:
                throw new IllegalArgumentException("Unsupported --db-type: " + cfg.dbType + " (supported: mariadb, mysql, postgres, h2)");
        }
    }

    private static int runImportSql(Config cfg) throws Exception {
        Path sqlPath = Paths.get(cfg.importSql);
        if (!Files.isRegularFile(sqlPath)) {
            System.err.println("[ERROR] SQL file not found: " + sqlPath.toAbsolutePath());
            return 2;
        }
        String jdbcUrl = resolveJdbcUrl(cfg);
        String user = cfg.user;
        if (user.isEmpty() && jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:h2:")) {
            user = "sa";
        }

        System.out.println("VBear Moodle Exam Exporter / Importer v" + VERSION);
        System.out.println("Import SQL file : " + sqlPath.toAbsolutePath());
        System.out.println("Target JDBC URL : " + jdbcUrl);

        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, cfg.password)) {
            System.out.println("Connected       : " + conn.getMetaData().getDatabaseProductName() + " " + conn.getMetaData().getDatabaseProductVersion());
            if (jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:h2:")) {
                // Use bundled H2 native RunScript for maximum compatibility
                Class<?> runScriptClass = Class.forName("org.h2.tools.RunScript");
                java.lang.reflect.Method executeMethod = runScriptClass.getMethod("execute", Connection.class, Reader.class);
                try (Reader reader = Files.newBufferedReader(sqlPath, StandardCharsets.UTF_8)) {
                    try {
                        executeMethod.invoke(null, conn, reader);
                    } catch (java.lang.reflect.InvocationTargetException ite) {
                        if (ite.getCause() instanceof Exception) {
                            throw (Exception) ite.getCause();
                        }
                        throw ite;
                    }
                }
                System.out.println("IMPORT SUCCEEDED (H2 RunScript).");
                if (!cfg.allowedGroups.isEmpty()) {
                    applyAllowedGroupsOnImport(conn, cfg.allowedGroups);
                }
                return 0;
            }

            // Atomic transactional execution for PostgreSQL / MariaDB / MySQL
            String sqlContent = Files.readString(sqlPath, StandardCharsets.UTF_8);
            if (sqlContent.startsWith("\uFEFF")) {
                sqlContent = sqlContent.substring(1);
            }
            List<String> statements = splitSqlStatements(sqlContent);
            boolean prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            int executed = 0;
            try (Statement st = conn.createStatement()) {
                for (String stmt : statements) {
                    String upper = stmt.trim().toUpperCase(Locale.ROOT);
                    if (upper.isEmpty() || "BEGIN".equals(upper) || "COMMIT".equals(upper)
                            || "SET AUTOCOMMIT FALSE".equals(upper) || "START TRANSACTION".equals(upper)) {
                        continue;
                    }
                    st.execute(stmt);
                    executed++;
                }
                conn.commit();
            } catch (Exception e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(prevAutoCommit);
                } catch (SQLException ignored) {
                }
            }
            System.out.println("Statements run  : " + executed);
            System.out.println("IMPORT SUCCEEDED.");
            if (!cfg.allowedGroups.isEmpty()) {
                applyAllowedGroupsOnImport(conn, cfg.allowedGroups);
            }
            return 0;
        }
    }

    private static void applyAllowedGroupsOnImport(Connection conn, List<String> requestedGroups) throws SQLException {
        Map<String, String> nameToId = new HashMap<>();
        Map<String, String> nameToCanonical = new HashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT GRP_ID_C, GRP_NAME_C FROM T_GROUP WHERE GRP_DELETEDATE_D IS NULL")) {
            while (rs.next()) {
                String id = rs.getString(1);
                String name = rs.getString(2);
                if (id != null && name != null) {
                    String key = name.trim().toLowerCase(Locale.ROOT);
                    nameToId.put(key, id.trim());
                    nameToCanonical.put(key, name.trim());
                }
            }
        }

        List<String> resolvedIds = new ArrayList<>();
        List<String> resolvedLabels = new ArrayList<>();
        for (String req : requestedGroups) {
            String key = req.trim().toLowerCase(Locale.ROOT);
            String id = nameToId.get(key);
            if (id != null) {
                if (!resolvedIds.contains(id)) {
                    resolvedIds.add(id);
                    resolvedLabels.add(nameToCanonical.get(key) + " (" + id + ")");
                }
            } else {
                System.err.println("[WARN] Group not found in T_GROUP: " + req);
            }
        }

        if (resolvedIds.isEmpty()) {
            System.err.println("[WARN] None of the specified --allowed-group names were found in T_GROUP; keeping existing allowed_groups unchanged.");
            return;
        }

        StringBuilder replacementJson = new StringBuilder("\"allowed_groups\":[");
        for (int i = 0; i < resolvedIds.size(); i++) {
            if (i > 0) replacementJson.append(",");
            replacementJson.append("\"").append(jsonEsc(resolvedIds.get(i))).append("\"");
        }
        replacementJson.append("]");
        String replacement = replacementJson.toString();
        Pattern allowedGroupsPattern = Pattern.compile("\"allowed_groups\"\\s*:\\s*\\[[^\\]]*\\]");

        boolean prevAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        int updatedCount = 0;
        try {
            List<String[]> updates = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT PLD_ID_C, PLD_VALUE_C FROM T_PLUGIN_DATA "
                                 + "WHERE PLD_IDPLUGIN_C = 'online-exam' AND PLD_COLLECTION_C = 'exams' AND PLD_KEY_C LIKE 'moodle-quiz-%'")) {
                while (rs.next()) {
                    String pldId = rs.getString(1);
                    String val = rs.getString(2);
                    if (pldId == null || val == null) continue;
                    Matcher m = allowedGroupsPattern.matcher(val);
                    if (m.find()) {
                        String newVal = m.replaceFirst(Matcher.quoteReplacement(replacement));
                        updates.add(new String[]{pldId, newVal});
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE T_PLUGIN_DATA SET PLD_VALUE_C = ?, PLD_UPDATEDATE_D = CURRENT_TIMESTAMP WHERE PLD_ID_C = ?")) {
                for (String[] u : updates) {
                    ps.setString(1, u[1]);
                    ps.setString(2, u[0]);
                    ps.addBatch();
                    updatedCount++;
                }
                ps.executeBatch();
            }
            conn.commit();
        } catch (Exception e) {
            try {
                conn.rollback();
            } catch (SQLException ignored) {
            }
            throw e;
        } finally {
            try {
                conn.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
        System.out.println("Allowed groups  : " + String.join(", ", resolvedLabels) + " -> updated " + updatedCount + " imported exams.");
    }

    private static List<String> splitSqlStatements(String sql) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingleQuote = false;
        int len = sql.length();
        for (int i = 0; i < len; i++) {
            char c = sql.charAt(i);
            if (!inSingleQuote && c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                // Skip -- single-line comment
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '\'') {
                cur.append(c);
                if (inSingleQuote && i + 1 < len && sql.charAt(i + 1) == '\'') {
                    cur.append('\'');
                    i++;
                } else {
                    inSingleQuote = !inSingleQuote;
                }
                continue;
            }
            if (!inSingleQuote && c == ';') {
                String s = cur.toString().trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) {
            out.add(tail);
        }
        return out;
    }

    private static void printUsage() {
        System.out.println("VBear Moodle 4.x / 5.x Exam Exporter & SQL Importer v" + VERSION);
        System.out.println("Bundled JDBC drivers: MariaDB/MySQL, PostgreSQL, H2");
        System.out.println();
        System.out.println("Export from Moodle:");
        System.out.println("  java -jar moodle-exporter.jar --db-type <mariadb|mysql|postgres> --host <host> --port <port> --db <database> --user <user> --password <pass> [options]");
        System.out.println();
        System.out.println("Import SQL into VBear (H2 / PostgreSQL / MariaDB):");
        System.out.println("  java -jar moodle-exporter.jar --import-sql <file.sql> --db-type h2 --h2-path <path/to/docs> --user sa");
        System.out.println("  java -jar moodle-exporter.jar --import-sql <file.sql> --db-type postgres --host <host> --port 5432 --db <db> --user <user> --password <pass>");
        System.out.println();
        System.out.println("Options:");
        System.out.println("  --db-type <type>         Database type: mariadb (default), mysql, postgres, h2");
        System.out.println("  --host <host>            Database host (default: 127.0.0.1)");
        System.out.println("  --port <port>            Database port (default: 3306 for MariaDB/MySQL, 5432 for PostgreSQL)");
        System.out.println("  --db <name>              Database name (e.g. bitnami_moodle, docs)");
        System.out.println("  --h2-path <path>         H2 database file path without .mv.db (e.g. ./data/db/docs)");
        System.out.println("  --user <user>            Database username (default: sa for H2 import)");
        System.out.println("  --password <pass>        Database password (or set env MOODLE_DB_PASSWORD / DB_PASSWORD)");
        System.out.println("  --jdbc-url <url>         Optional full JDBC URL override");
        System.out.println("  --prefix <prefix>        Moodle table prefix (default: auto-detect, typically mdl_)");
        System.out.println("  --out <dir>              Export output directory (default: ./moodle-export)");
        System.out.println("  --allowed-group <names>  Optional VBear group name(s), comma-separated or repeated (overrides on --import-sql)");
        System.out.println("  --import-sql <file>      Execute a SQL script against the target database instead of exporting");
        System.out.println("  --dry-run                Connect and report counts without writing output files");
        System.out.println("  -h, --help               Show this help message");
    }

    private static String detectTablePrefix(Connection conn) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        try (ResultSet rs = meta.getTables(conn.getCatalog(), null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                if (name != null) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (lower.endsWith("quiz_attempts")) {
                        return name.substring(0, name.length() - "quiz_attempts".length());
                    }
                }
            }
        }
        return "mdl_";
    }

    private static boolean tableExists(Connection conn, String tableName) {
        try {
            DatabaseMetaData meta = conn.getMetaData();
            for (String candidate : new String[]{tableName, tableName.toUpperCase(Locale.ROOT), tableName.toLowerCase(Locale.ROOT)}) {
                try (ResultSet rs = meta.getTables(conn.getCatalog(), null, candidate, new String[]{"TABLE"})) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
        } catch (SQLException ignored) {
        }
        return false;
    }

    private static String querySingleString(Connection conn, String sql, String fallback) {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            if (rs.next() && rs.getString(1) != null) {
                return rs.getString(1);
            }
        } catch (SQLException ignored) {
        }
        return fallback;
    }

    private static int querySingleInt(Connection conn, String sql) {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (SQLException ignored) {
        }
        return 0;
    }

    private static void parseQuizMeta(QuizRow q) {
        String rawName = q.name;
        if (rawName.contains("(停用)") || rawName.contains("（停用）")
                || rawName.contains("(舊)") || rawName.contains("（舊）")
                || rawName.contains("停用")) {
            q.disabled = true;
            q.disableReason = "explicit_label";
        }

        String cleanedName = rawName
                .replace("(停用)", "").replace("（停用）", "")
                .replace("(舊)", "").replace("（舊）", "")
                .trim();

        Matcher revM = REV_PATTERN.matcher(cleanedName);
        if (revM.matches()) {
            String code = revM.group(1).replaceAll("[_\\s]+$", "").trim();
            String verDigits = revM.group(2);
            q.examCode = code;
            q.examVersion = "Rev." + verDigits;
            q.versionNum = Double.parseDouble(verDigits);
            q.title = cleanedName;
            return;
        }

        boolean isGeneric = GENERIC_QUIZ_PATTERN.matcher(cleanedName).matches();
        Matcher verM = VERSION_TAG_PATTERN.matcher(cleanedName);
        String verStr = "v1.0";
        double verNum = 1.0;
        if (verM.find()) {
            verStr = "v" + verM.group(1);
            verNum = Double.parseDouble(verM.group(1));
        }

        if (isGeneric) {
            q.title = q.courseName;
            q.examCode = "MOODLE-C" + q.courseId;
            q.examVersion = verStr;
            q.versionNum = verNum;
        } else {
            q.title = cleanedName.isEmpty() ? q.courseName : cleanedName;
            q.examCode = "MOODLE-Q" + q.id;
            q.examVersion = verStr;
            q.versionNum = verNum;
        }
    }

    private static String buildGiftAndModel(QuizRow quiz, List<String> warnings) {
        StringBuilder sb = new StringBuilder();
        sb.append("// Moodle Quiz ID: ").append(quiz.id).append(" | ").append(quiz.courseName).append(" | ").append(quiz.name).append("\n\n");
        quiz.exportQuestions.clear();

        int idx = 0;
        for (QuestionRow qr : quiz.questions) {
            idx++;
            String prompt = qr.prompt.isEmpty() ? (qr.title.isEmpty() ? "Question " + idx : qr.title) : qr.prompt;
            String qId = "q" + idx;
            String qTitle = "Q" + idx;

            ExportQuestion eq = new ExportQuestion();
            eq.id = qId;
            eq.title = qTitle;
            eq.prompt = prompt;
            eq.slot = qr.slot;
            eq.moodleQuestionId = qr.questionId;

            sb.append("::").append(qTitle).append(":: ").append(escapeGift(prompt)).append(" ");

            if ("truefalse".equalsIgnoreCase(qr.qtype)) {
                boolean ansTrue = true;
                for (AnswerRow ar : qr.answers) {
                    if (ar.fraction >= 0.5) {
                        if (qr.trueAnswerId > 0) {
                            ansTrue = (ar.id == qr.trueAnswerId);
                        } else {
                            String t = ar.text.trim();
                            ansTrue = t.equalsIgnoreCase("true") || t.equals("是") || t.equals("對") || t.equals("正確");
                        }
                        break;
                    }
                }
                eq.type = "TRUE_FALSE";
                eq.correctBoolean = ansTrue;
                sb.append(ansTrue ? "{TRUE}" : "{FALSE}").append("\n\n");
            } else if ("shortanswer".equalsIgnoreCase(qr.qtype)) {
                if (qr.answers.size() == 1) {
                    String a = qr.answers.get(0).text.trim();
                    if (a.equalsIgnoreCase("X") || a.equalsIgnoreCase("false") || a.equals("錯") || a.equals("否")) {
                        eq.type = "TRUE_FALSE";
                        eq.correctBoolean = false;
                        sb.append("{FALSE}\n\n");
                        warnings.add("Converted shortanswer->TRUE_FALSE(FALSE): quiz=" + quiz.id + " qid=" + qr.questionId);
                    } else if (a.equalsIgnoreCase("O") || a.equalsIgnoreCase("true") || a.equals("對") || a.equals("是")) {
                        eq.type = "TRUE_FALSE";
                        eq.correctBoolean = true;
                        sb.append("{TRUE}\n\n");
                        warnings.add("Converted shortanswer->TRUE_FALSE(TRUE): quiz=" + quiz.id + " qid=" + qr.questionId);
                    } else {
                        eq.type = "SINGLE_CHOICE";
                        addChoice(eq, "c1", a.isEmpty() ? "(blank)" : a, 100.0, qr.answers.get(0).id);
                        addChoice(eq, "c2", "以上皆非", 0.0, 0);
                        sb.append("{\n  =").append(escapeGift(eq.choices.get(0).text)).append("\n  ~以上皆非\n}\n\n");
                        warnings.add("Converted 1-answer shortanswer->SINGLE_CHOICE: quiz=" + quiz.id + " qid=" + qr.questionId);
                    }
                } else {
                    eq.type = "MULTIPLE_CHOICE";
                    int n = Math.max(1, qr.answers.size());
                    double pct = Math.round((100.0 / n) * 100.0) / 100.0;
                    sb.append("{\n");
                    int cIdx = 0;
                    for (AnswerRow ar : qr.answers) {
                        cIdx++;
                        String text = ar.text.isEmpty() ? "(blank)" : ar.text;
                        addChoice(eq, "c" + cIdx, text, pct, ar.id);
                        sb.append("  ~%").append(formatPct(pct)).append("%").append(escapeGift(text)).append("\n");
                    }
                    cIdx++;
                    addChoice(eq, "c" + cIdx, "以上皆非", -100.0, 0);
                    sb.append("  ~%-100%以上皆非\n}\n\n");
                    warnings.add("Converted multi-answer shortanswer->MULTIPLE_CHOICE: quiz=" + quiz.id + " qid=" + qr.questionId);
                }
            } else {
                long positiveCount = qr.answers.stream().filter(a -> a.fraction > 0.0001).count();
                boolean isMulti = !qr.singleChoice || positiveCount > 1;
                sb.append("{\n");
                int cIdx = 0;
                if (!isMulti) {
                    eq.type = "SINGLE_CHOICE";
                    AnswerRow best = null;
                    for (AnswerRow ar : qr.answers) {
                        if (best == null || ar.fraction > best.fraction) {
                            best = ar;
                        }
                    }
                    for (AnswerRow ar : qr.answers) {
                        cIdx++;
                        String text = ar.text.isEmpty() ? "(blank)" : ar.text;
                        boolean isBest = (ar == best);
                        addChoice(eq, "c" + cIdx, text, isBest ? 100.0 : 0.0, ar.id);
                        sb.append(isBest ? "  =" : "  ~").append(escapeGift(text)).append("\n");
                    }
                } else {
                    eq.type = "MULTIPLE_CHOICE";
                    for (AnswerRow ar : qr.answers) {
                        cIdx++;
                        String text = ar.text.isEmpty() ? "(blank)" : ar.text;
                        double pct = Math.round(ar.fraction * 10000.0) / 100.0;
                        double effectivePct = pct != 0.0 ? pct : -50.0;
                        addChoice(eq, "c" + cIdx, text, effectivePct, ar.id);
                        sb.append("  ~%").append(formatPct(effectivePct)).append("%").append(escapeGift(text)).append("\n");
                    }
                }
                sb.append("}\n\n");
            }
            quiz.exportQuestions.add(eq);
        }
        return sb.toString();
    }

    private static void addChoice(ExportQuestion eq, String id, String text, double weight, int moodleAnswerId) {
        ExportChoice c = new ExportChoice();
        c.id = id;
        c.text = text;
        c.weight = weight;
        c.moodleAnswerId = moodleAnswerId;
        eq.choices.add(c);
    }

    private static void writeSqlScript(Path path, List<QuizRow> quizzes, List<AttemptRow> attempts,
                                       Map<Integer, QuizRow> quizMap, String moodleRelease,
                                       List<String> allowedGroups, boolean isPostgres) throws IOException {
        long now = System.currentTimeMillis();
        boolean hasAllowedGroup = allowedGroups != null && !allowedGroups.isEmpty();
        String grpLookup = "";
        if (hasAllowedGroup) {
            StringBuilder inList = new StringBuilder();
            for (int i = 0; i < allowedGroups.size(); i++) {
                if (i > 0) inList.append(", ");
                inList.append("LOWER('").append(sqlEsc(allowedGroups.get(i))).append("')");
            }
            String aggExpr = isPostgres
                    ? "STRING_AGG('\"' || GRP_ID_C || '\"', ',')"
                    : "LISTAGG('\"' || GRP_ID_C || '\"', ',')";
            grpLookup = "COALESCE((SELECT " + aggExpr + " FROM T_GROUP WHERE LOWER(GRP_NAME_C) IN (" + inList + ") AND GRP_DELETEDATE_D IS NULL), '')";
        }

        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            pw.println("-- =============================================================================");
            pw.println("-- VBear Online Exam Import Script (" + (isPostgres ? "PostgreSQL" : "H2") + ")");
            pw.println("-- Source: Moodle " + moodleRelease);
            pw.println("-- Quizzes: " + quizzes.size() + " | Last Attempts: " + attempts.size());
            pw.println("-- Idempotent: only replaces keys starting with 'moodle-quiz-'");
            pw.println("-- =============================================================================");
            pw.println();
            pw.println(isPostgres ? "BEGIN;" : "SET AUTOCOMMIT FALSE;");
            pw.println();
            pw.println("-- 1. Remove previous Moodle import rows (safe: does not touch non-Moodle exams)");
            pw.println("DELETE FROM T_PLUGIN_DATA WHERE PLD_IDPLUGIN_C = 'online-exam' AND PLD_KEY_C LIKE 'moodle-quiz-%';");
            pw.println();
            pw.println("-- 2. Insert Quizzes (exams collection)");

            for (QuizRow q : quizzes) {
                String pldId = UUID.nameUUIDFromBytes(("moodle-exam:" + q.examId).getBytes(StandardCharsets.UTF_8)).toString();
                String examJson = buildExamJson(q, now, hasAllowedGroup);

                String valExpr;
                if (hasAllowedGroup) {
                    valExpr = "REPLACE('" + sqlEsc(examJson) + "', '__ALLOWED_GROUP_JSON__', " + grpLookup + ")";
                } else {
                    valExpr = "'" + sqlEsc(examJson) + "'";
                }

                pw.printf("INSERT INTO T_PLUGIN_DATA (PLD_ID_C, PLD_IDPLUGIN_C, PLD_COLLECTION_C, PLD_KEY_C, PLD_IDUSER_C, PLD_VALUE_C, PLD_CREATEDATE_D, PLD_UPDATEDATE_D) VALUES ('%s', 'online-exam', 'exams', '%s', 'admin', %s, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);%n",
                        pldId, sqlEsc(q.examId), valExpr);
            }

            pw.println();
            pw.println("-- 3. Insert Last Attempts (attempts collection)");
            pw.println("--    Resolves T_USER.USE_ID_C by username; falls back to 'moodle-user:<username>' for accounts not created yet.");
            pw.println("--    VBear Online Exam automatically claims 'moodle-user:<username>' records when the user logs in.");

            for (AttemptRow a : attempts) {
                QuizRow q = quizMap.get(a.quizId);
                String pldId = UUID.nameUUIDFromBytes(("moodle-attempt:" + q.examId + ":" + a.username.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8)).toString();
                long submittedAt = a.finishedAtMs > 0 ? a.finishedAtMs : now;
                String attemptJson = buildAttemptJson(q, a, submittedAt);

                String fallbackUid = buildPendingUserId(a.username);
                String userLookup = "COALESCE((SELECT USE_ID_C FROM T_USER WHERE LOWER(USE_USERNAME_C) = LOWER('" + sqlEsc(a.username) + "') AND USE_DELETEDATE_D IS NULL LIMIT 1), '" + sqlEsc(fallbackUid) + "')";
                String valExpr = "REPLACE('" + sqlEsc(attemptJson) + "', '__USER_ID__', " + userLookup + ")";
                String keyExpr = "'" + sqlEsc(q.examId) + ":' || " + userLookup;

                pw.printf("INSERT INTO T_PLUGIN_DATA (PLD_ID_C, PLD_IDPLUGIN_C, PLD_COLLECTION_C, PLD_KEY_C, PLD_IDUSER_C, PLD_VALUE_C, PLD_CREATEDATE_D, PLD_UPDATEDATE_D) VALUES ('%s', 'online-exam', 'attempts', %s, %s, %s, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);%n",
                        pldId, keyExpr, userLookup, valExpr);
            }

            pw.println();
            pw.println("COMMIT;");
        }
    }

    private static String buildExamJson(QuizRow q, long now, boolean hasAllowedGroup) {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        appendJsonStr(sb, "id", q.examId); sb.append(",");
        appendJsonStr(sb, "title", q.title); sb.append(",");
        appendJsonStr(sb, "exam_code", q.examCode); sb.append(",");
        appendJsonStr(sb, "exam_version", q.examVersion); sb.append(",");
        appendJsonStr(sb, "owner_user_id", "admin"); sb.append(",");
        appendJsonStr(sb, "owner_username", "admin"); sb.append(",");
        appendJsonStr(sb, "owner_display_name", "admin"); sb.append(",");
        appendJsonStr(sb, "owner_group_id", ""); sb.append(",");
        appendJsonStr(sb, "owner_group_name", ""); sb.append(",");
        appendJsonStr(sb, "owner_label", "admin (admin)"); sb.append(",");
        sb.append("\"allowed_users\":[],");
        sb.append("\"allowed_groups\":[").append(hasAllowedGroup ? "__ALLOWED_GROUP_JSON__" : "").append("],");
        sb.append("\"reference_document_ids\":[],");
        sb.append("\"retake_allowed\":false,");
        sb.append("\"enabled\":").append(!q.disabled).append(",");
        appendJsonStr(sb, "status", q.disabled ? "disabled" : "enabled"); sb.append(",");
        sb.append("\"total_score\":").append(Math.round(q.maxGrade * 100.0) / 100.0).append(",");
        sb.append("\"question_count\":").append(q.exportQuestions.size()).append(",");
        sb.append("\"updated_at\":").append(now).append(",");
        sb.append("\"questions\":[");
        for (int i = 0; i < q.exportQuestions.size(); i++) {
            if (i > 0) sb.append(",");
            ExportQuestion eq = q.exportQuestions.get(i);
            sb.append("{");
            appendJsonStr(sb, "id", eq.id); sb.append(",");
            appendJsonStr(sb, "title", eq.title); sb.append(",");
            appendJsonStr(sb, "type", eq.type); sb.append(",");
            appendJsonStr(sb, "prompt", eq.prompt); sb.append(",");
            if ("TRUE_FALSE".equals(eq.type)) {
                sb.append("\"correct_boolean\":").append(Boolean.TRUE.equals(eq.correctBoolean));
            } else {
                sb.append("\"choices\":[");
                for (int c = 0; c < eq.choices.size(); c++) {
                    if (c > 0) sb.append(",");
                    ExportChoice ch = eq.choices.get(c);
                    sb.append("{");
                    appendJsonStr(sb, "id", ch.id); sb.append(",");
                    appendJsonStr(sb, "text", ch.text); sb.append(",");
                    sb.append("\"weight\":").append(ch.weight);
                    sb.append("}");
                }
                sb.append("]");
            }
            sb.append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String buildAttemptJson(QuizRow q, AttemptRow a, long submittedAt) {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        appendJsonStr(sb, "exam_id", q.examId); sb.append(",");
        appendJsonStr(sb, "exam_title", q.title); sb.append(",");
        appendJsonStr(sb, "exam_code", q.examCode); sb.append(",");
        appendJsonStr(sb, "exam_version", q.examVersion); sb.append(",");
        appendJsonStr(sb, "owner_user_id", "admin"); sb.append(",");
        appendJsonStr(sb, "owner_group_id", ""); sb.append(",");
        appendJsonStr(sb, "owner_label", "admin (admin)"); sb.append(",");
        appendJsonStr(sb, "user_id", "__USER_ID__"); sb.append(",");
        appendJsonStr(sb, "username", a.username); sb.append(",");
        appendJsonStr(sb, "display_name", a.fullName); sb.append(",");
        appendJsonStr(sb, "email", a.email); sb.append(",");
        sb.append("\"score\":").append(a.finalScore).append(",");
        sb.append("\"max_score\":").append(Math.round(a.quizMaxGrade * 100.0) / 100.0).append(",");
        sb.append("\"submitted_at\":").append(submittedAt).append(",");
        sb.append("\"moodle_attempt_no\":").append(a.lastAttemptNo).append(",");

        // Per-question answers & results
        StringBuilder answersSb = new StringBuilder("{");
        StringBuilder resultsSb = new StringBuilder("{");
        boolean firstAns = true;
        boolean firstRes = true;
        double perQPoints = q.exportQuestions.isEmpty() ? 0.0 : (a.quizMaxGrade / q.exportQuestions.size());

        for (ExportQuestion eq : q.exportQuestions) {
            QuestionAttemptDetail d = a.detailsBySlot.get(eq.slot);
            if (d == null) {
                d = a.detailsByQuestionId.get(eq.moodleQuestionId);
            }
            if (d == null) continue;

            // Resolve selected answer(s)
            if ("TRUE_FALSE".equals(eq.type)) {
                Boolean tf = resolveTrueFalseAnswer(d);
                if (tf != null) {
                    if (!firstAns) answersSb.append(",");
                    firstAns = false;
                    appendJsonStr(answersSb, eq.id, tf.toString());
                }
            } else if ("SINGLE_CHOICE".equals(eq.type)) {
                String choiceId = resolveSingleChoiceAnswer(eq, d);
                if (choiceId != null && !choiceId.isEmpty()) {
                    if (!firstAns) answersSb.append(",");
                    firstAns = false;
                    appendJsonStr(answersSb, eq.id, choiceId);
                }
            } else if ("MULTIPLE_CHOICE".equals(eq.type)) {
                List<String> choiceIds = resolveMultipleChoiceAnswers(eq, d);
                if (!choiceIds.isEmpty()) {
                    if (!firstAns) answersSb.append(",");
                    firstAns = false;
                    answersSb.append("\"").append(jsonEsc(eq.id)).append("\":[");
                    for (int k = 0; k < choiceIds.size(); k++) {
                        if (k > 0) answersSb.append(",");
                        answersSb.append("\"").append(jsonEsc(choiceIds.get(k))).append("\"");
                    }
                    answersSb.append("]");
                }
            }

            // Resolve correctness & earned points
            double frac = d.fraction != null ? d.fraction : ("gradedright".equalsIgnoreCase(d.state) ? 1.0 : 0.0);
            boolean isCorrect = "gradedright".equalsIgnoreCase(d.state) || frac >= 0.999;
            double earned = Math.round(Math.max(0.0, frac) * perQPoints * 100.0) / 100.0;
            if (!firstRes) resultsSb.append(",");
            firstRes = false;
            resultsSb.append("\"").append(jsonEsc(eq.id)).append("\":{\"correct\":").append(isCorrect)
                    .append(",\"earned\":").append(earned).append("}");
        }
        answersSb.append("}");
        resultsSb.append("}");

        sb.append("\"answers\":").append(answersSb).append(",");
        sb.append("\"results\":").append(resultsSb).append(",");
        sb.append("\"questions_snapshot\":[");
        for (int i = 0; i < q.exportQuestions.size(); i++) {
            if (i > 0) sb.append(",");
            ExportQuestion eq = q.exportQuestions.get(i);
            sb.append("{");
            appendJsonStr(sb, "id", eq.id); sb.append(",");
            appendJsonStr(sb, "title", eq.title); sb.append(",");
            appendJsonStr(sb, "type", eq.type); sb.append(",");
            appendJsonStr(sb, "prompt", eq.prompt);
            if (!"TRUE_FALSE".equals(eq.type)) {
                sb.append(",\"choices\":[");
                for (int c = 0; c < eq.choices.size(); c++) {
                    if (c > 0) sb.append(",");
                    ExportChoice ch = eq.choices.get(c);
                    sb.append("{");
                    appendJsonStr(sb, "id", ch.id); sb.append(",");
                    appendJsonStr(sb, "text", ch.text);
                    sb.append("}");
                }
                sb.append("]");
            }
            sb.append("}");
        }
        sb.append("]");
        sb.append("}");
        return sb.toString();
    }

    private static Boolean resolveTrueFalseAnswer(QuestionAttemptDetail d) {
        if (d.answerValue != null && !d.answerValue.isEmpty()) {
            String v = d.answerValue.trim().toLowerCase(Locale.ROOT);
            if ("1".equals(v) || "true".equals(v) || "o".equals(v) || "是".equals(v) || "對".equals(v) || "正確".equals(v)) {
                return Boolean.TRUE;
            }
            if ("0".equals(v) || "false".equals(v) || "x".equals(v) || "否".equals(v) || "錯".equals(v) || "錯誤".equals(v)) {
                return Boolean.FALSE;
            }
        }
        if (d.responseSummary != null && !d.responseSummary.isEmpty()) {
            String s = d.responseSummary.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(s) || "o".equals(s) || "是".equals(s) || "對".equals(s) || "正確".equals(s)) {
                return Boolean.TRUE;
            }
            if ("false".equals(s) || "x".equals(s) || "否".equals(s) || "錯".equals(s) || "錯誤".equals(s)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static String resolveSingleChoiceAnswer(ExportQuestion eq, QuestionAttemptDetail d) {
        if (d.answerValue != null && !d.answerValue.isEmpty() && !d.orderAnswerIds.isEmpty()) {
            try {
                int idx = Integer.parseInt(d.answerValue.trim());
                if (idx >= 0 && idx < d.orderAnswerIds.size()) {
                    int moodleAnsId = d.orderAnswerIds.get(idx);
                    for (ExportChoice ch : eq.choices) {
                        if (ch.moodleAnswerId == moodleAnsId) {
                            return ch.id;
                        }
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        String summary = cleanText(d.responseSummary);
        if (!summary.isEmpty()) {
            for (ExportChoice ch : eq.choices) {
                if (summary.equalsIgnoreCase(cleanText(ch.text))) {
                    return ch.id;
                }
            }
        }
        return "";
    }

    private static List<String> resolveMultipleChoiceAnswers(ExportQuestion eq, QuestionAttemptDetail d) {
        List<String> selected = new ArrayList<>();
        if (!d.multiChoiceSelected.isEmpty() && !d.orderAnswerIds.isEmpty()) {
            for (Map.Entry<Integer, Boolean> e : d.multiChoiceSelected.entrySet()) {
                if (!Boolean.TRUE.equals(e.getValue())) continue;
                int idx = e.getKey();
                if (idx >= 0 && idx < d.orderAnswerIds.size()) {
                    int moodleAnsId = d.orderAnswerIds.get(idx);
                    for (ExportChoice ch : eq.choices) {
                        if (ch.moodleAnswerId == moodleAnsId && !selected.contains(ch.id)) {
                            selected.add(ch.id);
                            break;
                        }
                    }
                }
            }
            if (!selected.isEmpty()) return selected;
        }
        String summary = cleanText(d.responseSummary);
        if (!summary.isEmpty()) {
            for (String part : summary.split(";")) {
                String norm = cleanText(part);
                if (norm.isEmpty()) continue;
                for (ExportChoice ch : eq.choices) {
                    if (norm.equalsIgnoreCase(cleanText(ch.text)) && !selected.contains(ch.id)) {
                        selected.add(ch.id);
                        break;
                    }
                }
            }
        }
        return selected;
    }

    private static String buildPendingUserId(String username) {
        String normalized = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        String direct = "moodle-user:" + normalized;
        if (direct.length() <= 36) {
            return direct;
        }
        return "mu:" + md5Hex(normalized);
    }

    private static String md5Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }

    private static void appendJsonStr(StringBuilder sb, String key, String val) {
        sb.append("\"").append(jsonEsc(key)).append("\":\"").append(jsonEsc(val == null ? "" : val)).append("\"");
    }

    private static String jsonEsc(String s) {
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.toString();
    }

    private static void writeSyncUsersPostgres(Path path) throws IOException {
        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            pw.println("-- Optional manual sync script (PostgreSQL)");
            pw.println("-- VBear Online Exam automatically claims 'moodle-user:<username>' records on login,");
            pw.println("-- or you can run this script to batch-link all newly created accounts at once.");
            pw.println("BEGIN;");
            pw.println("UPDATE T_PLUGIN_DATA p");
            pw.println("SET PLD_KEY_C = SPLIT_PART(p.PLD_KEY_C, ':', 1) || ':' || u.USE_ID_C,");
            pw.println("    PLD_IDUSER_C = u.USE_ID_C,");
            pw.println("    PLD_VALUE_C = REPLACE(p.PLD_VALUE_C, '\"user_id\":\"' || p.PLD_IDUSER_C || '\"', '\"user_id\":\"' || u.USE_ID_C || '\"'),");
            pw.println("    PLD_UPDATEDATE_D = CURRENT_TIMESTAMP");
            pw.println("FROM T_USER u");
            pw.println("WHERE p.PLD_IDPLUGIN_C = 'online-exam'");
            pw.println("  AND p.PLD_COLLECTION_C = 'attempts'");
            pw.println("  AND p.PLD_IDUSER_C LIKE 'moodle-user:%'");
            pw.println("  AND u.USE_DELETEDATE_D IS NULL");
            pw.println("  AND LOWER(u.USE_USERNAME_C) = LOWER(SUBSTRING(p.PLD_IDUSER_C FROM 13))");
            pw.println("  AND NOT EXISTS (");
            pw.println("    SELECT 1 FROM T_PLUGIN_DATA p2");
            pw.println("    WHERE p2.PLD_IDPLUGIN_C = 'online-exam'");
            pw.println("      AND p2.PLD_COLLECTION_C = 'attempts'");
            pw.println("      AND p2.PLD_KEY_C = SPLIT_PART(p.PLD_KEY_C, ':', 1) || ':' || u.USE_ID_C");
            pw.println("  );");
            pw.println("COMMIT;");
        }
    }

    private static void writeSyncUsersH2(Path path) throws IOException {
        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            pw.println("-- Optional manual sync script (H2)");
            pw.println("-- VBear Online Exam automatically claims 'moodle-user:<username>' records on login,");
            pw.println("-- or you can run this script to batch-link all newly created accounts at once.");
            pw.println("UPDATE T_PLUGIN_DATA p");
            pw.println("SET PLD_KEY_C = SUBSTRING(p.PLD_KEY_C, 1, POSITION(':' IN p.PLD_KEY_C)) || (SELECT u.USE_ID_C FROM T_USER u WHERE LOWER(u.USE_USERNAME_C) = LOWER(SUBSTRING(p.PLD_IDUSER_C, 13)) AND u.USE_DELETEDATE_D IS NULL LIMIT 1),");
            pw.println("    PLD_VALUE_C = REPLACE(p.PLD_VALUE_C, '\"user_id\":\"' || p.PLD_IDUSER_C || '\"', '\"user_id\":\"' || (SELECT u.USE_ID_C FROM T_USER u WHERE LOWER(u.USE_USERNAME_C) = LOWER(SUBSTRING(p.PLD_IDUSER_C, 13)) AND u.USE_DELETEDATE_D IS NULL LIMIT 1) || '\"'),");
            pw.println("    PLD_IDUSER_C = (SELECT u.USE_ID_C FROM T_USER u WHERE LOWER(u.USE_USERNAME_C) = LOWER(SUBSTRING(p.PLD_IDUSER_C, 13)) AND u.USE_DELETEDATE_D IS NULL LIMIT 1),");
            pw.println("    PLD_UPDATEDATE_D = CURRENT_TIMESTAMP");
            pw.println("WHERE p.PLD_IDPLUGIN_C = 'online-exam'");
            pw.println("  AND p.PLD_COLLECTION_C = 'attempts'");
            pw.println("  AND p.PLD_IDUSER_C LIKE 'moodle-user:%'");
            pw.println("  AND EXISTS (SELECT 1 FROM T_USER u WHERE LOWER(u.USE_USERNAME_C) = LOWER(SUBSTRING(p.PLD_IDUSER_C, 13)) AND u.USE_DELETEDATE_D IS NULL)");
            pw.println("  AND NOT EXISTS (");
            pw.println("    SELECT 1 FROM T_PLUGIN_DATA p2");
            pw.println("    WHERE p2.PLD_IDPLUGIN_C = 'online-exam'");
            pw.println("      AND p2.PLD_COLLECTION_C = 'attempts'");
            pw.println("      AND p2.PLD_KEY_C = SUBSTRING(p.PLD_KEY_C, 1, POSITION(':' IN p.PLD_KEY_C)) || (SELECT u.USE_ID_C FROM T_USER u WHERE LOWER(u.USE_USERNAME_C) = LOWER(SUBSTRING(p.PLD_IDUSER_C, 13)) AND u.USE_DELETEDATE_D IS NULL LIMIT 1)");
            pw.println("  );");
            pw.println("COMMIT;");
        }
    }

    private static String htmlToPlainText(String html) {
        if (html == null) return "";
        String s = html
                .replaceAll("(?i)<br\\s*/?>", " ")
                .replaceAll("(?i)</(p|div|li|tr|h[1-6])>", " ")
                .replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#039;", "'")
                .replace("&apos;", "'");
        Matcher m = Pattern.compile("&#(\\d+);").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            try {
                int cp = Integer.parseInt(m.group(1));
                m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
            } catch (Exception e) {
                m.appendReplacement(sb, "");
            }
        }
        m.appendTail(sb);
        return sb.toString().replaceAll("[\\r\\n\\t]+", " ").replaceAll(" {2,}", " ").trim();
    }

    private static String cleanText(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n\\t]+", " ").replaceAll(" {2,}", " ").trim();
    }

    private static String escapeGift(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("~", "\\~")
                .replace("=", "\\=")
                .replace("#", "\\#")
                .replace("{", "\\{")
                .replace("}", "\\}")
                .replace(":", "\\:");
    }

    private static String formatPct(double pct) {
        if (Math.abs(pct - Math.rint(pct)) < 0.005) {
            return String.valueOf((long) Math.rint(pct));
        }
        return String.format(Locale.ROOT, "%.2f", pct);
    }

    private static String sanitizeFileName(String s) {
        String out = s.replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fff]", "_");
        return out.length() > 60 ? out.substring(0, 60) : out;
    }

    private static String sqlEsc(String s) {
        return s.replace("'", "''");
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static PrintWriter utf8BomWriter(Path p) throws IOException {
        OutputStream os = Files.newOutputStream(p);
        os.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
        return new PrintWriter(new OutputStreamWriter(os, StandardCharsets.UTF_8));
    }
}
