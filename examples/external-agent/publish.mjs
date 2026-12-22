// Standalone example publisher. No Weaver checkout, credentials or npm install required.
import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";

function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical);
  if (value && typeof value === "object") {
    return Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])]));
  }
  return value;
}

const source = JSON.parse(readFileSync(new URL("./agent.json", import.meta.url), "utf8"));
const bytes = JSON.stringify(canonical(source));
const hash = createHash("sha256").update(bytes).digest("hex");
const artifactId = "hello-" + hash;
const file = join(process.argv[2], artifactId + ".json");
try {
  writeFileSync(file, bytes, { flag: "wx", mode: 0o444 });
} catch (error) {
  if (error.code !== "EEXIST" || readFileSync(file, "utf8") !== bytes) throw error;
}
console.log(JSON.stringify({ artifactId, packageDigest: "sha256:" + hash }));
