-- Keep the external reference on the immutable publication, never on an invocation.
ALTER TABLE agent_publication
    DROP CONSTRAINT agent_publication_source_kind_check,
    ADD COLUMN external_source JSONB,
    ADD CONSTRAINT agent_publication_source_kind_check CHECK (
        (source_kind IN ('prebuilt', 'declarative') AND external_source IS NULL)
        OR (source_kind = 'external' AND external_source IS NOT NULL
            AND jsonb_typeof(external_source) = 'object'
            AND external_source ?& ARRAY['artifactId','packageDigest','version','requiredCapabilities'])
    );
