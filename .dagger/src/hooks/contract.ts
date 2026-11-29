import type { Container, Directory } from "@dagger.io/dagger";
import { NODE_IMAGE } from "../buildEnv";
import { backendWork } from "./backend";
import { nodeContainer } from "./cache";

export function contractDrift(source: Directory): Container {
  const regeneratedOpenApi = backendWork(source, "contract")
    .withExec([
      "sbt",
      "-batch",
      "-Dsbt.color=false",
      "runMain gardening.app.GenerateOpenApi /out/openapi.yaml",
    ])
    .file("/out/openapi.yaml");

  return nodeContainer(NODE_IMAGE)
    .withDirectory("/app/contract", source.directory("contract"))
    .withFile("/tmp/openapi.yaml", regeneratedOpenApi)
    .withWorkdir("/app/contract")
    .withExec(["npm", "ci"])
    .withExec(["npx", "openapi-typescript", "/tmp/openapi.yaml", "-o", "/tmp/api.ts"])
    .withExec(["cmp", "openapi.yaml", "/tmp/openapi.yaml"])
    .withExec(["cmp", "generated/api.ts", "/tmp/api.ts"])
    .withExec(["echo", "contract up to date"]);
}
