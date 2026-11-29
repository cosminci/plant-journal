/** @type {import('dependency-cruiser').IConfiguration} */
module.exports = {
  forbidden: [
    {
      name: "core-does-not-import-npm",
      severity: "error",
      from: { path: "^src/(domain|usecases)/" },
      to: { path: "(^|/)node_modules/" },
    },
    {
      name: "domain-stays-pure",
      comment: "The domain must not depend on adapters or the app composition root.",
      severity: "error",
      from: { path: "^src/domain/" },
      to: { path: "^src/((adapters|app|usecases)/|main\\.tsx$)" },
    },
    {
      name: "app-does-not-import-adapters",
      severity: "error",
      from: { path: "^src/app/" },
      to: { path: "^src/adapters/" },
    },
    {
      name: "usecases-depend-inward",
      severity: "error",
      from: { path: "^src/usecases/" },
      to: { path: "^src/((adapters|app)/|main\\.tsx$)" },
    },
    {
      name: "adapters-do-not-import-app",
      comment: "Adapters must not depend on the composition root.",
      severity: "error",
      from: { path: "^src/adapters/" },
      to: { path: "^src/((app|usecases)/|main\\.tsx$)" },
    },
    {
      name: "no-circular",
      comment: "No circular dependencies.",
      severity: "error",
      from: {},
      to: { circular: true },
    },
    {
      name: "no-orphans",
      comment: "No orphan modules (the entrypoint is exempt).",
      severity: "error",
      from: { orphan: true, pathNot: ["\\.d\\.ts$", "(^|/)main\\.tsx$"] },
      to: {},
    },
  ],
  options: {
    doNotFollow: { path: "node_modules" },
    tsConfig: { fileName: "tsconfig.json" },
    tsPreCompilationDeps: true,
    enhancedResolveOptions: { extensions: [".ts", ".tsx"] },
  },
};
