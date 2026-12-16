package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class DockerfileToolchainParityTest {

    private static final Pattern GRADLE_JAVA_VERSION = Pattern.compile("JavaLanguageVersion\\.of\\((\\d+)\\)");
    private static final Pattern DOCKER_JDK_STAGE = Pattern.compile("(?m)^FROM\\s+eclipse-temurin:(\\d+)[^\\s]*-jdk(?:\\S*)?\\s+AS\\s+build\\s*$");
    private static final Pattern DOCKER_JRE_STAGE = Pattern.compile("(?m)^FROM\\s+eclipse-temurin:(\\d+)[^\\s]*-jre(?:\\S*)?\\s+AS\\s+runtime\\s*$");

    @Test
    void dockerfileJdkAndJreMatchBuildGradleToolchain() throws IOException {
        String buildGradle = Files.readString(Path.of("build.gradle"));
        String dockerfile = Files.readString(Path.of("Dockerfile"));

        Matcher gradleMatcher = GRADLE_JAVA_VERSION.matcher(buildGradle);
        assertThat(gradleMatcher.find()).as("build.gradle JavaLanguageVersion").isTrue();
        String expectedJava = gradleMatcher.group(1);

        Matcher jdkMatcher = DOCKER_JDK_STAGE.matcher(dockerfile);
        assertThat(jdkMatcher.find()).as("Dockerfile build stage JDK").isTrue();
        assertThat(jdkMatcher.group(1)).as("Dockerfile JDK major version").isEqualTo(expectedJava);

        Matcher jreMatcher = DOCKER_JRE_STAGE.matcher(dockerfile);
        assertThat(jreMatcher.find()).as("Dockerfile runtime stage JRE").isTrue();
        assertThat(jreMatcher.group(1)).as("Dockerfile JRE major version").isEqualTo(expectedJava);

        assertThat(dockerfile).contains("USER 10001:10001");
    }
}
