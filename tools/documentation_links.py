"""Local links for maintained guidance; navigation targets are always checked.

Historical delivery records, proposals and immutable ADRs retain their original
examples. Their targets may be linked from current pages, but their own bodies
are outside this check. See docs/documentation-structure.md for scope.
"""

from html.parser import HTMLParser
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit


HISTORICAL_PREFIXES = ("dev/history/", "improvements/", "architecture/adr/")
MAINTAINED_INDEXES = ("architecture/adr/generall-adr.md",)
DEFAULT_EXCLUDED_PREFIXES = ("ideation/",)

_SLUG_RE = re.compile(r"""\bslug\s*:\s*['"]([^'"]+)['"]""")
_AUTOGEN_RE = re.compile(r"""\bautogenerate\s*:\s*\{\s*directory\s*:\s*['"]([^'"]+)['"]\s*\}""")
_HEADING_RE = re.compile(r"^(#{1,6})\s+(.+?)\s*$")
_ATTR_ID_RE = re.compile(r"\{#([A-Za-z0-9_.:-]+)\}\s*$")
_FENCE_RE = re.compile(r"^\s*(`{3,}|~{3,})")
_REF_DEF_RE = re.compile(r"^\s{0,3}\[([^\]]+)\]:\s*(\S+)")
_INLINE_LINK_RE = re.compile(r"!?\[(?:[^\[\]]|\[[^\]]*\])*\]\(([^)\r\n]+)\)")
_INLINE_CODE_RE = re.compile(r"(`+)(.+?)\1")


class _HtmlScanner(HTMLParser):
    def __init__(self, text: str):
        super().__init__()
        self.targets: list[str] = []
        self.anchors: set[str] = set()
        self.feed(text)

    def handle_starttag(self, tag, attrs):
        attr_map = dict(attrs)
        if "id" in attr_map and attr_map["id"]:
            self.anchors.add(attr_map["id"])
        if tag == "a" and attr_map.get("name"):
            self.anchors.add(attr_map["name"])
        target = attr_map.get("href") if tag == "a" else attr_map.get("src") if tag == "img" else None
        if target:
            self.targets.append(target)


def _slugify_heading(raw: str) -> str:
    # Strip trailing closing hashes and markdown inline syntax.
    text = re.sub(r"\s+#+\s*$", "", raw).strip()
    text = re.sub(r"!\[([^\]]*)\]\([^)]*\)", r"\1", text)
    text = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", text)
    text = re.sub(r"<[^>]+>", "", text)
    text = text.replace("`", "")
    text = text.lower()
    # Keep word chars, spaces, hyphens; collapse whitespace to hyphens.
    text = re.sub(r"[^\w\s-]", "", text)
    text = re.sub(r"\s+", "-", text).strip("-")
    return text


def _extract_link_target(raw: str) -> str:
    s = raw.strip()
    if s.startswith("<") and ">" in s:
        return s[1:s.index(">")].strip()
    # Strip optional title: target "title" or target 'title'
    parts = s.split(None, 1)
    return parts[0] if parts else ""


class Links:
    """Extracted local link/image targets and heading/HTML anchors from Markdown."""

    def __init__(self, markdown_text: str):
        self.targets: list[str] = []
        self.anchors: set[str] = set()
        self._parse(markdown_text)

    def _parse(self, text: str) -> None:
        lines = text.splitlines()
        idx = 0
        # Skip YAML frontmatter if present
        if lines and lines[0].strip() == "---":
            for end in range(1, len(lines)):
                if lines[end].strip() in ("---", "..."):
                    idx = end + 1
                    break

        in_fence = None
        heading_counts: dict[str, int] = {}
        non_code_lines: list[str] = []

        for line in lines[idx:]:
            fence = _FENCE_RE.match(line)
            if fence:
                marker = fence.group(1)
                if in_fence is None:
                    in_fence = (marker[0], len(marker))
                elif marker[0] == in_fence[0] and len(marker) >= in_fence[1]:
                    in_fence = None
                continue
            if in_fence is not None:
                continue

            # Headings
            hm = _HEADING_RE.match(line)
            if hm:
                heading_text = hm.group(2)
                attr = _ATTR_ID_RE.search(heading_text)
                if attr:
                    slug = attr.group(1)
                else:
                    slug = _slugify_heading(heading_text)
                if slug:
                    count = heading_counts.get(slug, 0)
                    heading_counts[slug] = count + 1
                    self.anchors.add(slug if count == 0 else f"{slug}_{count}")
                    if count > 0:
                        self.anchors.add(f"{slug}-{count}")

            # Reference link definitions: [id]: target
            rm = _REF_DEF_RE.match(line)
            if rm:
                target = _extract_link_target(rm.group(2))
                if target:
                    self.targets.append(target)
                continue

            # Strip inline code spans before scanning for inline links/HTML
            cleaned = _INLINE_CODE_RE.sub("", line)
            non_code_lines.append(cleaned)
            for m in _INLINE_LINK_RE.finditer(cleaned):
                target = _extract_link_target(m.group(1))
                if target:
                    self.targets.append(target)

        scanner = _HtmlScanner("\n".join(non_code_lines))
        self.targets.extend(scanner.targets)
        self.anchors.update(scanner.anchors)


def navigation_paths(config_text: str, docs_dir: Path) -> list[str]:
    """Extract navigation target paths (relative to docs_dir) from Astro Starlight config."""
    targets: list[str] = []
    sidebar_idx = config_text.find("sidebar:")
    section = config_text[sidebar_idx:] if sidebar_idx >= 0 else config_text

    for m in _SLUG_RE.finditer(section):
        slug = m.group(1).strip()
        if not slug:
            continue
        url = urlsplit(slug)
        raw_path = url.path.strip("/")
        if raw_path.endswith(".md"):
            rel = raw_path
        elif (docs_dir / f"{raw_path}.md").is_file():
            rel = f"{raw_path}.md"
        elif (docs_dir / raw_path / "index.md").is_file():
            rel = f"{raw_path}/index.md"
        else:
            rel = f"{raw_path}.md"
        if url.fragment:
            rel = f"{rel}#{url.fragment}"
        targets.append(rel)

    for m in _AUTOGEN_RE.finditer(section):
        rel_dir = m.group(1).strip("/")
        target_dir = docs_dir / rel_dir
        if target_dir.is_dir():
            for md in sorted(target_dir.rglob("*.md")):
                targets.append(md.relative_to(docs_dir).as_posix())
        else:
            targets.append(f"{rel_dir}/index.md")

    return targets


def _is_excluded(name: str, excluded_prefixes: tuple[str, ...]) -> bool:
    return any(name.startswith(prefix) for prefix in excluded_prefixes)


def publication_pages(
    root: Path,
    config_path: Path | None = None,
    excluded_prefixes: tuple[str, ...] = DEFAULT_EXCLUDED_PREFIXES,
) -> tuple[list[str], set[Path], dict[str, int]]:
    """Classify every Markdown page; only reachable current guidance is maintained."""
    docs = (root / "docs").resolve()
    cfg = config_path if config_path is not None else root / "docs-site" / "astro.config.mjs"
    config_text = cfg.read_text(encoding="utf-8") if cfg.is_file() else ""
    inventory = {path.resolve(): path.relative_to(docs).as_posix() for path in docs.rglob("*.md")} if docs.is_dir() else {}

    errors: list[str] = []
    maintained: set[Path] = {root / "README.md"}
    navigation: set[Path] = set()

    for target in navigation_paths(config_text, docs):
        url = urlsplit(target)
        if url.scheme or url.netloc:
            continue
        path = (docs / unquote(url.path)).resolve()
        if not path.is_relative_to(docs) or not path.is_file():
            errors.append(f"docs-site/astro.config.mjs: missing or invalid navigation target {target!r}")
            continue
        name = path.relative_to(docs).as_posix()
        if _is_excluded(name, excluded_prefixes):
            errors.append(f"docs-site/astro.config.mjs: navigation target {target!r} is excluded from publication")
            continue
        navigation.add(path)
        if name in MAINTAINED_INDEXES or not name.startswith(HISTORICAL_PREFIXES):
            maintained.add(path)
        if url.fragment:
            if unquote(url.fragment) not in Links(path.read_text(encoding="utf-8")).anchors:
                errors.append(f"docs-site/astro.config.mjs: missing navigation fragment in {target!r}")

    # Starting from real entry pages prevents disconnected cycles from qualifying
    # as indexed references. Do not follow historical links into current guidance.
    pending = list(maintained)
    while pending:
        page = pending.pop()
        if not page.is_file():
            continue
        for target in Links(page.read_text(encoding="utf-8")).targets:
            url = urlsplit(target)
            if url.scheme or url.netloc or not url.path or url.path.startswith("/"):
                continue
            path = (page.parent / unquote(url.path)).resolve()
            if path.is_dir():
                path /= "index.md"
            if path not in inventory or path in maintained:
                continue
            name = inventory[path]
            if _is_excluded(name, excluded_prefixes):
                errors.append(f"{page.relative_to(root)}: link to excluded page {target!r}")
            elif name in MAINTAINED_INDEXES or not name.startswith(HISTORICAL_PREFIXES):
                maintained.add(path)
                pending.append(path)

    counts = {
        "navigation guidance": 0,
        "indexed guidance": 0,
        "historical/ADR": 0,
        "proposal/example": 0,
        "excluded": 0,
        "unclassified": 0,
    }
    for path, name in inventory.items():
        if _is_excluded(name, excluded_prefixes):
            category = "excluded"
        elif path in maintained:
            category = "navigation guidance" if path in navigation else "indexed guidance"
        elif name.startswith("improvements/"):
            category = "proposal/example"
        elif name.startswith(HISTORICAL_PREFIXES) and name not in MAINTAINED_INDEXES:
            category = "historical/ADR"
        else:
            category = "unclassified"
            errors.append(
                f"docs/{name}: orphan/unclassified page; add navigation, a maintained index link, "
                "or an explicit historical/proposal/exclusion classification"
            )
        counts[category] += 1
    return errors, maintained, counts


def check_links(root: Path, pages) -> list[str]:
    cache: dict[Path, Links] = {}
    sources: dict[Path, list[str]] = {}
    errors: list[str] = []

    def parsed(path: Path) -> Links:
        if path not in cache:
            text = path.read_text(encoding="utf-8")
            sources[path] = text.splitlines()
            cache[path] = Links(text)
        return cache[path]

    for page in pages:
        if not page.is_file():
            errors.append(f"{page.relative_to(root)}: missing maintained page")
            continue
        for target in parsed(page).targets:
            url = urlsplit(target)
            line = next((i for i, text in enumerate(sources[page], 1) if target in text), None)
            location = f"{page.relative_to(root)}" + (f":{line}" if line else "")
            label = f"{location}: link {target!r}"
            if url.scheme.lower() == "file" or (len(url.scheme) == 1 and target[1:2] == ":"):
                errors.append(f"{label}: machine-specific local path")
                continue
            if url.scheme or url.netloc:
                continue  # No network requests; remote URLs are not validated.
            # Repository-root / links are ambiguous between GitHub and the site.
            if url.path.startswith("/"):
                errors.append(f"{label}: use a portable relative path")
                continue
            path = (page.parent / unquote(url.path)).resolve() if url.path else page
            if not path.is_relative_to(root):
                errors.append(f"{label}: target leaves the repository")
                continue
            if path.is_dir():
                path = path / "index.md"
            if not path.is_file():
                errors.append(f"{label}: missing target")
                continue
            if url.fragment and path.suffix.lower() == ".md":
                if unquote(url.fragment) not in parsed(path).anchors:
                    errors.append(f"{label}: missing fragment")
    return errors


def documentation_link_errors(
    root: Path,
    excluded_prefixes: tuple[str, ...] = DEFAULT_EXCLUDED_PREFIXES,
) -> tuple[list[str], int]:
    errors, pages, _counts = publication_pages(root, excluded_prefixes=excluded_prefixes)
    errors.extend(check_links(root, sorted(pages)))
    return errors, len(pages)
