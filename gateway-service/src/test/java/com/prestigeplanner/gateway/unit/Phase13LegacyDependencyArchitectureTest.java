package com.prestigeplanner.gateway.unit;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class Phase13LegacyDependencyArchitectureTest {
    private static final List<String> ACTIVE_SERVICES = List.of(
            "auth-service", "user-service", "event-service", "ticket-service",
            "order-service", "payment-service", "marketplace-service",
            "notification-service", "chat-service", "ai-service", "gateway-service");
    private static final Set<String> SOURCE_EXTENSIONS = Set.of(
            ".java", ".xml", ".yml", ".yaml", ".json", ".js", ".mjs", ".py");
    private static final Pattern LEGACY_MARKER = Pattern.compile(
            "legacy-monolith|localhost:8099|legacydb|legacy_owner|com\\.eventhub",
            Pattern.CASE_INSENSITIVE);

    @Test
    void activeServicesCannotAcquireLegacySourceUriOrMavenDependency() throws IOException {
        Path root = repositoryRoot();
        List<String> violations = new ArrayList<>();

        for (String service : ACTIVE_SERVICES) {
            Path serviceRoot = root.resolve(service);
            for (Path sourceRoot : List.of(serviceRoot.resolve("src/main"), serviceRoot.resolve("src"), serviceRoot.resolve("app"))) {
                if (!Files.isDirectory(sourceRoot)) {
                    continue;
                }
                try (var files = Files.walk(sourceRoot)) {
                    files.filter(Files::isRegularFile)
                            .filter(this::isProductionSource)
                            .forEach(file -> inspect(root, file, violations));
                }
            }
            Path pom = serviceRoot.resolve("pom.xml");
            if (Files.isRegularFile(pom)
                    && Files.readString(pom).contains("<artifactId>legacy-monolith</artifactId>")) {
                violations.add(root.relativize(pom).toString());
            }
        }

        assertThat(violations)
                .as("active service legacy dependency/URI markers")
                .isEmpty();
    }

    @Test
    void activeBuildDeployAndBootstrapCannotReferenceRetiredRuntime() throws IOException {
        Path root = repositoryRoot();
        List<Path> activeFiles = List.of(
                root.resolve("pom.xml"),
                root.resolve("docker-compose.yml"),
                root.resolve("infrastructure/phase2/postgres/bootstrap-core-databases.sh"),
                root.resolve("infrastructure/phase2/observability/prometheus.yml"));

        List<String> violations = new ArrayList<>();
        for (Path file : activeFiles) {
            inspect(root, file, violations);
        }
        assertThat(violations).as("active build/deploy/bootstrap retired-runtime markers").isEmpty();
    }

    private boolean isProductionSource(Path file) {
        String normalized = file.toString().replace('\\', '/');
        if (normalized.contains("/target/") || normalized.contains("/node_modules/")
                || normalized.contains("/.venv/") || normalized.contains("/.pytest_cache/")
                || normalized.contains("/src/test/")) {
            return false;
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return SOURCE_EXTENSIONS.stream().anyMatch(name::endsWith);
    }

    private void inspect(Path root, Path file, List<String> violations) {
        try {
            if (LEGACY_MARKER.matcher(Files.readString(file)).find()) {
                violations.add(root.relativize(file).toString());
            }
        } catch (IOException exception) {
            violations.add(root.relativize(file) + " (unreadable)");
        }
    }

    private Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (Files.isDirectory(current.resolve("gateway-service"))) {
            return current;
        }
        Path parent = current.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("gateway-service"))) {
            return parent;
        }
        throw new IllegalStateException("Cannot locate backend repository root from " + current);
    }
}
