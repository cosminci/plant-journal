import type { Container, Directory } from "@dagger.io/dagger";
import { NODE_IMAGE } from "../buildEnv";
import { nodeContainer } from "./cache";

function nodeApp(source: Directory): Container {
  return nodeContainer(NODE_IMAGE)
    .withDirectory("/app/contract", source.directory("contract"))
    .withDirectory("/app/frontend", source.directory("frontend"))
    .withWorkdir("/app/frontend");
}

export function frontendCheck(source: Directory): Container {
  return nodeApp(source).withExec(["npm", "ci"]).withExec(["npm", "run", "verify"]);
}

export function frontendBuild(source: Directory): Directory {
  return nodeApp(source)
    .withExec(["npm", "ci"])
    .withExec(["npm", "run", "build"])
    .directory("/app/frontend/dist");
}
