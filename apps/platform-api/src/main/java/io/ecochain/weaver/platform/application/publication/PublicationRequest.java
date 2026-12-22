package io.ecochain.weaver.platform.application.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;

/** Bounded decoder for the public CreateAgentPublicationRequest contract. */
public record PublicationRequest(String version, UUID runtimeId, String sourceKind,
                                 JsonNode source, String requestHash) {
    public static PublicationRequest parse(UUID agentId, String body) {
        try {
            JsonNode request = AgentAdmissionProtocol.fields(AgentAdmissionProtocol.readJson(body), "version", "source");
            String version = text(request.get("version"), 100);
            JsonNode source = request.get("source");
            String kind = AgentAdmissionProtocol.string(source == null ? null : source.get("kind"), 11);
            if (kind.equals("prebuilt")) {
                AgentAdmissionProtocol.fields(source, "kind", "runtimeId", "artifactId", "catalogDigest");
                identifier(source.get("artifactId"));
            } else if (kind.equals("external")) {
                AgentAdmissionProtocol.fields(source, "kind", "runtimeId", "artifactId", "packageDigest", "catalogDigest");
                ExternalArtifacts.artifactId(source.get("artifactId"));
                AgentAdmissionProtocol.digest(AgentAdmissionProtocol.string(source.get("packageDigest"), 71));
            } else if (kind.equals("declarative")) {
                AgentAdmissionProtocol.fields(source, "kind", "runtimeId", "compositionId", "runtimeReleaseDigest", "catalogDigest", "definition");
                identifier(source.get("compositionId"));
                AgentAdmissionProtocol.digest(AgentAdmissionProtocol.string(source.get("runtimeReleaseDigest"), 71));
                AgentAdmissionProtocol.fields(source.get("definition"), "prompt", "tools", "inputSchema", "outputSchema");
            } else throw new IllegalArgumentException();
            UUID runtime = AgentAdmissionProtocol.uuid(source.get("runtimeId"));
            AgentAdmissionProtocol.digest(AgentAdmissionProtocol.string(source.get("catalogDigest"), 71));
            ObjectNode identity = JsonNodeFactory.instance.objectNode().put("agentId", agentId.toString());
            identity.set("request", request);
            return new PublicationRequest(version, runtime, kind, source.deepCopy(), WeaverCanonicalJson.digest(identity));
        } catch (IllegalArgumentException failure) {
            throw new PublicationException(PublicationException.Kind.INVALID_REQUEST);
        }
    }

    public static String text(JsonNode value, int max) {
        String text = AgentAdmissionProtocol.string(value, max);
        if (text.isBlank() || text.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
        return text;
    }

    private static void identifier(JsonNode node) {
        if (!text(node, 128).matches("[a-zA-Z0-9][a-zA-Z0-9._:@/-]{0,127}")) throw new IllegalArgumentException();
    }

    public Approved approve(JsonNode catalog) {
        return approve(catalog, null);
    }

    Approved approve(JsonNode catalog, ExternalArtifacts.Package external) {
        if (!source.path("catalogDigest").asText().equals(catalog.path("catalogDigest").asText()))
            throw new PublicationException(PublicationException.Kind.CATALOG_STALE);
        try {
            JsonNode artifact;
            String canonical;
            if (sourceKind.equals("prebuilt")) {
                JsonNode selected = null;
                for (JsonNode entry : catalog.path("prebuiltAgents"))
                    if (entry.path("artifactId").equals(source.get("artifactId"))) selected = entry;
                if (selected == null) throw new IllegalArgumentException();
                artifact = selected.get("artifact");
                canonical = AgentAdmissionProtocol.string(selected.get("artifactDocumentCanonical"), WeaverCanonicalJson.MAX_BYTES);
            } else {
                JsonNode document;
                if (sourceKind.equals("external")) {
                    if (external == null) throw new IllegalArgumentException();
                    document = external.document();
                } else {
                    ObjectNode definition = ((ObjectNode) source.get("definition")).deepCopy();
                    definition.put("schemaVersion", 1).put("kind", "agent-data");
                    definition.set("runtimeReleaseDigest", source.get("runtimeReleaseDigest"));
                    definition.set("compositionId", source.get("compositionId"));
                    document = definition;
                }
                canonical = WeaverCanonicalJson.serialize(document);
                String digest = WeaverCanonicalJson.digest(document);
                ObjectNode manifest = JsonNodeFactory.instance.objectNode().put("schemaVersion", 1).put("kind", "agent-data");
                manifest.set("runtimeReleaseDigest", document.get("runtimeReleaseDigest"));
                manifest.set("compositionId", document.get("compositionId"));
                ObjectNode created = JsonNodeFactory.instance.objectNode().put("uri", "weaver-agent-data:" + digest).put("digest", digest);
                created.set("manifest", manifest);
                artifact = created;
            }
            JsonNode manifest = artifact.get("manifest");
            JsonNode approval = null;
            for (JsonNode entry : catalog.path("compositions"))
                if (entry.path("runtimeReleaseDigest").equals(manifest.get("runtimeReleaseDigest"))
                        && entry.path("compositionId").equals(manifest.get("compositionId"))) approval = entry;
            if (approval == null) throw new IllegalArgumentException();
            // Fixed installed Presets do not consume browser-authored declarations, even when
            // the submitted data happens to equal their approved prebuilt descriptor.
            if (!sourceKind.equals("prebuilt") && approval.path("publicationMode").asText().equals("prebuilt-only"))
                throw new IllegalArgumentException();
            if (sourceKind.equals("prebuilt") && approval.path("publicationMode").asText().equals("prebuilt-only"))
                AgentAdmissionProtocol.approvedPrebuiltArtifact(artifact, canonical, approval);
            else AgentAdmissionProtocol.approvedArtifact(artifact, canonical, approval);
            return new Approved(artifact.deepCopy(), canonical, AgentAdmissionProtocol.uuid(catalog.get("hostStateLineageId")),
                    catalog.path("catalogDigest").asText(), external == null ? null : external.provenance());
        } catch (IllegalArgumentException failure) {
            throw new PublicationException(PublicationException.Kind.SOURCE_NOT_APPROVED);
        }
    }

    public record Approved(JsonNode artifact, String canonical, UUID lineageId, String catalogDigest, String externalSource) {}
}
