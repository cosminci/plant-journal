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
    .directory()
    .withDirectory("app", app)
    .withDirectory("app/static", staticAssets)
    .withFile("Dockerfile", source.file("containers/plant-journal/Dockerfile"))
    .dockerBuild({ platform: BuildEnv.TARGET_PLATFORM })
    .withLabel("org.opencontainers.image.title", BuildEnv.IMAGE_NAME)
    .withLabel("org.opencontainers.image.description", "plant-journal — house-plant care journal")
    .withLabel("org.opencontainers.image.version", info.version)
    .withLabel("org.opencontainers.image.revision", info.revision)
    .withLabel("org.opencontainers.image.created", info.created)
    .withLabel("org.opencontainers.image.source", BuildEnv.SOURCE_URL);
}
