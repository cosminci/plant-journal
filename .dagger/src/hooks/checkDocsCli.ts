import { checkDocsManifest } from "../docsManifest.ts";

process.exitCode = checkDocsManifest(
  String(process.argv[2]),
  String(process.argv[3]),
  console.error,
);
