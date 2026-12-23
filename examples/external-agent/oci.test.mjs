import assert from "node:assert/strict";
import { execFileSync, spawnSync } from "node:child_process";
import { mkdtempSync, readdirSync, readFileSync, rmSync, unlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const script = fileURLToPath(new URL("./oci.mjs", import.meta.url));
const wrong = "sha256:" + "a".repeat(64);
const registry = process.env.WEAVER_TEST_REGISTRY;
const cli = (...args) => JSON.parse(execFileSync(process.execPath, [script, ...args]));
function rejects(message, ...args) {
  const result = spawnSync(process.execPath, [script, ...args], { encoding: "utf8" });
  assert.equal(result.status, 1);
  assert.match(result.stderr, message);
  assert.doesNotMatch(result.stderr, /test-password/);
}

test("only pinned, credential-free names are accepted for pull", () => {
  for (const ref of ["ghcr.io/a/b:latest", "https://example.invalid/a/b@" + wrong,
    "usr:test-password@ghcr.io/a/b@" + wrong, "../file@" + wrong, "--insecure@" + wrong]) {
    rejects(/Expected registry|Usage:|Require pinned/, "pull", ref, wrong, ".");
  }
});

test("an overwritten tag cannot change the pinned file or replace existing bytes", { skip: !registry }, t => {
  assert.match(registry, /^127\.0\.0\.1:\d+$/);
  const dir = mkdtempSync(join(tmpdir(), "weaver-oci-test-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const tag = registry + "/weaver/test:demo";
  const { reference, packageDigest, artifactId } = cli("push", tag);
  const file = join(dir, artifactId + ".json");
  rejects(/Unexpected package digest/, "pull", reference, wrong, dir);
  assert.deepEqual(readdirSync(dir), []);
  const pull = () => cli("pull", reference, packageDigest, dir);
  assert.deepEqual(pull(), { artifactId, packageDigest });
  const original = readFileSync(file);
  assert.deepEqual(JSON.parse(original), JSON.parse(readFileSync(new URL("./agent.json", import.meta.url))));
  assert.deepEqual(pull(), { artifactId, packageDigest });

  // Retarget the same tag at a different, unrelated OCI artifact.
  unlinkSync(file);
  writeFileSync(file, "replacement");
  execFileSync("oras", ["push", "--plain-http", tag, artifactId + ".json"], { cwd: dir });
  rejects(/Destination already exists/, "pull", reference, packageDigest, dir);
  assert.equal(readFileSync(file, "utf8"), "replacement");
  unlinkSync(file);
  const changed = JSON.parse(execFileSync("oras", ["manifest", "fetch", "--plain-http", "--descriptor", tag]));
  rejects(/Expected a single-layer/, "pull", registry + "/weaver/test@" + changed.digest, packageDigest, dir);
  assert.deepEqual(readdirSync(dir), []);
  pull();
  assert.deepEqual(readFileSync(file), original);
});
