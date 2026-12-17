import * as Dagger from "@dagger.io/dagger";
import { TARGET_PLATFORM } from "../buildEnv";
import { mountBackendCaches } from "./cache";

function buildSbtContainer(source: Dagger.Directory, platform?: Dagger.Platform): Dagger.Container {
  const backend = source.directory("backend");
  return Dagger.dag
    .directory()
    .withDirectory(".", backend, { include: ["Dockerfile", "project/build.properties"] })
    .dockerBuild({ platform })
    .withDirectory("/work", backend)
    .withWorkdir("/work");
}

export function prepareBackendWorkspace(
  source: Dagger.Directory,
  mode: "coverage" | "contract",
): Dagger.Container {
  return mountBackendCaches(buildSbtContainer(source), mode);
}

export function backendCheck(source: Dagger.Directory): Dagger.Container {
  return prepareBackendWorkspace(source, "coverage")
    .withExec(["sh", "-ec", "find target -name 'scoverage.measurements.*' -delete"])
    .withExec([
      "sbt",
      "--server",
      "-batch",
      "-Dsbt.server.autostart=false",
      "-Dsbt.color=false",
      "-Dsbt.supershell=false",
      ";scalafmtCheckAll;coverage;testFull;coverageReport;scalafixAll --check",
    ]);
}

export function stageBackend(source: Dagger.Directory): Dagger.Directory {
  return mountBackendCaches(buildSbtContainer(source, TARGET_PLATFORM), "stage")
    .withExec([
      "sbt",
      "--server",
      "-batch",
      "-Dsbt.server.autostart=false",
      "-Dsbt.color=false",
      "stage",
    ])
    .withExec([
      "sh",
      "-ec",
      "cp -R target/out/jvm/scala-*/gardening-backend/universal/stage /stage",
    ])
    .directory("/stage");
}
