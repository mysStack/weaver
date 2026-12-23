# 外部 Agent 制品接入

## 本地验证

准备仓库根目录 README 中的 Node、Java 21 和 Docker 环境。在仓库根目录执行以下命令，无需模型密钥。

```bash
node scripts/local-dev.mjs --external --model faux --once
```

脚本启动临时 PostgreSQL 16、控制面、Pi Host 和模拟模型。独立发布脚本把包写到新建的临时目录。控制面登记版本、创建 Deployment 并等待准入。示例验证同一请求重试复用 Run，检查返回的 `Hello, world!`，随后在临时目录替换、移走制品，分别检查新 Run 在创建 Runtime 会话前失败。最后用历史 Run 的 `agentVersionId` 查回版本和摘要。输出应包含以下三行。

```text
[local-dev] replaced package blocked …
[local-dev] missing package blocked …
[local-dev] historical version and digest verified
```

## 在独立项目中构建

只需复制本目录的 `agent.json` 和 `publish.mjs`。示例中的运行时发布摘要、能力组合和策略与本地演示匹配。接入其他环境时，先从目标 Runtime 的受信目录选择允许声明式发布的组合，设置 `document.runtimeReleaseDigest` 和 `document.compositionId`，再按需调整工具和输入输出结构。

```bash
out="$(mktemp -d)"
node publish.mjs "$out"
```

脚本输出 `artifactId` 和 `packageDigest`，并以独占创建方式写入 `<artifactId>.json`。重复构建只有在现有内容完全相同时才成功。示例发布器仅演示给定的 JSON 数据格式。使用自己的构建工具时，遵循 [Weaver 规范化规则](../../contracts/platform/README.md)，按 UTF-16 顺序排列对象键，使用安全整数、紧凑 UTF-8 JSON，不添加 BOM 或结尾换行。整个包最多 4 MiB。

1. CI 将文件发布到已有制品库。由外部同步任务把已审核的文件原子地投放到专用目录，保留历史版本。所有控制面副本都需要读取同一份内容。请使用本地只读挂载，避免在派发路径依赖无超时的远程文件系统。仓库认证由同步任务负责。目录中只放可供该环境所有发布者使用的包。
2. 控制面配置 `WEAVER_EXTERNAL_ARTIFACTS_DIR` 为挂载目录，启动时应用 Flyway V40。不配置时外部发布不可用。只接受单层文件名，拒绝符号链接、路径和 URL。请勿把密钥写进提示词、Schema 或制品标识。
3. 在控制台发布版本，选择“外部制品”，输入与包内完全相同的版本、制品标识和制品包摘要，选择目标 Runtime。也可向 `POST /api/v1/agents/{agentId}/publications` 提交以下请求，使用平台管理身份和本次操作唯一的 `Idempotency-Key`。替换所有占位值。

```json
{
  "version": "1.0.0",
  "source": {
    "kind": "external",
    "runtimeId": "<目标 Runtime UUID>",
    "catalogDigest": "<当前目录摘要>",
    "artifactId": "<发布脚本输出的 artifactId>",
    "packageDigest": "<发布脚本输出的 packageDigest>"
  }
}
```

4. 使用返回的版本 ID，按现有流程创建 Deployment 并等待准入。包内 `requiredCapabilities` 必须是已注册能力的子集，工具必须满足选定组合的许可范围和必需工具要求。版本和能力清单参与包摘要，返回的 `digest` 则只覆盖内部 Agent 文档。相同 Agent 下版本标签和文档摘要仍分别唯一。已成功发布的请求按原键重试时返回原结果，无需重新读取文件。

## 排查与追溯

| 返回码或派发日志中的 reason | 检查项 |
| --- | --- |
| `external-artifact-unavailable` | 检查目录配置、文件、权限和同步状态 |
| `external-artifact-invalid` | 检查包大小、编码、规范化格式和能力清单 |
| `external-artifact-mismatch` | 核对包摘要、版本标签和已登记快照，恢复原始字节 |
| `external-artifact-incompatible` | 核对目标 Runtime 当前能力与包的要求 |
| `publication-source-not-approved` | 检查运行时发布摘要、组合、工具、Schema 和固定预设限制 |

派发前检查失败时按 Run ID 查看控制面日志。首次派发直接失败，已可能被 Runtime 接收的请求保留原有恢复语义。恢复文件不会重放终态任务。历史查询不读取外部目录，可以用 Run 详情中的版本 ID 查 Agent 版本列表。运维也可以用只读 SQL 核对两个摘要及来源。

```sql
SELECT r.id, v.version, v.digest AS document_digest,
       p.external_source ->> 'artifactId' AS artifact_id,
       p.external_source ->> 'packageDigest' AS package_digest,
       p.external_source -> 'requiredCapabilities' AS required_capabilities
FROM platform_run r
JOIN agent_version v ON v.id = r.agent_version_id
JOIN agent_publication p ON p.agent_version_id = v.id
WHERE r.id = :run_id AND p.source_kind = 'external';
```

## GitHub Actions 与 GHCR

[Weaver OCI packages](../../.github/workflows/ghcr.yml) 在相关分支变更时构建 Linux amd64 镜像，使用临时 Registry 验证 ORAS 上传、拉取和 Weaver 运行。分支推送不登录 GHCR。工作流进入默认分支后，可在 Actions 手动运行，选择受信的提交所在分支或标签并勾选 `publish` 才会发布。仅发布任务获得 `packages: write`，使用短期 `GITHUB_TOKEN`。已有同名包需授予该仓库 Actions 写入权限。请在 GitHub Packages 确认包的可见性。

所有包使用 `ghcr.io/<小写账号或组织>/<包名>:<完整提交 SHA>`。部署时使用发布摘要中记录的 `@sha256:…`，保护发布记录并保留引用的历史包。标签本身可以被覆盖。

| 名称 | 用途 |
| --- | --- |
| `weaver-platform-api`、`weaver-platform-web` | Java 控制面与 Web 控制台 |
| `weaver-pi-durable-host` | Pi Runtime 基础镜像，供 Host Deployment 和 Operator 的 RUNTIME_BASE_IMAGE 使用 |
| `weaver-runtime-operator`、`weaver-runtime-builder` | Operator 及其构建 Job |
| `weaver-agent-sync` | 以非 root 身份运行 ORAS 同步任务 |
| `weaver-agent-demo` | 单层 Agent 数据包，不能作为容器启动 |

### 使用 ORAS 1.3.0 同步

在仓库根目录设置 `REF` 为发布摘要中的 `reference`，设置 `DIGEST` 为 `packageDigest`。前者固定 OCI 清单，后者校验包的完整字节。私有仓库可用 `oras login ghcr.io` 交互登录，读取端只需要包的读取权限。若单独运行发布器，在独立项目中保留 `agent.json`、`publish.mjs` 和 `oci.mjs`，使用 `node oci.mjs push ghcr.io/OWNER/weaver-agent-demo:TAG`。将 OWNER 换成小写账号名。

```bash
mkdir -p ./packages-out
node examples/external-agent/oci.mjs pull "$REF" "$DIGEST" ./packages-out
```

拉取端校验清单、媒体类型、单层大小和包摘要，仅下载指定 blob，忽略远端文件名。通过同一文件系统上的硬链接原子写入。相同文件可重复同步，已有不同内容则拒绝覆盖。将该目录只读挂载给控制面，使用输出的 `artifactId` 和 `packageDigest` 按前述流程登记。制品库短时不可用时，已同步的本地快照仍可供运行。新同步失败时没有版本回退。仅回环地址 `127.0.0.1:端口` 使用测试用 HTTP，其余地址使用 HTTPS。

可直接用已发布的示例做本地联调，临时目录与正式目录隔离。

```bash
WEAVER_DEMO_OCI_REF="$REF" WEAVER_DEMO_PACKAGE_DIGEST="$DIGEST" \
  node scripts/local-dev.mjs --external --model faux --once
```

### Kubernetes

在 API 所在命名空间准备支持硬链接的共享 PVC `weaver-agent-packages`，以及类型为 `kubernetes.io/dockerconfigjson` 的只读 Secret `ghcr-read`。将 [同步 Job](sync-job.yaml) 中的 OWNER 和三个摘要换成发布记录中的值，使用 `kubectl create -f sync-job.yaml` 创建一次性任务。镜像拉取和 ORAS 下载分别使用 imagePullSecrets 与挂载的 Docker 配置。不要把写入凭据交给这个 Job。将同一个 PVC 只读挂载到 API，并将 `WEAVER_EXTERNAL_ARTIFACTS_DIR` 指向挂载目录。多副本应在登记前确认所有副本已能读取同一文件。回滚时使用先前保留的制品和镜像摘要，按已有版本切换流程操作。
