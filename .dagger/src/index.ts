import type * as Dagger from "@dagger.io/dagger";
import { argument, func, object } from "@dagger.io/dagger";
import { GHCR_REPOSITORY, GHCR_USER, WORKSPACE_IGNORE } from "./buildEnv";
import { backendCheck } from "./hooks/backend";
import { contractDrift } from "./hooks/contract";
import * as Git from "./hooks/git";
import { frontendCheck } from "./hooks/frontend";
import { imageInfo, runtimeImage } from "./hooks/image";
import { pipelineCheck } from "./hooks/pipeline";
import * as Selection from "./selection";
import { assertReleaseVersion, deriveVersion, releaseVersion } from "./version";
import { cacheSnapshot, restoreCache } from "./hooks/cache";
import { verifySelection } from "./verification";

@object()
export class Gardening {
  @func({ cache: "never" })
  async verifyCached(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
    state: Dagger.Directory,
    base = "",
    all = false,
  ): Promise<Dagger.Directory> {
    await restoreCache(state);
    await this.verify(source, base, all);
    return cacheSnapshot();
  }

  @func()
  async changed(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
    base = "",
  ): Promise<string> {
    return Selection.describeSelection(
      Selection.selectAffected(Selection.parseChangedPaths(await Git.changedPaths(source, base))),
    );
  }

  @func()
  async verify(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
    base = "",
    all = false,
  ): Promise<string> {
    const selection = await Selection.resolveSelection(all, () => Git.changedPaths(source, base));
    return verifySelection(selection, {
      backend: () => this.backendCheck(source),
      contract: () => this.contractDrift(source),
      frontend: () => this.frontendCheck(source),
      pipeline: () => this.pipelineCheck(source),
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
    return contractDrift(source).stdout();
  }

  @func()
  pipelineCheck(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
  ): Promise<string> {
    return pipelineCheck(source);
  }

  @func()
  async buildImage(
    @argument({ defaultPath: "/", ignore: WORKSPACE_IGNORE }) source: Dagger.Directory,
  ): Promise<Dagger.Container> {
    return runtimeImage(
      source,
      await imageInfo(source, deriveVersion(await Git.gitDescribe(source))),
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
    registryUser = GHCR_USER,
  ): Promise<string> {
    assertReleaseVersion(tag);
    const image = runtimeImage(source, await imageInfo(source, tag)).withRegistryAuth(
      "ghcr.io",
      registryUser,
      token,
    );
    return image.publish(`${GHCR_REPOSITORY}:${tag}`);
  }
}
