import type * as Dagger from "@dagger.io/dagger";
import { argument, func, object } from "@dagger.io/dagger";
import { GHCR_REPOSITORY, GHCR_USER, WORKSPACE_IGNORE } from "./buildEnv";
import { backendCheck } from "./hooks/backend";
import { buildContractDriftCheck } from "./hooks/contract";
import { frontendCheck } from "./hooks/frontend";
import { collectImageInfo, buildRuntimeImage } from "./hooks/image";
import { pipelineCheck } from "./hooks/pipeline";
import * as Selection from "./selection";
import { assertReleaseVersion, deriveVersion, releaseVersion } from "./version";
import { snapshotCaches, restoreCache } from "./hooks/cache";
import { verifySelection } from "./verification";

@object()
export class Gardening {
  @func({ cache: "never" })
  async verifyCached(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
    state: Dagger.Directory,
    gitContext: Dagger.Directory,
    all = false,
  ): Promise<Dagger.Directory> {
    await restoreCache(state);
    await this.verify(source, gitContext, all);
    return snapshotCaches();
  }

  @func()
  async changed(gitContext: Dagger.Directory): Promise<string> {
    return Selection.describeSelection(
      Selection.selectAffected(
        Selection.parseChangedPaths(await gitContext.file("changed-paths").contents()),
      ),
    );
  }

  @func()
  async verify(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
    gitContext: Dagger.Directory,
    all = false,
  ): Promise<string> {
    const selection = await Selection.resolveSelection(all, () =>
      gitContext.file("changed-paths").contents(),
    );
    return verifySelection(selection, {
      backend: () => this.backendCheck(source),
      contract: () => this.contractDrift(source),
      frontend: () => this.frontendCheck(source),
      pipeline: () => this.pipelineCheck(source, gitContext),
    });
  }

  @func()
  backendCheck(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
  ): Promise<string> {
    return backendCheck(source).stdout();
  }

  @func()
  frontendCheck(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
  ): Promise<string> {
    return frontendCheck(source).stdout();
  }

  @func()
  contractDrift(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
  ): Promise<string> {
    return buildContractDriftCheck(source).stdout();
  }

  @func()
  pipelineCheck(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
    gitContext: Dagger.Directory,
  ): Promise<string> {
    return pipelineCheck(source, gitContext.file("markdown"));
  }

  @func()
  async buildImage(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
    gitContext: Dagger.Directory,
  ): Promise<Dagger.Container> {
    return buildRuntimeImage(
      source,
      await collectImageInfo(
        gitContext,
        deriveVersion(await gitContext.file("describe").contents()),
      ),
    );
  }

  @func({ cache: "never" })
  releaseVersion(): string {
    return releaseVersion(new Date());
  }

  @func({ cache: "never" })
  async publish(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
    tag: string,
    token: Dagger.Secret,
    gitContext: Dagger.Directory,
    registryUser = GHCR_USER,
  ): Promise<string> {
    assertReleaseVersion(tag);
    const image = buildRuntimeImage(
      source,
      await collectImageInfo(gitContext, tag),
    ).withRegistryAuth("ghcr.io", registryUser, token);
    return image.publish(`${GHCR_REPOSITORY}:${tag}`);
  }
}
