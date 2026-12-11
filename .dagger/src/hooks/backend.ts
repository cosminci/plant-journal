import * as Dagger from "@dagger.io/dagger";
import { JDK_IMAGE, TARGET_PLATFORM } from "../buildEnv";
import { mountBackendCaches } from "./cache";

function buildSbtContainer(platform?: Dagger.Platform): Dagger.Container {
  return Dagger.dag
    .container({ platform })
    .from(JDK_IMAGE)
    .withUser("root")
    .withEnvVariable("HOME", "/root");
}

function mountBackendSources(base: Dagger.Container, source: Dagger.Directory): Dagger.Container {
  return base.withDirectory("/work", source.directory("backend")).withWorkdir("/work");
}

export function prepareBackendWorkspace(
  source: Dagger.Directory,
  mode: "coverage" | "contract",
): Dagger.Container {
  return mountBackendCaches(mountBackendSources(buildSbtContainer(), source), mode);
}

export function backendCheck(source: Dagger.Directory): Dagger.Container {
  return prepareBackendWorkspace(source, "coverage")
    .withExec(["sh", "-ec", "find target -name 'scoverage.measurements.*' -delete"])
    .withExec([
      "sbt",
      "-batch",
      "-Dsbt.color=false",
      "-Dsbt.supershell=false",
      ";scalafmtCheckAll;coverage;testFull;coverageReport;scalafixAll --check",
    ]);
}

export function stageBackend(source: Dagger.Directory): Dagger.Directory {
  return mountBackendCaches(
    mountBackendSources(buildSbtContainer(TARGET_PLATFORM), source),
    "stage",
  )
    .withExec(["sbt", "-batch", "-Dsbt.color=false", "stage"])
    .withExec([
      "sh",
      "-ec",
      "cp -R target/out/jvm/scala-*/gardening-backend/universal/stage /stage",
    ])
    .directory("/stage");
}
