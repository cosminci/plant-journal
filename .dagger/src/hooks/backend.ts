import * as Dagger from "@dagger.io/dagger";
import { JDK_IMAGE, TARGET_PLATFORM } from "../buildEnv";
import { backendCache } from "./cache";

function sbtBase(platform?: Dagger.Platform): Dagger.Container {
  return Dagger.dag
    .container({ platform })
    .from(JDK_IMAGE)
    .withUser("root")
    .withEnvVariable("HOME", "/root");
}

function backendSources(base: Dagger.Container, source: Dagger.Directory): Dagger.Container {
  return base.withDirectory("/work", source.directory("backend")).withWorkdir("/work");
}

export function backendWork(
  source: Dagger.Directory,
  mode: "coverage" | "contract",
): Dagger.Container {
  return backendCache(backendSources(sbtBase(), source), mode);
}

export function backendCheck(source: Dagger.Directory): Dagger.Container {
  return backendWork(source, "coverage")
    .withExec(["sh", "-ec", "find target -name 'scoverage.measurements.*' -delete"])
    .withExec([
      "sbt",
      "-batch",
      "-Dsbt.color=false",
      "-Dsbt.supershell=false",
      ";scalafmtCheckAll;coverage;testFull;coverageReport;scalafixAll --check",
    ]);
}

export function backendStage(source: Dagger.Directory): Dagger.Directory {
  return backendCache(backendSources(sbtBase(TARGET_PLATFORM), source), "stage")
    .withExec(["sbt", "-batch", "-Dsbt.color=false", "stage"])
    .withExec([
      "sh",
      "-ec",
      "cp -R target/out/jvm/scala-*/gardening-backend/universal/stage /stage",
    ])
    .directory("/stage");
}
