package com.enterprise.openfinance.consentauthorization.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Layer 1 static checks (scale-testing-strategy): prevents unbounded JPA list
 * queries, N+1 EAGER collection mappings, unbounded directory walks, and stale
 * runtime/Layer-2/Layer-3 architecture documentation drift.
 */
class ScaleTestingStaticRulesTest {

    private static final Pattern UNPAGED_LIST_FINDER = Pattern.compile(
            "List<ConsentJpaEntity>\\s+findBy\\w+\\(([^)]*)\\)");

    @Test
    void jpaConsentListFindersMustAcceptPageable() throws IOException {
        Path repo = Path.of("src/main/java/com/enterprise/openfinance/consentauthorization/infrastructure/persistence/ConsentJpaRepository.java");
        String source = Files.readString(repo);
        Matcher matcher = UNPAGED_LIST_FINDER.matcher(source);
        boolean found = false;
        while (matcher.find()) {
            found = true;
            String params = matcher.group(1);
            assertThat(params)
                    .as("ConsentJpaRepository List finder (%s) must take Pageable or LIMIT", matcher.group(0))
                    .contains("Pageable");
        }
        assertThat(found).as("Expected at least one bounded List<ConsentJpaEntity> finder").isTrue();
    }

    @Test
    void consentJpaEntityEagerElementCollectionsUseBatchSize() throws IOException {
        Path entity = Path.of("src/main/java/com/enterprise/openfinance/consentauthorization/infrastructure/persistence/ConsentJpaEntity.java");
        List<String> lines = Files.readAllLines(entity);
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains("@ElementCollection(fetch = FetchType.EAGER)")) {
                int start = Math.max(0, i - 3);
                int end = Math.min(lines.size(), i + 4);
                String window = String.join("\n", lines.subList(start, end));
                assertThat(window)
                        .as("EAGER @ElementCollection around line %d must declare @BatchSize to bound N+1 queries", i + 1)
                        .contains("@BatchSize(");
            }
        }
    }

    @Test
    void noUnboundedDirectoryScansInApplicationOrRestLayers() throws IOException {
        List<Path> dirs = List.of(
                Path.of("src/main/java/com/enterprise/openfinance/consentauthorization/application"),
                Path.of("src/main/java/com/enterprise/openfinance/consentauthorization/infrastructure/rest")
        );
        for (Path dir : dirs) {
            try (Stream<Path> walk = Files.walk(dir)) {
                List<Path> javaFiles = walk.filter(p -> p.toString().endsWith(".java")).toList();
                for (Path file : javaFiles) {
                    String content = Files.readString(file);
                    assertThat(content)
                            .as("Unbounded Files.walk in %s", file)
                            .doesNotContain("Files.walk(");
                    assertThat(content)
                            .as("Unbounded Files.list in %s", file)
                            .doesNotContain("Files.list(");
                    assertThat(content)
                            .as("Unbounded File.listFiles in %s", file)
                            .doesNotContain(".listFiles(");
                }
            }
        }
    }

    @Test
    void deploymentDocMatchesDockerfileAndDocumentsScaleLayers2And3() throws IOException {
        String dockerfile = Files.readString(Path.of("Dockerfile"));
        String doc = Files.readString(Path.of("docs/architecture/DEPLOYMENT_AND_WELL_ARCHITECTED.md"));
        String appYml = Files.readString(Path.of("src/main/resources/application.yml"));

        assertThat(dockerfile).contains("eclipse-temurin:21-jre");
        assertThat(doc)
                .as("DEPLOYMENT_AND_WELL_ARCHITECTED.md must not claim stale Temurin 23")
                .doesNotContain("Temurin 23");
        assertThat(doc)
                .as("DEPLOYMENT_AND_WELL_ARCHITECTED.md must match Dockerfile Temurin 21 JRE and document Java 25 LTS target")
                .contains("Temurin 21 JRE")
                .contains("Java 25 LTS");
        assertThat(doc)
                .as("Layer 2 nightly synthetic load suite tracking card in OPF Kaneo must be linked")
                .contains("OPF-63");
        assertThat(doc)
                .as("Layer 3 kill-switch env flag and Helm rollback runbook must be documented")
                .contains("CONSENT_LIST_BOUNDED_ENABLED")
                .contains("helm rollback");
        assertThat(appYml)
                .as("application.yml must define env-driven openfinance.consent.query budget properties")
                .contains("CONSENT_LIST_BOUNDED_ENABLED")
                .contains("CONSENT_LIST_DEFAULT_LIMIT");
    }
}
