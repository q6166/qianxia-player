#!/usr/bin/env python3
"""Fetch Gradle dependencies via Python (Java TCP is blocked in this VM)
into a local Maven-layout repository for offline Gradle builds."""
import json
import os
import re
import sys
import urllib.request
import urllib.error
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor

REPOS = [
    "https://dl.google.com/dl/android/maven2",
    "https://repo.maven.apache.org/maven2",
    "https://plugins.gradle.org/m2",
]
LOCAL = os.path.expanduser("~/workspace/tools/local-maven")
NS = {"m": "http://maven.apache.org/POM/4.0.0"}

SEEDS = [
    # Gradle plugins (markers + implementations)
    ("com.android.application", "com.android.application.gradle.plugin", "8.5.2"),
    ("org.jetbrains.kotlin.android", "org.jetbrains.kotlin.android.gradle.plugin", "2.0.20"),
    ("org.jetbrains.kotlin.plugin.compose", "org.jetbrains.kotlin.plugin.compose.gradle.plugin", "2.0.20"),
    ("com.android.tools.build", "gradle", "8.5.2"),
    ("org.jetbrains.kotlin", "kotlin-gradle-plugin", "2.0.20"),
    ("org.jetbrains.kotlin", "kotlin-compose-compiler-plugin-gradle-plugin", "2.0.20"),
    # App dependencies
    ("androidx.compose", "compose-bom", "2024.09.03"),
    ("androidx.core", "core-ktx", "1.13.1"),
    ("androidx.activity", "activity-compose", "1.9.2"),
    ("androidx.compose.ui", "ui", "1.7.2"),
    ("androidx.compose.ui", "ui-graphics", "1.7.2"),
    ("androidx.compose.material3", "material3", "1.3.0"),
    ("androidx.compose.material", "material-icons-extended", "1.7.2"),
    ("androidx.lifecycle", "lifecycle-runtime-ktx", "2.8.4"),
    ("io.coil-kt", "coil-compose", "2.7.0"),
    ("com.squareup.okhttp3", "okhttp", "4.12.0"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-android", "1.8.1"),
    ("androidx.media3", "media3-exoplayer", "1.4.1"),
    ("androidx.media3", "media3-exoplayer-hls", "1.4.1"),
    ("androidx.media3", "media3-ui", "1.4.1"),
    # Kotlin compiler embeddable etc. pulled by kotlin plugin at runtime
    ("org.jetbrains.kotlin", "kotlin-compiler-embeddable", "2.0.20"),
    ("org.jetbrains.kotlin", "kotlin-stdlib", "2.0.20"),
    ("org.jetbrains.kotlin", "kotlin-reflect", "1.6.10"),
    ("org.jetbrains.kotlin", "kotlin-daemon-embeddable", "2.0.20"),
]

seen = set()
queue = list(SEEDS)
failures = []


def path_for(group, artifact, version, filename):
    return os.path.join(LOCAL, group.replace(".", "/"), artifact, version, filename)


def url_for(repo, group, artifact, version, filename):
    return f"{repo}/{group.replace('.', '/')}/{artifact}/{version}/{filename}"


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return resp.read()


def download(group, artifact, version, filename):
    dest = path_for(group, artifact, version, filename)
    if os.path.exists(dest) and os.path.getsize(dest) > 0:
        return dest
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    for repo in REPOS:
        try:
            data = fetch(url_for(repo, group, artifact, version, filename))
            with open(dest, "wb") as f:
                f.write(data)
            return dest
        except Exception:
            continue
    return None


def text_of(elem, tag):
    child = elem.find(f"m:{tag}", NS)
    return child.text.strip() if child is not None and child.text else None


def resolve_props(value, props, depth=0):
    if value is None or depth > 5:
        return value
    def repl(m):
        return props.get(m.group(1), m.group(0))
    new = re.sub(r"\$\{([^}]+)\}", repl, value)
    return resolve_props(new, props, depth + 1) if new != value else new


def parse_pom(group, artifact, version, depth=0):
    """Return (packaging, [(g,a,v), ...]) with parent/BOM handling."""
    pom_path = download(group, artifact, version, f"{artifact}-{version}.pom")
    if pom_path is None:
        return None, []
    try:
        root = ET.parse(pom_path).getroot()
    except Exception:
        return None, []
    props = {
        "project.groupId": group, "pom.groupId": group,
        "project.artifactId": artifact, "pom.artifactId": artifact,
        "project.version": version, "pom.version": version,
        "project.parent.version": version,
    }
    props_elem = root.find("m:properties", NS)
    if props_elem is not None:
        for child in props_elem:
            tag = child.tag.split("}")[-1]
            if child.text:
                props[tag] = child.text.strip()
    packaging = text_of(root, "packaging") or "jar"

    managed = {}
    deps = []

    parent = root.find("m:parent", NS)
    if parent is not None and depth < 6:
        pg = resolve_props(text_of(parent, "groupId"), props)
        pa = resolve_props(text_of(parent, "artifactId"), props)
        pv = resolve_props(text_of(parent, "version"), props)
        if pg and pa and pv and "$" not in pv:
            _, parent_deps = parse_pom(pg, pa, pv, depth + 1)
            # parent's dependencyManagement is returned via managed marker deps
            for g, a, v, kind in parent_deps:
                if kind == "managed":
                    managed[(g, a)] = v

    dm = root.find("m:dependencyManagement/m:dependencies", NS)
    if dm is not None:
        for dep in dm.findall("m:dependency", NS):
            g = resolve_props(text_of(dep, "groupId"), props)
            a = resolve_props(text_of(dep, "artifactId"), props)
            v = resolve_props(text_of(dep, "version"), props)
            scope = text_of(dep, "scope")
            dtype = text_of(dep, "type")
            if not (g and a):
                continue
            if scope == "import" and dtype == "pom" and v and "$" not in v:
                # BOM import: fetch and merge its managed versions
                _, bom_deps = parse_pom(g, a, v, depth + 1)
                for bg, ba, bv, kind in bom_deps:
                    if kind == "managed":
                        managed[(bg, ba)] = bv
                deps.append((g, a, v, "bom"))
            elif v and "$" not in v:
                managed[(g, a)] = v
                deps.append((g, a, v, "managed"))

    deps_elem = root.find("m:dependencies", NS)
    if deps_elem is not None:
        for dep in deps_elem.findall("m:dependency", NS):
            g = resolve_props(text_of(dep, "groupId"), props)
            a = resolve_props(text_of(dep, "artifactId"), props)
            v = resolve_props(text_of(dep, "version"), props)
            scope = text_of(dep, "scope") or "compile"
            optional = text_of(dep, "optional") == "true"
            if not (g and a) or optional or scope in ("test", "provided", "system"):
                continue
            if not v or "$" in v:
                v = managed.get((g, a))
            if v and "$" not in v:
                deps.append((g, a, v, "dep"))
    return packaging, deps


def parse_module(group, artifact, version):
    """Parse Gradle .module metadata; return list of (g,a,v) or None."""
    mod_path = download(group, artifact, version, f"{artifact}-{version}.module")
    if mod_path is None:
        return None
    try:
        data = json.load(open(mod_path))
    except Exception:
        return None
    deps = []
    for variant in data.get("variants", []):
        for dep in variant.get("dependencies", []):
            g = dep.get("group")
            a = dep.get("module")
            ver = dep.get("version", {})
            v = ver.get("requires") or ver.get("prefers") or ver.get("strictly")
            if g and a and v:
                deps.append((g, a, v, "dep"))
        for constraint in variant.get("dependencyConstraints", []):
            g = constraint.get("group")
            a = constraint.get("module")
            ver = constraint.get("version", {})
            v = ver.get("requires") or ver.get("prefers")
            if g and a and v:
                deps.append((g, a, v, "managed"))
    return deps


def clean_version(v):
    if v is None:
        return None
    v = v.strip()
    # range like [1.0,2.0) -> take lower bound (rare in our graph)
    if v.startswith(("[", "(")):
        inner = v.strip("[]()").split(",")[0].strip()
        return inner or None
    if v.endswith("+"):
        return v[:-1]
    return v


def process(item):
    group, artifact, version = item
    version = clean_version(version)
    if not version or "$" in version:
        return []
    key = (group, artifact, version)
    if key in seen:
        return []
    seen.add(key)

    packaging, pom_deps = parse_pom(group, artifact, version)
    if packaging is None:
        failures.append(f"{group}:{artifact}:{version} (pom not found)")
        return []
    module_deps = parse_module(group, artifact, version)
    all_deps = list(pom_deps)
    if module_deps:
        all_deps.extend(module_deps)

    # download main artifact
    if packaging in ("jar", "aar", "bundle"):
        ext = "jar" if packaging == "bundle" else packaging
        result = download(group, artifact, version, f"{artifact}-{version}.{ext}")
        if result is None and ext == "jar":
            # maybe it's actually an aar
            download(group, artifact, version, f"{artifact}-{version}.aar")
    elif packaging == "pom":
        pass
    else:
        download(group, artifact, version, f"{artifact}-{version}.jar")

    new_items = []
    for g, a, v, kind in all_deps:
        v = clean_version(v)
        if v and (g, a, v) not in seen:
            new_items.append((g, a, v))
    return new_items


def main():
    rounds = 0
    pending = list(queue)
    while pending and rounds < 40:
        rounds += 1
        print(f"round {rounds}: {len(pending)} artifacts, {len(seen)} done", flush=True)
        next_pending = []
        with ThreadPoolExecutor(max_workers=16) as pool:
            for new_items in pool.map(process, pending):
                next_pending.extend(new_items)
        # dedupe, drop seen
        dedup = []
        local_seen = set()
        for item in next_pending:
            if item not in seen and item not in local_seen:
                local_seen.add(item)
                dedup.append(item)
        pending = dedup
    print(f"done: {len(seen)} artifacts")
    if failures:
        print("failures:")
        for f in failures[:50]:
            print(" ", f)


if __name__ == "__main__":
    main()
