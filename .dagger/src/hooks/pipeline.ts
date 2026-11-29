import { type Container, dag, type Directory } from "@dagger.io/dagger";
import { NODE_IMAGE, PYTHON_IMAGE } from "../buildEnv";
import { trackedMarkdown } from "./git";

/** Runs the pipeline module's typecheck, lint, format and tests (100% on the pure selection/version logic). */
export function pipelineCheck(source: Directory): Container {
  return dag
    .container()
    .from(NODE_IMAGE)
    .withMountedCache("/root/.npm", dag.cacheVolume("gardening-npm"))
    .withDirectory("/ci", source.directory(".dagger"))
    .withWorkdir("/ci")
    .withExec(["npm", "ci", "--no-audit", "--no-fund"])
    .withExec(["npm", "run", "verify"])
    .withMountedDirectory("/repo", source)
    .withFile("/tracked-markdown", trackedMarkdown(source))
    .withExec(["node", "src/hooks/checkDocsCli.ts", "/repo", "/tracked-markdown"]);
}

export function localSetupCheck(source: Directory): Container {
  return dag
    .container()
    .from(PYTHON_IMAGE)
    .withDirectory("/app/scripts", source.directory("scripts"))
    .withDirectory("/app/.github/workflows", source.directory(".github/workflows"))
    .withDirectory("/app/.githooks", source.directory(".githooks"))
    .withWorkdir("/app")
    .withExec(["python3", "-m", "unittest", "discover", "-s", "scripts", "-p", "test_*.py"]);
}
