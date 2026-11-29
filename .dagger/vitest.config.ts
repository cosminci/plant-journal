import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    include: ["test/**/*.componentTest.ts"],
    coverage: {
      provider: "v8",
      include: ["src/**/*.ts"],
      exclude: [
        "src/index.ts",
        "src/hooks/backend.ts",
        "src/hooks/cache.ts",
        "src/hooks/checkDocsCli.ts",
        "src/hooks/contract.ts",
        "src/hooks/frontend.ts",
        "src/hooks/git.ts",
        "src/hooks/image.ts",
        "src/hooks/pipeline.ts",
      ],
      thresholds: {
        statements: 100,
        branches: 100,
        functions: 100,
        lines: 100,
      },
    },
  },
});
