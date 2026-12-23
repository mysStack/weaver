// Run in CI or a trusted sync job. Only the verified data file enters the API mount.
import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { linkSync, lstatSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const artifactType = "application/vnd.weaver.agent.v1";
const layerType = "application/vnd.weaver.agent.package.v1+json";
const maxBytes = 4 * 1024 * 1024;
const digest = bytes => "sha256:" + createHash("sha256").update(bytes).digest("hex");
const sha = /^sha256:[a-f0-9]{64}$/;
const publisher = fileURLToPath(new URL("./publish.mjs", import.meta.url));

function check(ok, message) {
  if (!ok) throw new Error(message);
}

function oras(args, cwd, maxBuffer = 65536) {
  try {
    return execFileSync("oras", args, {
      cwd, maxBuffer, timeout: 120000, killSignal: "SIGKILL", stdio: ["ignore", "pipe", "pipe"],
    });
  } catch (failure) {
    // Never print the CLI's raw errors, which can include registry URLs or authentication headers.
    if (failure.code === "ENOENT") throw new Error("ORAS CLI not installed");
    throw new Error("ORAS " + args[0] + " failed. Check registry availability, permissions and digest.");
  }
}

function install(directory, bytes, packageDigest) {
  const artifactId = "hello-" + packageDigest.slice(7);
  const target = join(directory, artifactId + ".json");
  const staging = mkdtempSync(join(directory, ".incoming-"));
  try {
    const file = join(staging, "package.json");
    writeFileSync(file, bytes, { flag: "wx", mode: 0o444 });
    try {
      linkSync(file, target); // Atomic publication without replacing an existing file.
    } catch (failure) {
      if (failure.code !== "EEXIST") throw failure;
      const previous = lstatSync(target);
      check(previous.isFile() && previous.size === bytes.length && readFileSync(target).equals(bytes),
        "Destination already exists with different content");
    }
  } finally {
    rmSync(staging, { recursive: true, force: true });
  }
  return { artifactId, packageDigest };
}

function pull(ref, expected, directory, flags) {
  const [repository, pin] = ref.split("@");
  check(sha.test(pin) && sha.test(expected), "Require pinned manifest and package digests");
  const raw = oras(["manifest", "fetch", ...flags, ref]);
  check(digest(raw) === pin, "Manifest digest mismatch");
  const manifest = JSON.parse(raw);
  check(manifest.schemaVersion === 2 && manifest.mediaType === "application/vnd.oci.image.manifest.v1+json"
    && manifest.artifactType === artifactType && Array.isArray(manifest.layers) && manifest.layers.length === 1,
    "Expected a single-layer Weaver Agent manifest");
  const [layer] = manifest.layers;
  check(layer.mediaType === layerType && layer.digest === expected && Number.isSafeInteger(layer.size)
    && layer.size > 0 && layer.size <= maxBytes, "Unexpected package digest, type or size");
  // Fetch exactly one blob. Never unpack archive paths or trust file names from the registry.
  const bytes = oras(["blob", "fetch", ...flags, "--output", "-", repository + "@" + expected], undefined, maxBytes);
  check(bytes.length === layer.size && digest(bytes) === expected, "Package bytes do not match descriptor");
  return install(directory, bytes, expected);
}

function push(ref, flags) {
  const dir = mkdtempSync(join(tmpdir(), "weaver-oras-"));
  try {
    const result = JSON.parse(execFileSync(process.execPath, [publisher, dir], { stdio: ["ignore", "pipe", "pipe"] }));
    const file = result.artifactId + ".json";
    check(lstatSync(join(dir, file)).size <= maxBytes, "Package exceeds 4 MiB");
    const annotations = [];
    if (process.env.GITHUB_REPOSITORY) {
      annotations.push("--annotation", "org.opencontainers.image.source=https://github.com/" + process.env.GITHUB_REPOSITORY);
    }
    oras(["push", ...flags, "--artifact-type", artifactType, ...annotations,
      "--export-manifest", "manifest.json", ref, file + ":" + layerType], dir);
    const pin = digest(readFileSync(join(dir, "manifest.json")));
    const pinned = ref.slice(0, ref.lastIndexOf(":")) + "@" + pin;
    // Verify the remotely stored bytes before releasing the pin.
    return { reference: pinned, ...pull(pinned, result.packageDigest, dir, flags) };
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

function main([command, ref, expected, directory, ...rest]) {
  check(typeof ref === "string" && !rest.length && !/\s/.test(ref), "Invalid OCI arguments");
  const repository = command === "push" ? ref.slice(0, ref.lastIndexOf(":")) : ref.split("@")[0];
  check(/^[a-z0-9][a-z0-9.-]*(?::[0-9]{1,5})?(?:\/[a-z0-9][a-z0-9._-]*)+$/.test(repository),
    "Expected registry/namespace/repository");
  const flags = /^127\.0\.0\.1:[0-9]+\//.test(repository) ? ["--plain-http"] : [];
  if (command === "push" && expected === undefined && /:[a-zA-Z0-9_][a-zA-Z0-9._-]{0,127}$/.test(ref)) {
    return push(ref, flags);
  }
  if (command === "pull" && directory && ref.split("@").length === 2 && !/\s/.test(expected)) {
    return pull(ref, expected, directory, flags);
  }
  throw new Error("Usage: oci.mjs push REPO:TAG | pull REPO@sha256:MANIFEST sha256:PACKAGE DIRECTORY");
}

try {
  console.log(JSON.stringify(main(process.argv.slice(2))));
} catch (error) {
  console.error(error instanceof SyntaxError ? "Invalid OCI manifest" : error.code ? "Cannot process local artifact" : error.message);
  process.exitCode = 1;
}
