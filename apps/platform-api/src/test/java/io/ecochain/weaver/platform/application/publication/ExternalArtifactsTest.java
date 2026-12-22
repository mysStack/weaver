package io.ecochain.weaver.platform.application.publication;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.ecochain.weaver.platform.domain.model.RuntimeResource;
import io.ecochain.weaver.platform.domain.repository.PlatformRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.ecochain.weaver.platform.application.publication.PublicationException.Kind.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExternalArtifactsTest {
    @TempDir Path directory;
    private final UUID runtimeId = UUID.randomUUID();
    private final RuntimeResource runtime = mock(RuntimeResource.class);
    private final ObjectNode catalog = PublicationFixtures.catalog(runtimeId);
    private final ObjectNode request = PublicationFixtures.request(catalog, "v1", null);
    private final ObjectNode source = (ObjectNode) request.get("source");
    private final ObjectNode data = request.objectNode().put("version", "v1");
    private ExternalArtifacts packages;
    private Path file;

    @BeforeEach void setup() throws IOException {
        var platform = mock(PlatformRepository.class);
        when(platform.findRuntime(runtimeId)).thenReturn(Optional.of(runtime));
        when(runtime.capabilities()).thenReturn(List.of("pi-runtime"));
        packages = new ExternalArtifacts(directory.toString(), platform);
        file = directory.resolve("report-v1.json");
        source.put("kind", "external");
        data.putArray("requiredCapabilities").add("pi-runtime");
        data.set("document", WeaverCanonicalJson.parse(catalog.path("prebuiltAgents").get(0)
                .path("artifactDocumentCanonical").asText()));
        writePackage();
    }

    private void writePackage() throws IOException {
        Files.writeString(file, WeaverCanonicalJson.serialize(data));
        source.put("packageDigest", WeaverCanonicalJson.digest(data));
    }

    private PublicationRequest.Approved approve() {
        var input = PublicationRequest.parse(UUID.randomUUID(), request.toString());
        return input.approve(catalog, packages.resolve(input.source(), runtimeId, input.version()));
    }

    private void rejects(Runnable action, PublicationException.Kind kind) {
        assertThatThrownBy(action::run).isInstanceOf(PublicationException.class).hasMessage(kind.code).hasNoCause();
    }

    @Test void rejectsChangedBytesMissingCapabilitiesAndStorageLossAfterPublication() throws IOException {
        var approved = approve();
        String digest = approved.artifact().path("digest").asText();
        Runnable verify = () -> packages.verify(approved.externalSource(), runtimeId, approved.canonical(), digest);
        verify.run();
        when(runtime.capabilities()).thenReturn(List.of());
        rejects(verify, EXTERNAL_INCOMPATIBLE);
        when(runtime.capabilities()).thenReturn(List.of("pi-runtime"));
        ((ObjectNode) data.get("document")).put("prompt", "changed");
        writePackage();
        rejects(verify, EXTERNAL_MISMATCH);
        Files.delete(file);
        rejects(verify, EXTERNAL_UNAVAILABLE);
    }

    @Test void packageCannotBypassCatalogOrDeclareAnEndpoint() throws IOException {
        request.put("version", "v2");
        rejects(this::approve, EXTERNAL_MISMATCH);
        request.put("version", "v1");
        data.put("token", "not-a-credential");
        writePackage();
        rejects(this::approve, EXTERNAL_INVALID);
        data.remove("token");
        ((ObjectNode) data.get("document")).putArray("tools").add("other");
        writePackage();
        rejects(this::approve, SOURCE_NOT_APPROVED);
    }

    @Test void rejectsExternalDocumentsForFixedPresetsEvenWithExactPrebuiltBytes() {
        ((ObjectNode) catalog.path("compositions").get(0)).put("publicationMode", "prebuilt-only");
        rejects(this::approve, SOURCE_NOT_APPROVED);
    }

    @Test void pathTraversalLocationsAndInvalidBytesFailClosed() throws IOException {
        for (String id : List.of("../report", "/tmp/file", "https://example.invalid", "file:secret", "a/b", "x\n")) {
            source.put("artifactId", id);
            rejects(this::approve, INVALID_REQUEST);
        }
        source.put("artifactId", "report-v1").put("endpoint", "https://example.invalid");
        rejects(this::approve, INVALID_REQUEST);
        source.remove("endpoint");
        Files.write(file, new byte[] {(byte) 0xc3, 0x28});
        rejects(this::approve, EXTERNAL_INVALID);
        Files.writeString(file, WeaverCanonicalJson.serialize(data) + "\n");
        rejects(this::approve, EXTERNAL_INVALID);
        Files.write(file, new byte[WeaverCanonicalJson.MAX_BYTES + 1]);
        rejects(this::approve, EXTERNAL_INVALID);
    }

    @Test void symlinksAreNotPackages() throws IOException {
        Path target = Files.move(file, directory.resolve("other.json"));
        Files.createSymbolicLink(file, target);
        rejects(this::approve, EXTERNAL_UNAVAILABLE);
    }
}
