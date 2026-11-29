import { posix } from "node:path";
import GithubSlugger from "github-slugger";
import { DomUtils, parseDocument } from "htmlparser2";
import MarkdownIt from "markdown-it";

const markdown = new MarkdownIt({ html: true });

export function isLivingDoc(path: string): boolean {
  return (
    path.endsWith(".md") &&
    !/^(?:specs\/changes|contract|\.dagger\/(?:clients|entrypoint))\//.test(path) &&
    !/(?:^|\/)(?:node_modules|\.agent-work)\//.test(path)
  );
}

function readLinksAndAnchors(source: string) {
  const slugger = new GithubSlugger();
  const anchors = new Set<string>();
  const links: string[] = [];
  for (const element of DomUtils.findAll(
    () => true,
    parseDocument(markdown.render(source)).children,
  )) {
    const { id, name, href, src } = element.attribs;
    if (id) anchors.add(id);
    if (/^h[1-6]$/.test(element.name)) anchors.add(slugger.slug(DomUtils.textContent(element)));
    if (element.name === "a" && name) anchors.add(name);
    const target = element.name === "a" ? href : element.name === "img" ? src : undefined;
    if (target !== undefined) links.push(target.trim());
  }
  return { anchors, links };
}

function decode(value: string) {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

function findLinkProblem(
  from: string,
  href: string,
  docs: ReadonlyMap<string, ReturnType<typeof readLinksAndAnchors>>,
): string | undefined {
  if (
    /^(?:https?:)?\/\/(?:github\.com\/cosminci\/(?:plant-journal|gardening)\/(?:blob|tree|raw)|raw\.githubusercontent\.com\/cosminci\/(?:plant-journal|gardening))\//i.test(
      href,
    )
  )
    return "link to repository content must be relative";
  if (/^(?:[a-z][a-z\d+.-]*:|\/\/)/i.test(href)) return;

  const [path = "", fragment = ""] = href.split(/#(.*)/s);
  const [pathname = ""] = path.split("?");
  const decoded = decode(pathname);
  const target = decoded.startsWith("/")
    ? posix.normalize(decoded.slice(1))
    : decoded
      ? posix.join(posix.dirname(from), decoded)
      : from;
  if (!isLivingDoc(target)) return "target is not a living Markdown document";
  const doc = docs.get(target);
  if (!doc) return "Markdown target does not exist";
  if (fragment && !doc.anchors.has(decode(fragment))) return "anchor does not exist";
  return;
}

export function checkDocs(files: ReadonlyMap<string, string>): string[] {
  const docs = new Map(
    [...files]
      .filter(([path]) => isLivingDoc(path))
      .map(([path, text]) => [path, readLinksAndAnchors(text)]),
  );
  const errors: string[] = [];
  for (const [path, { links }] of docs) {
    for (const href of links) {
      const error = findLinkProblem(path, href, docs);
      if (error) errors.push(`${path}: ${href}: ${error}`);
    }
  }
  return errors;
}
