import type { Container, Directory } from "@dagger.io/dagger";
import { NODE_IMAGE } from "../buildEnv";
import { prepareBackendWorkspace } from "./backend";
import { buildNodeContainer } from "./cache";

export function buildContractDriftCheck(source: Directory): Container {
  const regeneratedOpenApi = prepareBackendWorkspace(source, "contract")
    .withExec([
      "sbt",
      "--server",
      "-batch",
      "-Dsbt.server.autostart=false",
      "-Dsbt.color=false",
      "runMain gardening.app.GenerateOpenApi /out/openapi.yaml",
    ])
    .file("/out/openapi.yaml");

  return buildNodeContainer(NODE_IMAGE)
    .withDirectory("/app/contract", source.directory("contract"))
    .withFile("/tmp/openapi.yaml", regeneratedOpenApi)
    .withWorkdir("/app/contract")
    .withExec(["npm", "ci"])
    .withExec(["npx", "openapi-typescript", "/tmp/openapi.yaml", "-o", "/tmp/api.ts"])
    .withExec(["cmp", "openapi.yaml", "/tmp/openapi.yaml"])
    .withExec(["cmp", "generated/api.ts", "/tmp/api.ts"])
    .withExec(["echo", "contract up to date"]);
}
