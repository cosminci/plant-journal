import { type Container, dag, type Directory, type File } from "@dagger.io/dagger";
import { GIT_IMAGE, NODE_IMAGE, PYTHON_IMAGE } from "../buildEnv";
import { buildNodeContainer } from "./cache";

export async function pipelineCheck(source: Directory, markdown: File): Promise<string> {
  await buildLocalSetupCheck(source).sync();
  await dag
    .container()
    .from(GIT_IMAGE)
    .withFile("/changed_paths", source.file("scripts/changed_paths"))
    .withFile("/dagger_call", source.file("scripts/dagger_call"))
    .withFile("/check_changed_paths", source.file("scripts/check_changed_paths"))
    .withExec(["sh", "/check_changed_paths", "/changed_paths", "/dagger_call", "/fixtures"])
    .sync();
  return buildNodeContainer(NODE_IMAGE)
    .withDirectory("/ci", source.directory(".dagger"))
    .withWorkdir("/ci")
    .withExec(["npm", "ci", "--no-audit", "--no-fund"])
    .withExec(["npm", "run", "verify"])
    .withMountedDirectory("/repo", source)
    .withFile("/tracked-markdown", markdown)
    .withExec(["node", "src/hooks/checkDocsCli.ts", "/repo", "/tracked-markdown"])
    .stdout();
}

function buildLocalSetupCheck(source: Directory): Container {
  return dag
    .container()
    .from(PYTHON_IMAGE)
    .withDirectory("/app/scripts", source.directory("scripts"))
    .withDirectory("/app/.github/workflows", source.directory(".github/workflows"))
    .withDirectory("/app/.githooks", source.directory(".githooks"))
    .withWorkdir("/app")
    .withExec([
      "python3",
      "-m",
      "pip",
      "install",
      "--no-cache-dir",
      "--root-user-action=ignore",
      "-r",
      "scripts/requirements-pipeline.txt",
    ])
    .withExec(["ruff", "check", "--isolated", "--no-cache", "--select", "E4,E7,E9,F,I", "scripts"])
    .withExec([
      "shellcheck",
      "scripts/actions_cache_key",
      "scripts/changed_paths",
      "scripts/check_changed_paths",
      "scripts/dagger_call",
      "scripts/install_dagger",
      "scripts/verify_dagger_generation",
      "scripts/with_dagger_engine",
      "scripts/workflows",
      ".githooks/pre-push",
    ])
    .withExec(["sh", "-ec", "actionlint -no-color .github/workflows/*.yml"])
    .withExec(["python3", "-m", "unittest", "discover", "-s", "scripts", "-p", "test_*.py"]);
}
