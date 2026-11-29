import { describe, expect, it } from "vitest";
import { checkDocs, isLivingDoc } from "../src/livingDocs";

describe("living doc scope", () => {
  it.each([
    ["README.md", true],
    [".github/PULL_REQUEST_TEMPLATE.md", true],
    ["specs/changes/active/proposal.md", false],
    ["specs/changes/archive/old/proposal.md", false],
    ["contract/generated.md", false],
    [".dagger/clients/README.md", false],
    [".dagger/entrypoint/README.md", false],
    ["a/node_modules/pkg/README.md", false],
    [".agent-work/reports/docs.md", false],
    ["specs/design.txt", false],
  ])("should classify %s as living: %s", (path, living) => {
    expect(isLivingDoc(path)).toBe(living);
  });
});

describe("checkDocs", () => {
  it("should resolve Markdown links and GitHub anchors without reading code examples", () => {
    const docs = new Map([
      [
        "guide/start.md",
        [
          "# This *heading*",
          "[Same page](#this-heading) [Duplicate](doc.md#repeat-1) [Empty]()",
          "[Reference][owner] [Root](/guide/doc.md?plain=1#explicit)",
          "[External](https://example.com) [Contact](mailto:a@example.com) [CDN](//example.com)",
          '<https://example.org> <a href="doc.md#old-name">HTML link</a>',
          '![External image](https://example.org/image.png) <img alt="No source">',
          "`[not a link](bad.txt)`",
          "```md\n[not a link](bad.txt)\n```",
          "[owner]: <doc.md#caf%C3%A9> 'Title'",
        ].join("\n\n"),
      ],
      [
        "guide/doc.md",
        'Café\n===\n\n## Repeat\n\n## Repeat\n\n<a id="explicit" name="old-name"></a>',
      ],
      ["specs/changes/old.md", "[Out of scope](missing.txt)"],
    ]);
    expect(checkDocs(docs)).toEqual([]);
  });

  it.each([
    ["../backend/src/Main.scala", "target is not a living Markdown document"],
    ["../specs/%63hanges/active/proposal.md#new", "target is not a living Markdown document"],
    ["../contract/README.md", "target is not a living Markdown document"],
    ["../docs/", "target is not a living Markdown document"],
    ["missing.md", "tracked Markdown target does not exist"],
    ["present.md#no-heading", "anchor does not exist"],
    ["#bad%FF", "anchor does not exist"],
    [
      "https://github.com/cosminci/plant-journal/blob/main/specs/changes/proposal.md",
      "link to repository content must be relative",
    ],
    [
      "../backend/Main.scala",
      "target is not a living Markdown document",
      "![Markdown image](../backend/Main.scala)",
    ],
    [
      "../backend/Main.scala",
      "target is not a living Markdown document",
      '<img src="../backend/Main.scala" alt="HTML image">',
    ],
  ])("should reject %s", (href, reason, source = `[Bad](${href})`) => {
    expect(
      checkDocs(
        new Map([
          ["docs/start.md", source],
          ["docs/present.md", "# Heading"],
        ]),
      ),
    ).toEqual([`docs/start.md: ${href}: ${reason}`]);
  });
});
