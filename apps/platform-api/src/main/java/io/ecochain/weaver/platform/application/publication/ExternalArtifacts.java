package io.ecochain.weaver.platform.application.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.ecochain.weaver.platform.domain.repository.PlatformRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;

import static io.ecochain.weaver.platform.application.publication.PublicationException.Kind.*;

/** Data-only packages delivered to a trusted, read-only, flat directory by an external publisher. */
@Component
public final class ExternalArtifacts {
    private final Path root;
    private final PlatformRepository platform;

    public ExternalArtifacts(@Value("${weaver.platform.external-artifacts.directory:}") String directory,
                             PlatformRepository platform) {
        this.root = directory.isBlank() ? null : Path.of(directory);
        this.platform = platform;
    }

    public record Package(JsonNode document, String provenance) {}

    static String artifactId(JsonNode value) {
        String id = AgentAdmissionProtocol.string(value, 128);
        if (!id.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}")) throw new IllegalArgumentException();
        return id;
    }

    private JsonNode read(String id) {
        if (root == null) throw new PublicationException(EXTERNAL_UNAVAILABLE);
        Path file = root.resolve(id + ".json");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new PublicationException(EXTERNAL_UNAVAILABLE);
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(WeaverCanonicalJson.MAX_BYTES + 1);
            if (bytes.length > WeaverCanonicalJson.MAX_BYTES) throw new PublicationException(EXTERNAL_INVALID);
            return WeaverCanonicalJson.parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } catch (java.nio.charset.CharacterCodingException | IllegalArgumentException invalid) {
            throw new PublicationException(EXTERNAL_INVALID);
        } catch (IOException unavailable) {
            throw new PublicationException(EXTERNAL_UNAVAILABLE);
        }
    }

    Package resolve(JsonNode reference, UUID runtimeId, String version) {
        try {
            String id = artifactId(reference.get("artifactId"));
            String digest = AgentAdmissionProtocol.digest(AgentAdmissionProtocol.string(reference.get("packageDigest"), 71));
            JsonNode data = read(id);
            if (!WeaverCanonicalJson.digest(data).equals(digest)) throw new PublicationException(EXTERNAL_MISMATCH);
            AgentAdmissionProtocol.fields(data, "version", "requiredCapabilities", "document");
            String label = PublicationRequest.text(data.get("version"), 100);
            if (!label.equals(version)) throw new PublicationException(EXTERNAL_MISMATCH);
            var required = AgentAdmissionProtocol.strings(data.get("requiredCapabilities"), 128, true);
            for (String capability : required) {
                if (!capability.matches("[a-zA-Z0-9][a-zA-Z0-9._:/-]{0,127}")) throw new IllegalArgumentException();
            }
            var runtime = platform.findRuntime(runtimeId).orElseThrow(() -> new PublicationException(HOST_UNAVAILABLE));
            if (!runtime.capabilities().containsAll(required)) throw new PublicationException(EXTERNAL_INCOMPATIBLE);
            var provenance = JsonNodeFactory.instance.objectNode().put("artifactId", id)
                    .put("packageDigest", digest).put("version", label);
            provenance.set("requiredCapabilities", data.get("requiredCapabilities"));
            return new Package(data.get("document"), WeaverCanonicalJson.serialize(provenance));
        } catch (IllegalArgumentException invalid) {
            throw new PublicationException(EXTERNAL_INVALID);
        }
    }

    /** Compare the current package to the immutable snapshot, then send only that snapshot to the Host. */
    public void verify(String provenance, UUID runtimeId, String canonical, String digest) {
        try {
            JsonNode reference = AgentAdmissionProtocol.readJson(provenance);
            Package current = resolve(reference, runtimeId, reference.path("version").asText());
            if (!WeaverCanonicalJson.serialize(reference).equals(current.provenance())
                    || !WeaverCanonicalJson.serialize(current.document()).equals(canonical)
                    || !WeaverCanonicalJson.digest(current.document()).equals(digest)) {
                throw new PublicationException(EXTERNAL_MISMATCH);
            }
        } catch (IllegalArgumentException invalid) {
            throw new PublicationException(STATE_INTEGRITY);
        }
    }
}
