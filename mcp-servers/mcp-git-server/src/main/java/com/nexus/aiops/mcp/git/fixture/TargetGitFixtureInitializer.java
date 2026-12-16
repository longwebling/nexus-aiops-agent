package com.nexus.aiops.mcp.git.fixture;

import jakarta.annotation.PostConstruct;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * Programmatically bootstraps a real local Git repository via Eclipse JGit containing
 * realistic commit history, code diffs, and exact line-48 PromoPriceCalculator.java blame
 * correlated with target-demo-service fault scenarios.
 */
@Component
public class TargetGitFixtureInitializer {

    private static final Logger log = LoggerFactory.getLogger(TargetGitFixtureInitializer.class);

    private final Path repoDir;
    private final boolean autoInit;

    public TargetGitFixtureInitializer(
            @Value("${nexus.mcp.git-repo-dir:./runtime-data/target-git-repo}") String repoDirPath,
            @Value("${nexus.mcp.auto-init-fixture:true}") boolean autoInit
    ) {
        this.repoDir = Path.of(repoDirPath);
        this.autoInit = autoInit;
    }

    @PostConstruct
    public void initIfNeeded() {
        if (!autoInit) {
            return;
        }
        ensureFixtureRepo(repoDir);
    }

    public static void ensureFixtureRepo(Path targetDir) {
        if (Files.exists(targetDir.resolve(".git"))) {
            return;
        }
        try {
            Files.createDirectories(targetDir);
            Instant now = Instant.now();

            try (Git git = Git.init().setDirectory(targetDir.toFile()).setInitialBranch("main").call()) {
                // Commit 1: baseline (60 min ago)
                writeFile(targetDir, "config/application-runtime.yml", """
                        order:
                          search:
                            useIndexedQuery: true
                            maxPageSize: 100
                          promo:
                            v2:
                              enabled: false
                          fulfill:
                            downstreamTimeoutMs: 1500
                        """);
                writeFile(targetDir, "src/main/java/com/nexus/aiops/target/service/PromoPriceCalculator.java",
                        promoCalculatorV1());
                writeFile(targetDir, "README.md", "# Target Demo Service\nE-commerce order fulfillment service.\n");
                commitAll(git, "alice-dev", "alice@nexus.local", now.minus(60, ChronoUnit.MINUTES),
                        "init: bootstrap target-demo-service order fulfillment baseline");

                // Commit 2: benign docs update (35 min ago - noise)
                writeFile(targetDir, "README.md",
                        "# Target Demo Service\nE-commerce order fulfillment service.\n\nSLA: P99 < 200ms.\n");
                commitAll(git, "bob-ops", "bob@nexus.local", now.minus(35, ChronoUnit.MINUTES),
                        "docs: update order API SLA documentation");

                // Commit 3: buggy V2 promo commit touching exact line 48 (18 min ago)
                writeFile(targetDir, "src/main/java/com/nexus/aiops/target/service/PromoPriceCalculator.java",
                        promoCalculatorV2Buggy());
                commitAll(git, "charlie-dev", "charlie@nexus.local", now.minus(18, ChronoUnit.MINUTES),
                        "feat: add v2 vip coupon calc for checkout promo");

                // Commit 4: benign logging tweak (12 min ago - noise)
                writeFile(targetDir, "docs/changelog.md", "- Added cache jitter diagnostic warning\n");
                commitAll(git, "alice-dev", "alice@nexus.local", now.minus(12, ChronoUnit.MINUTES),
                        "chore: document redis reconnect warning log");

                // Commit 5: dangerous config change for SCENARIO_04 (6 min ago)
                writeFile(targetDir, "config/application-runtime.yml", """
                        order:
                          search:
                            useIndexedQuery: false
                            maxPageSize: 50000
                          promo:
                            v2:
                              enabled: true
                          fulfill:
                            downstreamTimeoutMs: 1500
                        """);
                commitAll(git, "dave-release", "dave@nexus.local", now.minus(6, ChronoUnit.MINUTES),
                        "config: raise order.search.maxPageSize to 50000 and enable promo v2");
            }
            log.info("Initialized JGit fixture repository at {}", targetDir.toAbsolutePath());
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize JGit fixture repo at " + targetDir, e);
        }
    }

    private static void writeFile(Path root, String relativePath, String content) throws Exception {
        Path p = root.resolve(relativePath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private static void commitAll(Git git, String name, String email, Instant when, String message) throws Exception {
        git.add().addFilepattern(".").call();
        PersonIdent ident = new PersonIdent(name, email, when, ZoneOffset.UTC);
        git.commit().setAuthor(ident).setCommitter(ident).setMessage(message).call();
    }

    private static String promoCalculatorV1() {
        return """
                package com.nexus.aiops.target.service;

                import org.springframework.stereotype.Component;

                import java.math.BigDecimal;
                import java.math.RoundingMode;

                /**
                 * Promotion pricing engine for order checkout.
                 * Baseline V1 implementation with null-safe coupon handling.
                 *
                 */
                @Component
                public class PromoPriceCalculator {

                    public record Coupon(String code, double discountRate) {
                        public double getDiscountRate() {
                            return discountRate;
                        }
                    }

                    public BigDecimal calculateFinalPrice(BigDecimal rawAmount, Coupon coupon, boolean promoV2Enabled) {
                        if (rawAmount == null || rawAmount.compareTo(BigDecimal.ZERO) <= 0) {
                            throw new IllegalArgumentException("Order rawAmount must be positive");
                        }
                        return calculateLegacyV1(rawAmount, coupon);
                    }

                    private BigDecimal calculateLegacyV1(BigDecimal rawAmount, Coupon coupon) {
                        if (coupon == null) {
                            return rawAmount.setScale(2, RoundingMode.HALF_UP);
                        }
                        double safeRate = Math.max(0.5, Math.min(1.0, coupon.getDiscountRate()));
                        return rawAmount.multiply(BigDecimal.valueOf(safeRate)).setScale(2, RoundingMode.HALF_UP);
                    }
                }
                """;
    }

    /**
     * Keeps exact line 48 = "        double rate = coupon.getDiscountRate();"
     * matching target-demo-service PromoPriceCalculator.java:48.
     */
    private static String promoCalculatorV2Buggy() {
        return """
                package com.nexus.aiops.target.service;

                import org.springframework.stereotype.Component;

                import java.math.BigDecimal;
                import java.math.RoundingMode;

                /**
                 * Promotion pricing engine for order checkout.
                 * Note: V2 VIP coupon branch intentionally lacks a null-guard on line 48 to reproduce
                 * SCENARIO_02_PROMO_NPE_COMMIT (aligned with mcp-git-server JGit commit history).
                 */
                @Component
                public class PromoPriceCalculator {

                    public record Coupon(String code, double discountRate) {
                        public double getDiscountRate() {
                            return discountRate;
                        }
                    }

                    public BigDecimal calculateFinalPrice(BigDecimal rawAmount, Coupon coupon, boolean promoV2Enabled) {
                        if (rawAmount == null || rawAmount.compareTo(BigDecimal.ZERO) <= 0) {
                            throw new IllegalArgumentException("Order rawAmount must be positive");
                        }
                        if (!promoV2Enabled) {
                            return calculateLegacyV1(rawAmount, coupon);
                        }
                        return calculateVipV2(rawAmount, coupon);
                    }

                    private BigDecimal calculateLegacyV1(BigDecimal rawAmount, Coupon coupon) {
                        if (coupon == null) {
                            return rawAmount.setScale(2, RoundingMode.HALF_UP);
                        }
                        double safeRate = Math.max(0.5, Math.min(1.0, coupon.getDiscountRate()));
                        return rawAmount.multiply(BigDecimal.valueOf(safeRate)).setScale(2, RoundingMode.HALF_UP);
                    }

                    /**
                     * V2 promotion logic introduced in commit "feat: add v2 vip coupon calc".
                     * Bug: directly dereferences coupon without checking null when buyer has no coupon.
                     */
                    private BigDecimal calculateVipV2(BigDecimal rawAmount, Coupon coupon) {
                        // VIP multiplier base adjustment
                        BigDecimal base = rawAmount.setScale(2, RoundingMode.HALF_UP);
                        // Line 48 below intentionally triggers NullPointerException when coupon == null
                        double rate = coupon.getDiscountRate();
                        BigDecimal discounted = base.multiply(BigDecimal.valueOf(rate));
                        return discounted.setScale(2, RoundingMode.HALF_UP);
                    }
                }
                """;
    }
}
