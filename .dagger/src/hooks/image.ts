import * as Dagger from "@dagger.io/dagger";
import * as BuildEnv from "../buildEnv";
import { stageBackend } from "./backend";
import { buildFrontend } from "./frontend";

export interface ImageInfo {
  readonly version: string;
  readonly revision: string;
  readonly created: string;
}

export async function collectImageInfo(
  gitContext: Dagger.Directory,
  version: string,
): Promise<ImageInfo> {
  const revision = (await gitContext.file("revision").contents()).trim();
  return { version, revision, created: new Date().toISOString() };
}

export function buildRuntimeImage(source: Dagger.Directory, info: ImageInfo): Dagger.Container {
  const app = stageBackend(source);
  const staticAssets = buildFrontend(source);
  return Dagger.dag
    .container({ platform: BuildEnv.TARGET_PLATFORM })
    .from(BuildEnv.RUNTIME_IMAGE)
    .withDirectory("/app", app, { owner: "1000:1000" })
    .withDirectory("/app/static", staticAssets, { owner: "1000:1000" })
    .withDirectory("/data", Dagger.dag.directory(), { owner: "1000:1000" })
    .withExposedPort(BuildEnv.APP_PORT)
    .withUser("1000:1000")
    .withEntrypoint([
      "/app/jre/bin/java",
      "--enable-native-access=ALL-UNNAMED",
      // Scala 3's LazyVals runtime still uses sun.misc.Unsafe; silence the JDK 24+ warning rather
      // than let it spam container logs on every start (see backend/build.sbt for the test-JVM twin).
      "--sun-misc-unsafe-memory-access=allow",
      "-cp",
      "/app/lib/*",
      "gardening.app.Main",
    ])
    .withLabel("org.opencontainers.image.title", BuildEnv.IMAGE_NAME)
    .withLabel("org.opencontainers.image.description", "plant-journal — house-plant care journal")
    .withLabel("org.opencontainers.image.version", info.version)
    .withLabel("org.opencontainers.image.revision", info.revision)
    .withLabel("org.opencontainers.image.created", info.created)
    .withLabel("org.opencontainers.image.source", BuildEnv.SOURCE_URL);
}
