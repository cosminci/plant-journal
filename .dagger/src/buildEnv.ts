import type { Platform } from "@dagger.io/dagger";

export const JDK_IMAGE = "sbtscala/scala-sbt:eclipse-temurin-25.0.4_7_1.13.0_3.8.4";
export const NODE_IMAGE = "node:24-slim";
export const PYTHON_IMAGE = "python:3.14-slim";
export const GIT_IMAGE = "alpine/git:latest";
export const RUNTIME_IMAGE = "gcr.io/distroless/java-base-debian12:latest";
export const TARGET_PLATFORM = "linux/amd64" as Platform;

export const IMAGE_NAME = "plant-journal";
export const GHCR_USER = "cosminci";
export const GHCR_REPOSITORY = `ghcr.io/${GHCR_USER}/${IMAGE_NAME}`;
export const SOURCE_URL = `https://github.com/${GHCR_USER}/${IMAGE_NAME}`;
export const APP_PORT = 8080;

export const WORKSPACE_IGNORE = [
  ".git",
  "**/node_modules",
  "**/target",
  "**/dist",
  "**/.bsp",
  "**/.scala-build",
  "**/__pycache__",
  ".local",
  ".agent-work",
];
