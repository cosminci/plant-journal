import { type Container, dag, type Directory, type File } from "@dagger.io/dagger";
import { GIT_IMAGE } from "../buildEnv";

function gitContainer(source: Directory): Container {
  return dag.container().from(GIT_IMAGE).withMountedDirectory("/repo", source).withWorkdir("/repo");
}

export function trackedMarkdown(source: Directory): File {
  return gitContainer(source)
    .withExec([
      "sh",
      "-ec",
      "git ls-files -z --cached --others --exclude-standard -- '*.md' > /tracked-markdown",
    ])
    .file("/tracked-markdown");
}

export async function changedPaths(source: Directory, base: string): Promise<string> {
  return gitContainer(source)
    .withFile("/changed_paths", source.file("scripts/changed_paths"))
    .withExec(["sh", "/changed_paths", base])
    .stdout();
}

export async function gitDescribe(source: Directory): Promise<string> {
  return gitContainer(source)
    .withExec(["git", "describe", "--tags", "--always", "--dirty"])
    .stdout();
}

export async function headSha(source: Directory): Promise<string> {
  return gitContainer(source).withExec(["git", "rev-parse", "HEAD"]).stdout();
}
