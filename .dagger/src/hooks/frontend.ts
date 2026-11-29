import type { Container, Directory } from "@dagger.io/dagger";
import { NODE_IMAGE } from "../buildEnv";
import { buildNodeContainer } from "./cache";

function buildFrontendContainer(source: Directory): Container {
  return buildNodeContainer(NODE_IMAGE)
    .withDirectory("/app/contract", source.directory("contract"))
    .withDirectory("/app/frontend", source.directory("frontend"))
    .withWorkdir("/app/frontend");
}

export function frontendCheck(source: Directory): Container {
  return buildFrontendContainer(source).withExec(["npm", "ci"]).withExec(["npm", "run", "verify"]);
}

export function buildFrontend(source: Directory): Directory {
  return buildFrontendContainer(source)
    .withExec(["npm", "ci"])
    .withExec(["npm", "run", "build"])
    .directory("/app/frontend/dist");
}
