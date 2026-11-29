import { type Container, dag, type Directory } from "@dagger.io/dagger";

const dependencies = [
  ["gardening-coursier", "/root/.cache/coursier"],
  ["gardening-sbt-boot", "/root/.sbt/boot"],
] as const;

const actions = ["gardening-sbt-actions", "/root/.cache/sbt/v2"] as const;
const npm = ["gardening-npm", "/root/.npm"] as const;
const backendVolumes = {
  stage: dependencies,
  coverage: [
    ...dependencies,
    actions,
    ["gardening-coverage-target", "/work/target"],
    ["gardening-coverage-project", "/work/project/target"],
    ["gardening-coverage-meta-project", "/work/project/project/target"],
  ],
  contract: [
    ...dependencies,
    actions,
    ["gardening-contract-target", "/work/target"],
    ["gardening-contract-project", "/work/project/target"],
    ["gardening-contract-meta-project", "/work/project/project/target"],
  ],
} as const;
const snapshotVolumes = new Set([npm, ...backendVolumes.coverage, ...backendVolumes.contract]);

export function mountBackendCaches(
  container: Container,
  mode: keyof typeof backendVolumes,
): Container {
  return backendVolumes[mode].reduce(
    (current, [name, path]) => current.withMountedCache(path, dag.cacheVolume(name)),
    container,
  );
}

export function buildNodeContainer(image: string): Container {
  return dag.container().from(image).withMountedCache(npm[1], dag.cacheVolume(npm[0]));
}

function buildCacheTransferContainer(): Container {
  return [...snapshotVolumes].reduce(
    (container, [name]) => container.withMountedCache(`/volumes/${name}`, dag.cacheVolume(name)),
    dag.container().from("alpine:3.23.3").withEnvVariable("CACHE_TRANSFER", crypto.randomUUID()),
  );
}

export function restoreCache(source: Directory): Promise<string> {
  return buildCacheTransferContainer()
    .withMountedDirectory("/snapshot", source)
    .withExec(["sh", "-ec", "cp -a /snapshot/. /volumes/"])
    .stdout();
}

export function snapshotCaches(): Directory {
  return buildCacheTransferContainer()
    .withExec(["sh", "-ec", "mkdir /snapshot; cp -a /volumes/. /snapshot/; du -sk /snapshot/*"])
    .directory("/snapshot");
}
